package com.sam.pidash.data.repo

import com.sam.pidash.data.local.AesGcmLiveDetailCipher
import com.sam.pidash.data.local.EncryptedLiveDetailCache
import com.sam.pidash.data.local.LastSession
import com.sam.pidash.data.local.LastSessionStore
import com.sam.pidash.data.local.LiveCachedDetail
import com.sam.pidash.data.local.LiveCookieStore
import com.sam.pidash.data.local.LiveDetailCache
import com.sam.pidash.data.local.LiveDetailCacheKey
import com.sam.pidash.data.local.SessionListCache
import com.sam.pidash.data.local.liveCookieBinding
import com.sam.pidash.data.local.liveDetailCacheKey
import com.sam.pidash.data.remote.FixtureExchange
import com.sam.pidash.data.remote.LiveSessionClient
import com.sam.pidash.data.remote.LoopbackHttpServer
import com.sam.pidash.data.remote.pidashJson
import com.sam.pidash.domain.model.Backend
import com.sam.pidash.domain.model.LiveDetail
import com.sam.pidash.domain.model.LiveSummary
import com.sam.pidash.domain.model.SessionKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import javax.crypto.KeyGenerator

/**
 * Startup behavior of the local snapshot read (docs/startup-cache-result.md): a cold session
 * must know it is reading disk, keep a cached snapshot when the network fails, and never leave
 * a pending key behind after a session switch.
 */
class LiveStartupCacheTest {
    private val backend = Backend("backend", "offline", "http://127.0.0.1:1", "token")
    private val cookie = "a".repeat(64)
    private val summary = LiveSummary("process", "session", cwd = "/fixture")
    private val key = SessionKey(backend.id, summary.processInstanceId)
    private val otherKey = SessionKey(backend.id, "other-process")
    private val diskDetail = LiveDetail(summary, entries = listOf(buildJsonObject { put("text", "from disk") }))
    private val cookies = MemoryCookies()
    private val last = RecordingLastSessionStore(LastSession(backend.id, key.slotKey, 123))
    private val lists = StubSessionListCache()
    private lateinit var directory: java.nio.file.Path
    private lateinit var scope: CoroutineScope
    private lateinit var server: LoopbackHttpServer

