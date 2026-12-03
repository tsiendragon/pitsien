package com.sam.pidash.data.repo

import com.sam.pidash.data.local.AesGcmLiveDetailCipher
import com.sam.pidash.data.local.EncryptedLiveDetailCache
import com.sam.pidash.data.local.LastSession
import com.sam.pidash.data.local.LastSessionStore
import com.sam.pidash.data.local.LiveCookieStore
import com.sam.pidash.data.local.SessionListCache
import com.sam.pidash.data.local.liveCookieBinding
import com.sam.pidash.data.local.liveDetailCacheKey
import com.sam.pidash.data.remote.LiveSessionClient
import com.sam.pidash.data.remote.LoopbackHttpServer
import com.sam.pidash.domain.model.Backend
import com.sam.pidash.domain.model.LiveDetail
import com.sam.pidash.domain.model.LiveSummary
import com.sam.pidash.domain.model.SessionKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator

class LivePiRepositoryOfflineTest {
    private val backend = Backend("backend", "offline", "http://127.0.0.1:1", "token")
    private val cookie = "a".repeat(64)
    private val summary = LiveSummary("process", "session", cwd = "/fixture")
    private val key = SessionKey(backend.id, summary.processInstanceId)
    private val detail = LiveDetail(summary, entries = listOf(buildJsonObject { put("text", "from disk") }))
    private val cookies = MemoryCookies()
    private val lists = RecordingSessionListCache()
    private val last = RecordingLastSessionStore(LastSession(backend.id, key.slotKey, 123))
    private lateinit var directory: java.nio.file.Path
    private lateinit var scope: CoroutineScope
    private lateinit var server: LoopbackHttpServer

