package com.sam.pidash.data.repo

import com.sam.pidash.data.local.LiveCachedDetail
import com.sam.pidash.data.local.LiveCookieStore
import com.sam.pidash.data.local.LiveDetailCache
import com.sam.pidash.data.local.LiveDetailCacheKey
import com.sam.pidash.data.local.LiveDetailCacheStats
import com.sam.pidash.data.local.NoLiveDetailCache
import com.sam.pidash.data.local.liveCookieBinding
import com.sam.pidash.data.remote.LoopbackHttpServer
import com.sam.pidash.data.remote.FixtureExchange
import com.sam.pidash.data.remote.pidashJson
import com.sam.pidash.domain.model.Backend
import com.sam.pidash.domain.model.LiveDetail
import com.sam.pidash.domain.model.LiveSummary
import com.sam.pidash.domain.model.SessionKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Repository-level behaviour of one "load older" page: the single-flight guard, failure and
 * retry, a live delta arriving mid-request, a response that belongs to a superseded transcript,
 * and the encrypted write that follows an accepted page.
 *
 * The HTTP fixture is the same JVM loopback socket the client tests use; no test framework or
 * Android runtime is added.
 */
class LiveHistoryPagingTest {
    private val process = "process-fixture"
    private val cookie = "a".repeat(64)
    private val cookies = MemoryCookies()
    private val caches = CopyOnWriteArrayList<RecordingCache>()
    private lateinit var server: LoopbackHttpServer
    private lateinit var backend: Backend
    private lateinit var scope: CoroutineScope
    private val repositories = CopyOnWriteArrayList<LivePiRepository>()
    private val entryCalls = CopyOnWriteArrayList<String>()
    private val gate = java.util.concurrent.atomic.AtomicReference<CountDownLatch?>(null)
    private val reached = CountDownLatch(1)

    @Volatile private var pageStatus = 200
    @Volatile private var pageBody = """{"result":{"entries":[],"hasMore":false,"nextBefore":null}}"""