    @Before fun setup() = runBlocking {
        directory = java.nio.file.Files.createTempDirectory("pidash-startup-cache")
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        cookies.save(backend, cookie)
        server = LoopbackHttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange -> exchange.respond(401, """{"error":"authentication_required"}""") }
        server.start()
    }

    @After fun teardown() {
        scope.cancel()
        server.stop(0)
        directory.toFile().deleteRecursively()
    }

    @Test fun focusShowsCachePendingAndAbsentSnapshotClearsItWithoutDetail() = runBlocking {
        val gated = GatedCache(EncryptedLiveDetailCache(directory.toFile(), AesGcmLiveDetailCipher { aesKey }))
        val repo = repository(gated)
        try {
            repo.focus(key)
            withTimeout(5000) { gated.awaitLoadStarted() }
            assertTrue(repo.cacheLoading.value.contains(key))
            assertNull(repo.details.value[key])

            gated.release()
            withTimeout(5000) { while (repo.cacheLoading.value.contains(key)) delay(10) }
            // Nothing was cached: the placeholder ends and the screen falls back to first sync.
            assertNull(repo.details.value[key])
            assertFalse(repo.cachedSnapshots.value.containsKey(key))
        } finally { repo.close() }
    }

    @Test fun diskSnapshotShowsWhileTheFirstServerSyncIsStillRunning() = runBlocking {
        val disk = EncryptedLiveDetailCache(directory.toFile(), AesGcmLiveDetailCipher { aesKey })
        assertTrue(disk.save(liveDetailCacheKey(backend, cookie, key.slotKey)!!, diskDetail, 1000))
        val serverDetail = diskDetail.copy(entries = listOf(buildJsonObject { put("text", "from server") }))
        server.createContext("/") { exchange ->
            // A slow first sync is exactly the window the cached snapshot has to fill.
            Thread.sleep(400)
            exchange.respond(200, pidashJson.encodeToString(LiveDetail.serializer(), serverDetail))
        }
        val repo = repository(disk, serverPort = true)
        try {
            repo.focus(key)
            withTimeout(5000) { while (!repo.cachedSnapshots.value.containsKey(key)) delay(10) }
            assertEquals("from disk", entryText(repo.details.value.getValue(key)))
            // The disk snapshot still owns the screen: this is not the first-sync spinner.
            assertNull(repo.cacheLoading.value.singleOrNull()?.takeIf { !repo.details.value.containsKey(key) })

            val refreshed = launch { repo.refresh(key) }
            refreshed.join()
            assertEquals("from server", entryText(repo.details.value.getValue(key)))
            assertFalse(repo.cachedSnapshots.value.containsKey(key))
            assertFalse(repo.cacheLoading.value.contains(key))
        } finally { repo.close() }
    }

    @Test fun failedSyncKeepsTheCachedSnapshotAndRecordsItsError() = runBlocking {
        val disk = EncryptedLiveDetailCache(directory.toFile(), AesGcmLiveDetailCipher { aesKey })
        assertTrue(disk.save(liveDetailCacheKey(backend, cookie, key.slotKey)!!, diskDetail, 1000))
        // Connection refused, not 401: a transient failure must not drop the disk snapshot.
        server.stop(0)
        val repo = LivePiRepository(
            MutableStateFlow(listOf(backend)), scope, cookies, disk, lists, last,
            clock = { 1000 },
            clientFactory = { configured, store -> LiveSessionClient(configured.copy(baseUrl = serverUrl()), store) },
        )
        try {
            repo.focus(key)
            withTimeout(5000) { while (!repo.cachedSnapshots.value.containsKey(key)) delay(10) }
            repo.refresh(key)
            assertTrue(repo.errors.value.containsKey(key))
            assertEquals(diskDetail, repo.details.value[key])
            assertTrue(repo.cachedSnapshots.value.containsKey(key))
            assertFalse(repo.cacheLoading.value.contains(key))
        } finally { repo.close() }
    }

    @Test fun switchingSessionDoesNotLeaveTheOldKeyPending() = runBlocking {
        val repo = repository(EncryptedLiveDetailCache(directory.toFile(), AesGcmLiveDetailCipher { aesKey }))
        try {
            repo.focus(key)
            repo.focus(otherKey)
            repo.unfocus(otherKey)
            withTimeout(5000) { while (repo.cacheLoading.value.isNotEmpty()) delay(10) }
            assertFalse(repo.cacheLoading.value.contains(key))
            assertFalse(repo.cacheLoading.value.contains(otherKey))
        } finally { repo.close() }
    }

    private fun repository(disk: LiveDetailCache, serverPort: Boolean = false): LivePiRepository = LivePiRepository(
        MutableStateFlow(listOf(backend)), scope, cookies, disk, lists, last,
        clock = { 1000 },
        clientFactory = { configured, store ->
            LiveSessionClient(if (serverPort) configured.copy(baseUrl = serverUrl()) else configured, store)
        },
    )

    private fun serverUrl(): String = "http://127.0.0.1:${server.address.port}"

    private fun entryText(detail: LiveDetail): String =
        detail.entries.single().jsonObject.getValue("text").jsonPrimitive.content

    private fun FixtureExchange.respond(status: Int, body: String) {
        val bytes = body.toByteArray()
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    /** Holds `load` open so the pending window can be observed from a test thread. */
    private class GatedCache(private val inner: LiveDetailCache) : LiveDetailCache by inner {
        private val gate = CompletableDeferred<Unit>()
        private val started = CompletableDeferred<Unit>()
        fun release() { gate.complete(Unit) }
        suspend fun awaitLoadStarted() = started.await()
        override suspend fun load(key: LiveDetailCacheKey, now: Long): LiveCachedDetail? {
            started.complete(Unit)
            gate.await()
            return inner.load(key, now)
        }
    }

    private class MemoryCookies : LiveCookieStore {
        private val values = mutableMapOf<String, String>()
        override fun load(backend: Backend): String? = values[liveCookieBinding(backend)]
        override fun save(backend: Backend, cookie: String?) {
            if (cookie == null) values.remove(liveCookieBinding(backend)) else values[liveCookieBinding(backend)] = cookie
        }
    }

    private class StubSessionListCache : SessionListCache {
        override suspend fun load(backend: Backend): List<LiveSummary>? = null
        override suspend fun save(backend: Backend, list: List<LiveSummary>) = Unit
        override suspend fun clear(backendId: String) = Unit
        override suspend fun clearAll() = Unit
    }

    private class RecordingLastSessionStore(initial: LastSession?) : LastSessionStore {
        private val value = MutableStateFlow(initial)
        override val last: Flow<LastSession?> = value
        override suspend fun save(value: LastSession) { this.value.value = value }
        override suspend fun clear() { value.value = null }
    }

    private companion object {
        val aesKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    }
}