    @Before fun setup() = runBlocking {
        directory = java.nio.file.Files.createTempDirectory("pidash-offline-repository")
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        cookies.save(backend, cookie)
        lists.cached[backend.id] = listOf(summary)
        server = LoopbackHttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val body = """{"error":"authentication_required"}""".toByteArray()
            exchange.sendResponseHeaders(401, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
    }

    @After fun teardown() {
        scope.cancel()
        server.stop(0)
        directory.toFile().deleteRecursively()
    }

    @Test fun coldStartRestoresRowsAndReadOnlyDiskDetailWithoutMarkingListAuthoritative() = runBlocking {
        val disk = EncryptedLiveDetailCache(directory.toFile(), AesGcmLiveDetailCipher { aesKey })
        assertTrue(disk.save(liveDetailCacheKey(backend, cookie, key.slotKey)!!, detail))
        val connectedBackend = backend.copy(baseUrl = "http://127.0.0.1:${server.address.port}")
        val client = LiveSessionClient(connectedBackend, cookies)
        // Stop after constructing the real client so every request fails with IOException.
        server.stop(0)
        val repo = LivePiRepository(
            MutableStateFlow(listOf(backend)), scope, cookies, disk, lists, last,
            clock = { 1000 }, clientFactory = { _, _ -> client },
        )
        try {
            withTimeout(5000) { while (repo.sessions.value.isEmpty()) delay(10) }
            assertEquals(listOf(summary), repo.sessions.value.map { it.summary })
            assertFalse(repo.fullyListedBackends.contains(backend.id))
            repo.setForeground(true)
            repo.focus(key)
            withTimeout(5000) { while (!repo.cachedSnapshots.value.containsKey(key)) delay(10) }
            assertEquals("from disk", repo.details.value.getValue(key).entries.single().jsonObject.getValue("text").jsonPrimitive.content)
            assertTrue(repo.cachedSnapshots.value.containsKey(key))
            assertFalse(repo.fullyListedBackends.contains(backend.id))
            withTimeout(5000) { while (last.last.first()?.openedAt != 1000L) delay(10) }
            assertEquals(key, last.last.first()?.let { SessionKey(it.backendId, it.processInstanceId) })
        } finally {
            repo.close()
            client.close()
        }
    }

    @Test fun unauthorizedFailureClearsSummaryAndLastSessionStores() = runBlocking {
        val repo = LivePiRepository(
            MutableStateFlow(listOf(backend)), scope, cookies, sessionListCache = lists, lastSessionStore = last,
            clientFactory = { configured, store ->
                LiveSessionClient(
                    configured.copy(baseUrl = "http://127.0.0.1:${server.address.port}"), store,
                    OkHttpClient.Builder().connectTimeout(1, TimeUnit.SECONDS).build(),
                )
            },
        )
        try {
            assertTrue(repo.awaitBackend(backend.id))
            assertTrue(repo.refreshMachine(backend.id).isFailure)
            withTimeout(5000) { while (backend.id !in lists.cleared) delay(10) }
            assertEquals(listOf(backend.id), lists.cleared)
            assertEquals(1, last.clearCalls)
            assertNull(last.last.first())
        } finally { repo.close() }
    }

    @Test fun fullServerListReplacesCachedRowsAndPersistsTheAuthoritativeList() = runBlocking {
        val repo = LivePiRepository(
            MutableStateFlow(listOf(backend)), scope, cookies, sessionListCache = lists, lastSessionStore = last,
            clientFactory = { configured, store ->
                LiveSessionClient(configured.copy(baseUrl = "http://127.0.0.1:${server.address.port}"), store)
            },
        )
        try {
            assertTrue(repo.awaitBackend(backend.id))
            withTimeout(5000) { while (repo.sessions.value.isEmpty()) delay(10) }
            assertEquals(summary, repo.sessions.value.single().summary)
            assertFalse(repo.fullyListedBackends.contains(backend.id))
            server.createContext("/") { exchange ->
                val body = when (exchange.requestURI.path) {
                    "/api/live-sessions" -> """{"sessions":[{"processInstanceId":"new-process","sessionId":"new-session","cwd":"/fixture"}]}"""
                    "/api/live-session-meta" -> """{"meta":{}}"""
                    "/api/live-session-groups" -> """{"groups":[]}"""
                    "/api/live-session-order" -> """{"order":[],"sectionOrder":[]}"""
                    else -> "{}"
                }.toByteArray()
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            assertTrue(repo.refreshMachine(backend.id).isSuccess)
            assertEquals("new-process", repo.sessions.value.single().key.slotKey)
            assertEquals(listOf("new-process"), lists.cached.getValue(backend.id).map { it.processInstanceId })
            assertTrue(repo.fullyListedBackends.contains(backend.id))
            assertNull(last.last.first())
        } finally { repo.close() }
    }

    private class MemoryCookies : LiveCookieStore {
        private val values = mutableMapOf<String, String>()
        override fun load(backend: Backend): String? = values[liveCookieBinding(backend)]
        override fun save(backend: Backend, cookie: String?) {
            if (cookie == null) values.remove(liveCookieBinding(backend)) else values[liveCookieBinding(backend)] = cookie
        }
    }

    private class RecordingSessionListCache : SessionListCache {
        val cached = mutableMapOf<String, List<LiveSummary>>()
        val cleared = CopyOnWriteArrayList<String>()
        override suspend fun load(backend: Backend): List<LiveSummary>? = cached[backend.id]
        override suspend fun save(backend: Backend, list: List<LiveSummary>) { cached[backend.id] = list }
        override suspend fun clear(backendId: String) { cached.remove(backendId); cleared += backendId }
        override suspend fun clearAll() { cached.clear() }
    }

    private class RecordingLastSessionStore(initial: LastSession?) : LastSessionStore {
        private val value = MutableStateFlow(initial)
        val clearCalls get() = cleared.size
        private val cleared = CopyOnWriteArrayList<Unit>()
        override val last: Flow<LastSession?> get() = value
        override suspend fun save(value: LastSession) { this.value.value = value }
        override suspend fun clear() { cleared += Unit; value.value = null }
    }

    private companion object {
        val aesKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    }
}
