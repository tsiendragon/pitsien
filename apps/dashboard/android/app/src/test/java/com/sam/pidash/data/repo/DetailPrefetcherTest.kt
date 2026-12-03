package com.sam.pidash.data.repo

import com.sam.pidash.domain.model.LiveDetail
import com.sam.pidash.domain.model.LiveSummary
import com.sam.pidash.domain.model.SessionKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class DetailPrefetcherTest {
    private lateinit var scope: CoroutineScope
    private val first = key("first")
    private val second = key("second")
    private val third = key("third")

    @Before fun setup() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @After fun teardown() {
        scope.cancel()
    }

    @Test fun onlyMissingOrChangedRevisionsAreFetched() = runBlocking {
        val cached = mapOf(first to 7L, second to 8L)
        val fetched = CopyOnWriteArrayList<SessionKey>()
        val prefetcher = prefetcher(
            cachedRevision = { cached[it] },
            fetch = { key -> fetched += key; detail(key, 9) },
        )
        prefetcher.setForeground(true)
        prefetcher.submit(first, 7) // Already cached at this revision.
        prefetcher.submit(second, 9) // Cached detail is stale.
        prefetcher.submit(third, 3) // No cached detail.

        await { fetched.size == 2 }
        assertEquals(setOf(second, third), fetched.toSet())
    }

    @Test fun disabledPolicyNeverFetches() = runBlocking {
        val calls = AtomicInteger()
        val prefetcher = prefetcher(
            policy = PrefetchPolicy(enabled = false, mobileDataAllowed = true, onWifi = true),
            fetch = { calls.incrementAndGet(); detail(it, 1) },
        )
        prefetcher.setForeground(true)
        prefetcher.submit(first, 1)
        delay(100)
        assertEquals(0, calls.get())
    }

    @Test fun mobileDataDeniedAndNotOnWifiNeverFetches() = runBlocking {
        val calls = AtomicInteger()
        val prefetcher = prefetcher(
            policy = PrefetchPolicy(enabled = true, mobileDataAllowed = false, onWifi = false),
            fetch = { calls.incrementAndGet(); detail(it, 1) },
        )
        prefetcher.setForeground(true)
        prefetcher.submit(first, 1)
        delay(100)
        assertEquals(0, calls.get())
    }

    @Test fun mobileDataAllowedFetchesWithoutWifi() = runBlocking {
        val saved = CopyOnWriteArrayList<SessionKey>()
        val prefetcher = prefetcher(
            policy = PrefetchPolicy(enabled = true, mobileDataAllowed = true, onWifi = false),
            fetch = { detail(it, 1) },
            save = { key, _ -> saved += key },
        )
        prefetcher.setForeground(true)
        prefetcher.submit(first, 1)
        await { saved.size == 1 }
        assertEquals(listOf(first), saved)
    }

    @Test fun inFlightFetchesNeverExceedConcurrency() = runBlocking {
        val active = AtomicInteger()
        val maximum = AtomicInteger()
        val twoStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val saved = CopyOnWriteArrayList<SessionKey>()
        val prefetcher = prefetcher(
            policy = PrefetchPolicy(enabled = true, mobileDataAllowed = true, onWifi = false, concurrency = 2),
            fetch = { key ->
                val now = active.incrementAndGet()
                maximum.accumulateAndGet(now, ::maxOf)
                if (now == 2) twoStarted.complete(Unit)
                try {
                    release.await()
                    detail(key, 1)
                } finally {
                    active.decrementAndGet()
                }
            },
            save = { key, _ -> saved += key },
        )
        prefetcher.setForeground(true)
        listOf(first, second, third).forEach { prefetcher.submit(it, 1) }

        withTimeout(5_000) { twoStarted.await() }
        delay(100)
        assertEquals(2, maximum.get())
        assertTrue(saved.isEmpty())
        release.complete(Unit)
        await { saved.size == 3 }
        assertTrue(maximum.get() <= 2)
    }

    @Test fun duplicateSubmissionExecutesOnce() = runBlocking {
        val calls = AtomicInteger()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val prefetcher = prefetcher(fetch = {
            calls.incrementAndGet()
            started.complete(Unit)
            release.await()
            detail(it, 1)
        })
        prefetcher.setForeground(true)
        prefetcher.submit(first, 1)
        withTimeout(5_000) { started.await() }
        prefetcher.submit(first, 1)
        delay(100)
        release.complete(Unit)

        delay(100)
        assertEquals(1, calls.get())
    }

    @Test fun failureWaitsThirtySecondsThenRetriesAndSaves() = runBlocking {
        val calls = AtomicInteger()
        val waits = CopyOnWriteArrayList<Long>()
        val saved = CopyOnWriteArrayList<SessionKey>()
        val prefetcher = prefetcher(
            fetch = {
                if (calls.incrementAndGet() == 1) throw IOException("temporary") else detail(it, 1)
            },
            save = { key, _ -> saved += key },
            wait = { waits += it },
        )
        prefetcher.setForeground(true)
        prefetcher.submit(first, 1)

        await { saved.size == 1 }
        assertEquals(2, calls.get())
        assertEquals(listOf(30_000L), waits.filter { it == 30_000L })
    }

    @Test fun threeConsecutiveFailuresSkipUntilNextSubmission() = runBlocking {
        val calls = AtomicInteger()
        val waits = CopyOnWriteArrayList<Long>()
        val prefetcher = prefetcher(
            fetch = { calls.incrementAndGet(); throw IOException("offline") },
            wait = { waits += it },
        )
        prefetcher.setForeground(true)
        prefetcher.submit(first, 1)

        await { calls.get() == 3 }
        delay(100)
        assertEquals(3, calls.get())
        assertEquals(listOf(30_000L, 30_000L), waits.filter { it == 30_000L })
    }

    @Test fun backgroundFinishesCurrentTaskAndForegroundResumesQueue() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val fetched = CopyOnWriteArrayList<SessionKey>()
        val prefetcher = prefetcher(fetch = { key ->
            fetched += key
            if (key == first) {
                started.complete(Unit)
                release.await()
            }
            detail(key, 1)
        })
        prefetcher.setForeground(true)
        prefetcher.submit(first, 1)
        withTimeout(5_000) { started.await() }
        prefetcher.submit(second, 1)
        prefetcher.setForeground(false)
        release.complete(Unit)

        delay(100)
        assertEquals(listOf(first), fetched)
        prefetcher.setForeground(true)
        await { fetched.size == 2 }
        assertEquals(listOf(first, second), fetched)
    }

    private fun prefetcher(
        cachedRevision: suspend (SessionKey) -> Long? = { null },
        fetch: suspend (SessionKey) -> LiveDetail? = { detail(it, 1) },
        save: suspend (SessionKey, LiveDetail) -> Unit = { _, _ -> },
        policy: PrefetchPolicy = PrefetchPolicy(enabled = true, mobileDataAllowed = true, onWifi = true),
        wait: suspend (Long) -> Unit = {},
    ) = DetailPrefetcher(fetch, save, cachedRevision, scope, { policy }, wait)

    private suspend fun await(condition: () -> Boolean) {
        withTimeout(5_000) {
            while (!condition()) delay(10)
        }
    }

    private companion object {
        fun key(name: String) = SessionKey("backend", name)
        val details = ConcurrentHashMap<SessionKey, LiveDetail>()
        fun detail(key: SessionKey, revision: Long): LiveDetail = details.getOrPut(key) {
            LiveDetail(LiveSummary(key.slotKey, "session-${key.slotKey}", cwd = "/fixture", revision = revision))
        }
    }
}
