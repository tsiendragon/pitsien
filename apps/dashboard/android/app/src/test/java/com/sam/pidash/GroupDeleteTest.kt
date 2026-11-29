package com.sam.pidash

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sam.pidash.data.local.LiveCookieStore
import com.sam.pidash.data.local.NoLiveDetailCache
import com.sam.pidash.data.local.liveCookieBinding
import com.sam.pidash.data.remote.FixtureExchange
import com.sam.pidash.data.remote.LiveSessionClient
import com.sam.pidash.data.remote.LoopbackHttpServer
import com.sam.pidash.data.repo.LivePiRepository
import com.sam.pidash.domain.model.Backend
import com.sam.pidash.domain.model.machineSessionSections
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Deleting a Live session group: the real DELETE shape plus the repository refresh.
 * Mirrors [GroupRenameTest]; every fixture token/cookie is synthetic and stays on loopback.
 */
@RunWith(AndroidJUnit4::class)
class GroupDeleteTest {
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
    private lateinit var client: LiveSessionClient
    private val cookies = MemoryCookies()
    private val calls = CopyOnWriteArrayList<Call>()
    private val repositories = CopyOnWriteArrayList<LivePiRepository>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val cookie = "c".repeat(64)
    private val process = "process-fixture"
    private val bothGroups =
        """{"groups":[{"id":"work","name":"Work","sessionIds":["session-fixture"]},{"id":"personal","name":"Personal"}]}"""
    @Volatile private var handler: (FixtureExchange) -> Unit = { reply(it, "{}") }

    @Before fun setup() {
        server = LoopbackHttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            calls += Call(exchange.requestMethod, exchange.requestURI.path, exchange.requestBody.bufferedReader().readText())
            handler(exchange)
        }
        server.start()
        backend = Backend("backend-fixture", "test", "http://127.0.0.1:${server.address.port}", "edge-fixture")
        client = LiveSessionClient(backend, cookies)
        cookies.save(backend, cookie)
    }

    @After fun teardown() {
        scope.cancel()
        repositories.forEach { it.close() }
        client.close()
        server.stop(0)
    }

    private suspend fun repository(): LivePiRepository {
        handler = { when (it.requestURI.path) {
            "/api/live-sessions" -> reply(it, """{"sessions":[{"processInstanceId":"$process","sessionId":"session-fixture","cwd":"/allowed"}]}""")
            "/api/live-session-meta" -> reply(it, """{"meta":{}}""")
            "/api/live-session-order" -> reply(it, """{"order":[],"sectionOrder":[]}""")
            "/api/live-sessions/repo-candidates" -> reply(it, """{"repos":[]}""")
            else -> reply(it, bothGroups)
        } }
        val repo = LivePiRepository(MutableStateFlow(listOf(backend)), scope, cookies, NoLiveDetailCache).also { repositories.add(it) }
        withTimeout(5000) { while (repo.candidates(backend.id).isFailure) delay(20) }
        assertTrue(repo.refreshMachine(backend.id).isSuccess)
        return repo
    }

    @Test fun deleteSendsTheDeleteMethodAndAdoptsTheServerGroups() = runBlocking {
        val repo = repository()
        handler = { reply(it, """{"ok":true,"groups":[{"id":"personal","name":"Personal"}]}""") }
        calls.clear()

        assertTrue(repo.deleteGroup(backend.id, "work").isSuccess)

        val call = calls.single()
        assertEquals("DELETE", call.method)
        assertEquals("/api/live-session-groups/work", call.path)
        val organization = repo.organization.value[backend.id]!!
        assertEquals(listOf("personal"), organization.groups.map { it.id })
        assertTrue(organization.loaded)
        assertEquals(null, organization.error)
    }

    @Test fun deletedGroupMembersFallBackToTheUngroupedSection() = runBlocking {
        val repo = repository()
        assertEquals(
            listOf("work"),
            machineSessionSections(backend.id, repo.sessions.value, repo.organization.value[backend.id]!!).map { it.id },
        )
        handler = { reply(it, """{"ok":true,"groups":[{"id":"personal","name":"Personal"}]}""") }

        assertTrue(repo.deleteGroup(backend.id, "work").isSuccess)

        // The session itself is never removed, only its group membership.
        assertEquals(listOf("session-fixture"), repo.sessions.value.map { it.summary.sessionId })
        val sections = machineSessionSections(backend.id, repo.sessions.value, repo.organization.value[backend.id]!!)
        assertEquals(listOf("__ungrouped"), sections.map { it.id })
        assertEquals(listOf("session-fixture"), sections.single().sessions.map { it.summary.sessionId })
    }

    @Test fun malformedGroupIdNeverReachesTheNetwork() = runBlocking {
        calls.clear()
        listOf("../../auth", "work/../members", "", "a".repeat(161), "work group").forEach { id ->
            val result = runCatching { client.deleteGroup(id) }
            assertTrue("应拒绝非法分组标识：" + id, result.isFailure)
            assertEquals("无效分组标识", result.exceptionOrNull()?.message)
        }
        assertTrue(calls.isEmpty())
        // A server-side rejection is reported, never retried.
        handler = { reply(it, """{"error":"group_not_found"}""", 404) }
        assertTrue(runCatching { client.deleteGroup("work") }.isFailure)
        assertEquals(1, calls.size)
        assertEquals("DELETE", calls.single().method)
    }

    @Test fun unknownMachineFailsWithoutSending() = runBlocking {
        val repo = repository()
        calls.clear()
        assertTrue(repo.deleteGroup("backend-missing", "work").isFailure)
        assertTrue(calls.isEmpty())
    }

    @Test fun malformedDeleteAcknowledgementLeavesTheGroupListIntact() = runBlocking {
        val repo = repository()
        handler = { reply(it, "{}") }
        calls.clear()

        val result = repo.deleteGroup(backend.id, "work")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("未确认"))
        assertEquals(listOf("work", "personal"), repo.organization.value[backend.id]!!.groups.map { it.id })
        assertEquals(1, calls.size)
    }

    private fun reply(exchange: FixtureExchange, body: String, status: Int = 200) {
        val bytes = body.toByteArray()
        exchange.responseHeaders.set("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }
}