    @Before fun setup() {
        server = LoopbackHttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange -> serve(exchange) }
        server.start()
        backend = Backend("backend-fixture", "history", "http://127.0.0.1:${server.address.port}", "edge-fixture")
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        cookies.save(backend, cookie)
    }

    @After fun teardown() {
        repositories.forEach { it.close() }
        scope.cancel()
        server.stop(0)
    }

    @Test fun aSecondTapDuringFlightReturnsImmediatelyWithoutAFetch() = runBlocking {
        val (repo, _) = repository()
        val key = seed(repo, window = listOf(message("w1")), total = 3)
        val release = CountDownLatch(1)
        gate.set(release)
        pageBody = page(listOf(message("o1")), hasMore = true, nextBefore = 1)

        val first = async(Dispatchers.IO) { repo.loadOlder(key) }
        assertTrue(reached.await(5, TimeUnit.SECONDS))
        assertTrue(repo.history.value[key]!!.loading)

        // Second tap: no second request, and the in-flight one is not cancelled or reset.
        assertTrue(repo.loadOlder(key).isSuccess)
        assertEquals(1, entryCalls.size)
        assertTrue(repo.history.value[key]!!.loading)

        gate.set(null)
        release.countDown()
        assertTrue(first.await().isSuccess)
        assertEquals(1, entryCalls.size)
        val state = repo.history.value[key]!!
        assertFalse(state.loading)
        assertNull(state.error)
        assertEquals(1, state.pages)
        assertEquals(listOf("o1", "w1"), repo.details.value.getValue(key).entries.ids())
        assertEquals(3, repo.details.value.getValue(key).totalEntries)
    }

    @Test fun aFailedPageKeepsTheTranscriptAndCanBeRetried() = runBlocking {
        val (repo, _) = repository()
        val key = seed(repo, window = listOf(message("w1")), total = 3)
        pageStatus = 500
        pageBody = "{}"
        val failed = repo.loadOlder(key)
        assertTrue(failed.isFailure)
        val broken = repo.history.value.getValue(key)
        assertFalse(broken.loading)
        assertTrue(broken.error.orEmpty().contains("HTTP 500"))
        assertEquals(0, broken.pages)
        assertEquals(listOf("w1"), repo.details.value.getValue(key).entries.ids())
        assertTrue("retry must stay available", broken.canLoad)

        pageStatus = 200
        pageBody = page(listOf(message("o1"), message("o2")), hasMore = false, nextBefore = null)
        assertTrue(repo.loadOlder(key).isSuccess)
        val retried = repo.history.value.getValue(key)
        assertNull(retried.error)
        assertEquals(1, retried.pages)
        assertEquals(listOf("o1", "o2", "w1"), repo.details.value.getValue(key).entries.ids())
        assertFalse("server reported no further rows", retried.hasMore)
        assertFalse(retried.canLoad)
        assertEquals(2, entryCalls.size)
    }

    @Test fun aLiveDeltaDuringTheRequestSurvivesThePrepend() = runBlocking {
        val (repo, _) = repository()
        val key = seed(repo, window = listOf(message("w1")), total = 3, eventSequence = 4)
        val release = CountDownLatch(1)
        gate.set(release)
        pageBody = page(listOf(message("o1")), hasMore = true, nextBefore = 1)

        val page = async(Dispatchers.IO) { repo.loadOlder(key) }
        assertTrue(reached.await(5, TimeUnit.SECONDS))
        // Streaming continues while the page is on the wire.
        repo.handleFrame(backend.id, buildJsonObject {
            put("type", "live_session_event")
            put("data", buildJsonObject {
                put("type", "event"); put("processInstanceId", process); put("sequence", 5)
                put("event", buildJsonObject {
                    put("type", "message_end")
                    put("data", buildJsonObject { put("entryId", "delta-1") })
                })
            })
        })
        assertEquals(listOf("w1", "delta-1"), repo.details.value.getValue(key).entries.ids())

        gate.set(null)
        release.countDown()
        assertTrue(page.await().isSuccess)
        val published = repo.details.value.getValue(key)
        assertEquals(listOf("o1", "w1", "delta-1"), published.entries.ids())
        assertEquals(5, published.summary.eventSequence)
        assertEquals(1, repo.history.value.getValue(key).pages)
    }

    @Test fun aResponseForASupersededSessionIsDiscardedInsteadOfPrepended() = runBlocking {
        val (repo, _) = repository()
        val key = seed(repo, window = listOf(message("w1")), total = 3, sessionId = "session-one")
        val release = CountDownLatch(1)
        gate.set(release)
        pageBody = page(listOf(message("o1")), hasMore = true, nextBefore = 1)

        val page = async(Dispatchers.IO) { repo.loadOlder(key) }
        assertTrue(reached.await(5, TimeUnit.SECONDS))
        // The process was restarted in the same slot: a new session id invalidates the page.
        repo.handleFrame(backend.id, snapshot(process, "session-two", listOf(message("n1")), total = 1))

        gate.set(null)
        release.countDown()
        val result = page.await()
        assertTrue(result.isFailure)
        assertTrue(repo.history.value.getValue(key).error.orEmpty().contains("重新同步"))
        assertEquals(listOf("n1"), repo.details.value.getValue(key).entries.ids())
        assertEquals(0, repo.history.value.getValue(key).pages)
    }

    @Test fun aResponseAfterTheReaderSwitchedSessionNeverReachesTheOtherTranscript() = runBlocking {
        val (repo, _) = repository()
        val key = seed(repo, window = listOf(message("w1")), total = 3)
        val other = SessionKey(backend.id, "other-process")
        val release = CountDownLatch(1)
        gate.set(release)
        pageBody = page(listOf(message("o1")), hasMore = true, nextBefore = 1)

        val page = async(Dispatchers.IO) { repo.loadOlder(key) }
        assertTrue(reached.await(5, TimeUnit.SECONDS))
        repo.focus(other)
        repo.handleFrame(backend.id, snapshot(other.slotKey, "session-other", listOf(message("x1")), total = 2))

        gate.set(null)
        release.countDown()
        // Discarded, not prepended: the transcript is gone, so the page has nowhere to go.
        assertTrue(page.await().isFailure)
        assertEquals(listOf("x1"), repo.details.value.getValue(other).entries.ids())
        assertFalse("the abandoned transcript must not be republished", repo.details.value.containsKey(key))
        assertEquals(0, repo.history.value.getValue(key).pages)
    }

    @Test fun anAcceptedPageIsWrittenToTheEncryptedSnapshotStore() = runBlocking {
        val (repo, cache) = repository()
        val key = seed(repo, window = listOf(message("w1")), total = 3)
        pageBody = page(listOf(message("o1"), message("o2")), hasMore = false, nextBefore = null)
        assertTrue(repo.loadOlder(key).isSuccess)
        // Leaving the session flushes immediately instead of waiting for the debounce.
        repo.unfocus(key)
        withTimeout(5_000) { while (cache.saved.isEmpty()) delay(20) }
        assertEquals(key.slotKey, cache.saved.last().first.processInstanceId)
        assertEquals(listOf("o1", "o2", "w1"), cache.saved.last().second.entries.ids())
    }

    /* ---------------------------------------------------------------- fixtures */

    private fun serve(exchange: FixtureExchange) {
        val path = exchange.requestURI.path
        if (path.endsWith("/entries")) {
            entryCalls += exchange.requestURI.query.orEmpty()
            reached.countDown()
            gate.get()?.await(10, TimeUnit.SECONDS)
            reply(exchange, pageBody, pageStatus)
            return
        }
        reply(exchange, "{}", 404)
    }

    private fun repository(): Pair<LivePiRepository, RecordingCache> {
        val cache = RecordingCache().also { caches += it }
        val repo = LivePiRepository(MutableStateFlow(listOf(backend)), scope, cookies, cache)
        repositories += repo
        return repo to cache
    }

    private suspend fun seed(
        repo: LivePiRepository,
        window: List<JsonElement>,
        total: Int,
        sessionId: String = "session-fixture",
        eventSequence: Long = 0,
    ): SessionKey {
        assertTrue(repo.awaitBackend(backend.id))
        val key = SessionKey(backend.id, process)
        repo.focus(key)
        repo.handleFrame(backend.id, snapshot(process, sessionId, window, total, eventSequence))
        withTimeout(5_000) { while (repo.details.value[key] == null) delay(10) }
        return key
    }

    private fun snapshot(
        processId: String,
        sessionId: String,
        entries: List<JsonElement>,
        total: Int,
        eventSequence: Long = 0,
    ) = buildJsonObject {
        put("type", "live_session_snapshot")
        put("data", pidashJson.encodeToJsonElement(LiveDetail.serializer(), LiveDetail(
            summary = LiveSummary(
                processInstanceId = processId,
                sessionId = sessionId,
                cwd = "/allowed/project",
                eventSequence = eventSequence,
            ),
            entries = entries,
            totalEntries = total,
            entriesTruncated = total > entries.size,
        )).jsonObject)
    }

    private fun page(entries: List<JsonElement>, hasMore: Boolean, nextBefore: Int?): String =
        """{"result":{"entries":${entries.joinToString(",", "[", "]")},"hasMore":$hasMore,"nextBefore":${nextBefore ?: "null"}}}"""

    private fun message(id: String) = buildJsonObject { put("type", "message"); put("id", id) }

    // A streaming row carries no top-level id; its stable name is the server entry id.
    private fun List<*>.ids() = map { entry ->
        val obj = entry as JsonObject
        (obj["id"] ?: (obj["data"] as? JsonObject)?.get("entryId"))!!.toString().trim('"')
    }

    private fun reply(exchange: FixtureExchange, body: String, status: Int = 200) {
        exchange.responseHeaders.set("Content-Type", "application/json")
        val bytes = body.toByteArray()
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private class MemoryCookies : LiveCookieStore {
        private val values = ConcurrentHashMap<String, String>()
        override fun load(backend: Backend): String? = values[liveCookieBinding(backend)]
        override fun save(backend: Backend, cookie: String?) {
            if (cookie == null) values.remove(liveCookieBinding(backend)) else values[liveCookieBinding(backend)] = cookie
        }
    }

    /** Records writes, never returns a disk snapshot: the paging path must not depend on one. */
    private class RecordingCache : LiveDetailCache by NoLiveDetailCache {
        val saved = CopyOnWriteArrayList<Pair<LiveDetailCacheKey, LiveDetail>>()
        override suspend fun save(key: LiveDetailCacheKey, detail: LiveDetail, now: Long): Boolean {
            saved += key to detail
            return true
        }
        override suspend fun load(key: LiveDetailCacheKey, now: Long): LiveCachedDetail? = null
        override suspend fun stats(): LiveDetailCacheStats = LiveDetailCacheStats()
    }
}