package com.sam.pidash

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sam.pidash.data.local.LiveCookieStore
import com.sam.pidash.data.local.NoLiveDetailCache
import com.sam.pidash.data.local.liveCookieBinding
import com.sam.pidash.data.remote.FixtureExchange
import com.sam.pidash.data.remote.LoopbackHttpServer
import com.sam.pidash.data.repo.LivePiRepository
import com.sam.pidash.domain.model.Backend
import com.sam.pidash.domain.model.SessionKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** Queue capability follows the same detail-then-list fallback as the other session commands. */
@RunWith(AndroidJUnit4::class)
class LiveQueueCapabilityTest {
    private data class Call(val method: String, val path: String, val body: String)

    private class MemoryCookies : LiveCookieStore {
        private val values = ConcurrentHashMap<String, String>()
        override fun load(backend: Backend): String? = values[liveCookieBinding(backend)]
        override fun save(backend: Backend, cookie: String?) {
            if (cookie == null) values.remove(liveCookieBinding(backend)) else values[liveCookieBinding(backend)] = cookie
        }
    }

    private lateinit var server: LoopbackHttpServer
    private lateinit var backend: Backend
    private val cookies = MemoryCookies()
    private val calls = CopyOnWriteArrayList<Call>()
    private val repositories = CopyOnWriteArrayList<LivePiRepository>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val cookie = "c".repeat(64)
    private val process = "process-fixture"
    @Volatile private var handler: (FixtureExchange) -> Unit = { reply(it, "{}") }

    @Before fun setup() {
        server = LoopbackHttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            calls += Call(exchange.requestMethod, exchange.requestURI.path, exchange.requestBody.bufferedReader().readText())
            handler(exchange)
        }
        server.start()
        backend = Backend("backend-fixture", "test", "http://127.0.0.1:${server.address.port}", "edge-fixture")
        cookies.save(backend, cookie)
    }

    @After fun teardown() {
        scope.cancel()
        repositories.forEach { it.close() }
        server.stop(0)
    }

    private suspend fun repository(supportsQueue: Boolean): LivePiRepository {
        val capabilities = if (supportsQueue) """["input_queue"]""" else "[]"
        handler = { when (it.requestURI.path) {
            "/api/live-sessions" -> reply(it, """{"sessions":[{"processInstanceId":"$process","sessionId":"session-fixture","cwd":"/allowed","capabilities":$capabilities}]}""")
            "/api/live-session-meta" -> reply(it, """{"meta":{}}""")
            "/api/live-session-order" -> reply(it, """{"order":[],"sectionOrder":[]}""")
            "/api/live-sessions/repo-candidates" -> reply(it, """{"repos":[]}""")
            "/api/live-sessions/$process/commands" -> reply(it, """{"result":{"items":[{"id":"q1","text":"排队消息","channel":"mobile"}],"active":null}}""")
            else -> reply(it, """{"groups":[]}""")
        } }
        val repo = LivePiRepository(MutableStateFlow(listOf(backend)), scope, cookies, NoLiveDetailCache).also { repositories.add(it) }
        withTimeout(5000) { while (repo.candidates(backend.id).isFailure) delay(20) }
        assertTrue(repo.refreshMachine(backend.id).isSuccess)
        return repo
    }

    @Test fun listedCapabilityAllowsQueueBeforeDetailArrives() = runBlocking {
        val repo = repository(supportsQueue = true)
        val key = SessionKey(backend.id, process)
        assertNull(repo.details.value[key])
        calls.clear()

        val result = repo.queue(key)

        assertTrue(result.isSuccess)
        assertEquals(listOf("q1"), result.getOrThrow().items.map { it.id })
        assertNull(repo.errors.value[key])
        assertEquals("POST", calls.single().method)
        assertEquals("/api/live-sessions/$process/commands", calls.single().path)
        assertTrue(calls.single().body.contains(""""type":"get_queue""""))
    }

    @Test fun missingCapabilityKeepsTheOriginalError() = runBlocking {
        val repo = repository(supportsQueue = false)
        val key = SessionKey(backend.id, process)
        assertNull(repo.details.value[key])
        calls.clear()

        val result = repo.queue(key)

        assertTrue(result.isFailure)
        assertEquals("此会话扩展不支持队列查看", result.exceptionOrNull()?.message)
        assertEquals("此会话扩展不支持队列查看", repo.errors.value[key])
        assertTrue(calls.isEmpty())
    }

    private fun reply(exchange: FixtureExchange, body: String, status: Int = 200) {
        val bytes = body.toByteArray()
        exchange.responseHeaders.set("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }
}
