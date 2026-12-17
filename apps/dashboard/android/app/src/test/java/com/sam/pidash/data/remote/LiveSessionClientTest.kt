package com.sam.pidash.data.remote

import com.sam.pidash.data.local.AesGcmLiveDetailCipher
import com.sam.pidash.data.local.EncryptedLiveDetailCache
import com.sam.pidash.data.local.liveDetailCacheKey
import com.sam.pidash.data.local.LiveCookieStore
import com.sam.pidash.data.local.LiveCachedDetail
import com.sam.pidash.data.local.LiveDetailCache
import com.sam.pidash.data.local.LiveDetailCacheKey
import com.sam.pidash.data.local.NoLiveDetailCache
import com.sam.pidash.data.local.liveCookieBinding
import com.sam.pidash.data.repo.LivePiRepository
import com.sam.pidash.domain.model.Backend
import com.sam.pidash.domain.model.LiveDetail
import com.sam.pidash.domain.model.SessionKey
import com.sam.pidash.domain.model.ModelDefinition
import com.sam.pidash.domain.model.ModelProviderRequest
import com.sam.pidash.domain.model.VoicePolishContext
import com.sam.pidash.domain.model.VoicePolishMessage
import kotlinx.coroutines.*
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** All credentials and traffic here are synthetic, confined to ephemeral loopback listeners. */
private const val TOKEN = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

class LiveSessionClientTest {
    private lateinit var server: LoopbackHttpServer
    private lateinit var backend: Backend
    private lateinit var client: LiveSessionClient
    private val cookies = MemoryCookies()
    private val calls = CopyOnWriteArrayList<Call>()
    private val repositories = CopyOnWriteArrayList<LivePiRepository>()
    @Volatile private var handler: (FixtureExchange) -> Unit = { reply(it, "{}") }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val cookie = "a".repeat(64)
    private val process = "process-fixture"
    private val detail = """{"summary":{"processInstanceId":"process-fixture","sessionId":"session-fixture","cwd":"/allowed/project","status":"idle","claim":{"state":"claimed","leaseId":"other-client-lease"}},"entries":[]}"""

    @Before fun setup() {
        server = LoopbackHttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            calls += Call(exchange.requestMethod, exchange.requestURI.path,
                exchange.requestHeaders.getFirst("Origin"), exchange.requestHeaders.getFirst("Authorization"),
                exchange.requestHeaders.getFirst("Cookie"), exchange.requestBody.bufferedReader().readText())
            handler(exchange)
        }
        server.start()
        backend = Backend("backend-fixture", "test", "http://127.0.0.1:${server.address.port}", "edge-fixture")
        client = LiveSessionClient(backend, cookies)
    }
    @After fun teardown() { scope.cancel(); repositories.forEach { it.close() }; client.close(); server.stop(0) }

    @Test fun sudoSecretNeverLeavesAnHttpConnectionButCancellationCan() = runBlocking {
        val result = runCatching { client.command(process, buildJsonObject {
            put("type", "answer_sudo"); put("id", "sudo-fixture"); put("password", "synthetic-secret")
        }) }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("HTTPS") == true)
        assertTrue(calls.isEmpty())
        client.command(process, buildJsonObject { put("type", "answer_sudo"); put("id", "sudo-fixture"); put("cancelled", true) })
        assertEquals(1, calls.size)
        assertFalse(calls.single().body.contains("synthetic-secret"))
        assertFalse(calls.single().body.contains("password"))
    }

    @Test fun tokenSignInUsesOriginAndIndependentCookieWithEdgeAuthorization() = runBlocking {
        handler = {
            when (it.requestURI.path) {
                "/api/live-sessions/auth" -> {
                    it.responseHeaders.add("Set-Cookie", "pi_live_session=$cookie; Path=/api/live-sessions; HttpOnly; SameSite=Strict")
                    reply(it, """{"ok":true,"browserClientId":"native-fixture"}""")
                }
                else -> reply(it, """{"sessions":[]}""")
            }
        }
        client.authenticate(TOKEN)
        assertTrue(client.authorized)
        client.list()
        assertEquals(backend.baseUrl, calls[0].origin)
        assertEquals("Bearer edge-fixture", calls[0].authorization)
        assertNull(calls[0].cookie)
        assertEquals("pi_live_session=$cookie", calls[1].cookie)
        assertTrue(calls.all { it.path.startsWith("/api/live-sessions") })
    }

    @Test fun wordUploadSendsBase64AndReturnsTheHostPath() = runBlocking {
        handler = { reply(it, """{"ok":true,"paths":["/tmp/pi-dashboard-uploads/1-report.docx"]}""") }
        val paths = client.uploadFiles(listOf(FileAttachments.UploadRequest("report.docx", "UEsDBAo=", 5)))
        assertEquals(listOf("/tmp/pi-dashboard-uploads/1-report.docx"), paths)
        assertEquals("POST", calls.single().method)
        assertEquals("/api/upload-files", calls.single().path)
        assertTrue(calls.single().body.contains("report.docx"))
        assertTrue(calls.single().body.contains("UEsDBAo="))
    }

    @Test fun pdfPreviewDownloadsRawBytesFromTheFileEndpoint() = runBlocking {
        handler = {
            assertTrue(it.requestURI.query.contains("raw=1"))
            replyBytes(it, "%PDF-1.7".toByteArray(), "application/pdf")
        }
        val bytes = client.readBinaryFile("/tmp/知识库/report.pdf")
        assertEquals("%PDF-1.7", bytes.toString(Charsets.UTF_8))
        assertEquals("/api/file-read", calls.single().path)
    }

    @Test fun fileDownloadUsesEncodedPathFixedOriginAndBothCredentials() = runBlocking {
        cookies.save(backend, cookie)
        val payload = byteArrayOf(0x50, 0x4b, 0, 1, -1)
        var rawQuery: String? = null
        handler = {
            rawQuery = it.requestURI.rawQuery
            replyBytes(it, payload, "application/zip")
        }
        val bytes = client.downloadFile("/tmp/知识库/a+b & report.zip")
        assertArrayEquals(payload, bytes)
        assertEquals("path=%2Ftmp%2F%E7%9F%A5%E8%AF%86%E5%BA%93%2Fa%2Bb+%26+report.zip", rawQuery)
        assertEquals("GET", calls.single().method)
        assertEquals("/api/local-file/download", calls.single().path)
        assertEquals(backend.baseUrl, calls.single().origin)
        assertEquals("Bearer edge-fixture", calls.single().authorization)
        assertEquals("pi_live_session=$cookie", calls.single().cookie)
    }

    @Test fun fileDownloadMapsReadableErrorsAndClearsOnlyExpiredLiveAuthorization() = runBlocking {
        cookies.save(backend, cookie)
        mapOf(
            404 to "文件不存在",
            403 to "拒绝下载",
            401 to "授权失效",
            413 to "文件过大",
            500 to "HTTP 500",
        ).forEach { (status, message) ->
            handler = { reply(it, """{"error":"download_fixture"}""", status) }
            val error = runCatching { client.downloadFile("/tmp/archive.zip") }.exceptionOrNull()
            assertTrue("HTTP $status: ${error?.message}", error is LiveApiException && error.message.orEmpty().contains(message))
        }
        assertTrue("an edge/ordinary 401 must not erase the paired cookie", client.authorized)
        handler = { reply(it, """{"error":"authentication_required"}""", 401) }
        assertTrue(runCatching { client.downloadFile("/tmp/archive.zip") }.isFailure)
        assertFalse(client.authorized)
    }

    @Test fun fileDownloadRejectsDeclaredAndUndeclaredOversizeBodies() = runBlocking {
        handler = {
            it.sendResponseHeaders(200, 33)
            it.close()
        }
        val declared = runCatching { client.downloadFile("/tmp/archive.zip", maxBytes = 32) }.exceptionOrNull()
        assertTrue(declared?.message.orEmpty().contains("文件过大"))

        handler = {
            it.sendResponseHeaders(200, -1)
            it.responseBody.use { output -> output.write(ByteArray(33)) }
        }
        val streamed = runCatching { client.downloadFile("/tmp/archive.zip", maxBytes = 32) }.exceptionOrNull()
        assertTrue(streamed?.message.orEmpty().contains("文件过大"))
    }

    @Test fun fileDownloadTreatsEverySuccessfulMimeAsOpaqueBytesAndNeverFollowsRedirects() = runBlocking {
        listOf(
            "application/zip", "application/octet-stream", "application/vnd.example.binary",
            "text/plain", "text/plain; charset=utf-8", "application/json", "application/problem+json",
        ).forEach { mime ->
            val payload = "content served as $mime".toByteArray()
            handler = { replyBytes(it, payload, mime) }
            assertArrayEquals(mime, payload, client.downloadFile("/tmp/file"))
        }

        val before = calls.size
        handler = {
            it.responseHeaders.add("Location", "http://127.0.0.1:1/stolen")
            reply(it, "{}", 307)
        }
        assertTrue(runCatching { client.downloadFile("/tmp/archive.zip") }.isFailure)
        assertEquals(before + 1, calls.size)
    }

    @Test fun invalidDownloadPathsFailBeforeSendingCredentials() = runBlocking {
        cookies.save(backend, cookie)
        listOf("relative.zip", "/tmp/a\u0000b.zip", "", "/tmp/" + "a".repeat(5000)).forEach { path ->
            assertTrue(runCatching { client.downloadFile(path) }.isFailure)
        }
        assertTrue(runCatching { client.downloadFile("/tmp/a.zip", maxBytes = 0) }.isFailure)
        assertTrue(calls.isEmpty())
    }

    @Test fun repositoryExposesTheSameBoundedDownload() = runBlocking {
        val repo = repository()
        handler = { replyBytes(it, byteArrayOf(0, 1, 2), "application/octet-stream") }
        assertArrayEquals(byteArrayOf(0, 1, 2), repo.downloadFile(backend.id, "/tmp/archive.zip").getOrThrow())
        assertEquals("/api/local-file/download", calls.single().path)
        assertTrue(calls.none { it.path.endsWith("/claim") || it.path.endsWith("/commands") })
    }

    @Test fun skillsPassTheSessionCwdAndDecodeTheList() = runBlocking {
        var query = ""
        handler = {
            query = it.requestURI.query.orEmpty()
            reply(it, """[{"name":"pdf-tools","description":"PDF"},{"name":"review","description":"Code"}]""")
        }
        val skills = client.skills("/work/project")
        assertEquals(listOf("pdf-tools", "review"), skills.map { it.name })
        assertEquals("/api/skills", calls.single().path)
        assertTrue(query.contains("cwd=") && query.contains("work") && query.contains("project"))
        assertTrue(calls.single().body.isEmpty())
    }

    @Test fun modelProviderListIsReadAndSavedWithoutEchoingTheKey() = runBlocking {
        handler = { reply(it, """{"providers":[{"id":"custom","api":"openai-completions","baseUrl":"https://llm.example/v1","hasKey":true,"keySource":"stored","models":[{"id":"my-model","contextWindow":32000,"maxTokens":4096}]}]}""") }
        val providers = client.modelProviders()
        assertEquals("custom", providers.single().id)
        assertEquals("my-model", providers.single().models.single().id)

        handler = { reply(it, """{"provider":{"id":"custom","api":"openai-completions","baseUrl":"https://llm.example/v1","hasKey":true,"models":[{"id":"my-model"}]},"allowlistChanged":true,"requiresSessionRestart":true}""") }
        val saved = client.saveModelProvider(
            "custom",
            ModelProviderRequest(
                api = "openai-completions",
                baseUrl = "https://llm.example/v1",
                apiKey = "synthetic-key",
                models = listOf(ModelDefinition("my-model", contextWindow = 32000, maxTokens = 4096)),
            ),
        )
        assertTrue(saved.allowlistChanged)
        assertEquals("PUT", calls.last().method)
        assertEquals("/api/model-config/providers/custom", calls.last().path)
        assertTrue(calls.last().body.contains("synthetic-key"))
    }

    @Test fun codexOAuthUsesAuthenticatedAttemptRoutesWithoutTokens() = runBlocking {
        cookies.save(backend, cookie)
        handler = { when {
            it.requestURI.path == "/api/codex-auth/attempts" && it.requestMethod == "POST" ->
                reply(it, """{"attempt":"attempt-fixture","method":"device_code"}""")
            it.requestURI.path == "/api/codex-auth/attempts/attempt-fixture" ->
                reply(it, """{"status":"working","events":[{"type":"device_code","userCode":"ABCD-1234","verificationUri":"https://auth.openai.com/codex/device","intervalSeconds":3}]}""")
            it.requestURI.path.endsWith("/answer") -> reply(it, "{}")
            it.requestURI.path.endsWith("/cancel") -> reply(it, "{}")
            it.requestURI.path == "/api/codex-auth/status" -> reply(it, """{"signedIn":true,"accountId":"account-fixture"}""")
            it.requestURI.path == "/api/codex-auth" && it.requestMethod == "DELETE" -> reply(it, "{}")
            else -> reply(it, "{}", 404)
        } }
        val started = client.startCodexAuth("device_code")
        assertEquals("attempt-fixture", started.attempt)
        assertEquals("device_code", started.method)
        assertEquals("ABCD-1234", client.codexAuthAttempt(started.attempt).deviceCode?.userCode)
        client.answerCodexAuth(started.attempt, "https://localhost:1455/auth/callback?code=fixture")
        client.cancelCodexAuth(started.attempt)
        assertEquals("account-fixture", client.codexAuthStatus().accountId)
        client.deleteCodexAuth()
        assertEquals(listOf("POST", "GET", "POST", "POST", "GET", "DELETE"), calls.map { it.method })
        assertEquals(listOf(
            "/api/codex-auth/attempts",
            "/api/codex-auth/attempts/attempt-fixture",
            "/api/codex-auth/attempts/attempt-fixture/answer",
            "/api/codex-auth/attempts/attempt-fixture/cancel",
            "/api/codex-auth/status",
            "/api/codex-auth",
        ), calls.map { it.path })
        assertEquals("""{"method":"device_code"}""", calls.first().body)
        assertTrue(calls[2].body.contains("\"value\":"))
        assertTrue(calls.all { it.cookie == "pi_live_session=$cookie" })
        assertTrue(calls.none { it.body.contains("access") || it.body.contains("refresh") })
        val count = calls.size
        assertTrue(runCatching { client.startCodexAuth("other") }.isFailure)
        assertTrue(runCatching { client.codexAuthAttempt("../../status") }.isFailure)
        assertTrue(runCatching { client.answerCodexAuth(started.attempt, " ") }.isFailure)
        assertEquals(count, calls.size)
    }

    @Test fun voicePolishPostsTheSmallContextAndDecodesTheCleanup() = runBlocking {
        handler = { reply(it, """{"text":"帮我检查这个 API。","polished":true,"model":"qwen-small"}""") }
        val result = client.polishVoice(
            "帮我 check 这个 a p i",
            VoicePolishContext(
                title = "修复登录",
                cwd = "/work/app",
                draft = "先看 README",
                recent = listOf(VoicePolishMessage("user", "登录在哪里？")),
            ),
        )
        assertEquals("帮我检查这个 API。", result.text)
        assertEquals(true, result.polished)
        assertEquals("POST", calls.single().method)
        assertEquals("/api/asr/polish", calls.single().path)
        assertTrue(calls.single().body.contains("/work/app"))
        assertTrue(calls.single().body.contains("登录在哪里？"))
        assertTrue(calls.single().body.contains("帮我 check"))
    }

    @Test fun organizationAndGroupEditsUseExistingProtectedEndpointsWithoutClaiming() = runBlocking {
        cookies.save(backend, cookie)
        handler = { if (it.requestURI.path == "/api/live-session-order") reply(it, """{"order":["session-fixture"],"sectionOrder":["work"]}""")
            else reply(it, """{"groups":[{"id":"work","name":"Work","sessionIds":["session-fixture"],"createdAt":"fixture"}]}""") }
        val org = client.organization()
        assertTrue(org.loaded)
        assertEquals("Work", org.groups.single().name)
        assertEquals(listOf("session-fixture"), org.order.order)
        client.createGroup("Another")
        client.moveGroup(process, "work")
        client.moveGroup(process, "work", "session-fixture")
        assertEquals(listOf("GET", "GET", "POST", "POST", "DELETE"), calls.map { it.method })
        assertTrue(calls.all { it.origin == backend.baseUrl && it.cookie == "pi_live_session=$cookie" && it.authorization == "Bearer edge-fixture" })
        assertTrue(calls.none { it.path.endsWith("/claim") || it.path.endsWith("/commands") || it.path.contains("/chat/") })
        assertTrue(calls[3].body.contains("\"processInstanceId\":\"$process\""))
        assertEquals("/api/live-session-groups/work/members/session-fixture", calls.last().path)
    }

    @Test fun orderAndAppearanceWritesUseProtectedEndpoints() = runBlocking {
        cookies.save(backend, cookie)
        handler = { if (it.requestURI.path == "/api/live-session-order") reply(it, """{"ok":true,"order":["session-fixture"]}""") else reply(it, """{"ok":true}""") }
        assertEquals(listOf("session-fixture"), client.saveOrder(listOf("session-fixture")).order)
        client.patchMeta(process, null, null, "🐱", "#5287be")
        assertEquals(listOf("PUT", "PATCH"), calls.map { it.method })
        assertEquals("/api/live-session-order", calls[0].path)
        assertEquals("""{"order":["session-fixture"]}""", calls[0].body)
        assertTrue(calls[1].body.contains("🐱"))
        assertTrue(calls[1].body.contains("\"color\":\"#5287be\""))
        assertTrue(calls.all { it.cookie == "pi_live_session=$cookie" })
        assertTrue(calls.none { it.path.endsWith("/claim") })
    }

    @Test fun malformedGroupPathsFailBeforeSendingCredentials() = runBlocking {
        cookies.save(backend, cookie)
        assertTrue(runCatching { client.moveGroup(process, "../../auth") }.isFailure)
        assertTrue(runCatching { client.moveGroup(process, "work", "../../auth") }.isFailure)
        assertTrue(calls.isEmpty())
    }

    @Test fun failedGroupCreationIsNeverRetried() = runBlocking {
        cookies.save(backend, cookie)
        handler = { reply(it, "{}", 503) }
        assertTrue(runCatching { client.createGroup("Work") }.isFailure)
        assertEquals(1, calls.size)
    }

    @Test fun liveStartAndOptionsNeverUseOrdinaryChatSlots() = runBlocking {
        cookies.save(backend, cookie)
        handler = { when (it.requestURI.path) {
            "/api/live-sessions/start-options" -> reply(it, """{"roots":["/allowed"]}""")
            "/api/live-sessions/start" -> reply(it, """{"ok":true,"result":{"processInstanceId":"process-fixture"}}""")
            else -> reply(it, "{}", 404)
        } }
        assertEquals(listOf("/allowed"), client.startOptions().roots)
        assertEquals(process, client.start("/allowed/project", "Title", "provider/model", "high"))
        assertTrue(calls.last().body.contains("\"cwd\":\"/allowed/project\""))
        assertTrue(calls.last().body.contains("\"thinkingLevel\":\"high\""))
        assertTrue(calls.none { it.path.contains("/chat/") })
    }

    @Test fun malformedTokenAndRelativePathFailBeforeNetwork() = runBlocking {
        // A 32-char pairing code is no longer a credential; the token is 64 hex chars.
        assertTrue(runCatching { client.authenticate("b".repeat(32)) }.isFailure)
        assertTrue(runCatching { client.authenticate("not-a-token") }.isFailure)
        assertTrue(runCatching { client.start("../outside", "", "", "") }.isFailure)
        assertTrue(calls.isEmpty())
    }

    @Test fun expiredLiveCookieIsClearedButEdgeFailureDoesNotEraseLiveIdentity() = runBlocking {
        cookies.save(backend, cookie)
        handler = { reply(it, """{"error":"edge_unauthorized"}""", 401) }
        assertTrue(runCatching { client.list() }.isFailure)
        assertTrue(client.authorized)
        handler = { reply(it, """{"error":"authentication_required"}""", 401) }
        assertTrue(runCatching { client.list() }.isFailure)
        assertFalse(client.authorized)
    }

    @Test fun redirectsNeverForwardAnyCredentialOrToken() = runBlocking {
        val destination = LoopbackHttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val destinationCalls = java.util.concurrent.atomic.AtomicInteger()
        destination.createContext("/") { destinationCalls.incrementAndGet(); reply(it, "{}") }
        destination.start()
        try {
            cookies.save(backend, cookie)
            handler = {
                it.responseHeaders.add("Location", "http://127.0.0.1:${destination.address.port}/stolen")
                reply(it, "{}", 307)
            }
            assertTrue(runCatching { client.authenticate(TOKEN) }.isFailure)
            assertEquals(0, destinationCalls.get())
            assertEquals(1, calls.size)
        } finally { destination.stop(0) }
    }

    @Test fun failedLogoutStillDeletesLocalCookie() = runBlocking {
        cookies.save(backend, cookie)
        handler = { reply(it, "{}", 500) }
        assertTrue(runCatching { client.signOut() }.isFailure)
        assertFalse(client.authorized)
        assertEquals("DELETE", calls.single().method)
    }

    @Test fun websocketUsesHeadersNotCredentialsInUrl() {
        cookies.save(backend, cookie)
        handler = { reply(it, "{}", 401) }
        val done = CountDownLatch(1)
        val socket = client.openSocket(object : WebSocketListener() {
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { done.countDown() }
        })
        try {
            assertTrue(done.await(10, TimeUnit.SECONDS))
            assertEquals("/api/live-sessions/ws", calls.single().path)
            assertEquals(backend.baseUrl, calls.single().origin)
            assertEquals("pi_live_session=$cookie", calls.single().cookie)
            assertEquals("Bearer edge-fixture", calls.single().authorization)
        } finally { socket.cancel() }
    }

    @Test fun reconnectUsesAppliedSequenceAndFallbackSnapshotCanResetIt() = runBlocking {
        val repo = repository()
        val key = SessionKey(backend.id, process)
        repo.focus(key)
        suspend fun receive(type: String, data: String) = repo.handleFrame(backend.id, buildJsonObject {
            put("type", type); put("data", pidashJson.parseToJsonElement(data).jsonObject)
        })
        fun query(): String? {
            val socket = client.openSocket(object : WebSocketListener() {}, compact = false, session = process, baseline = repo.details.value[key])
            return try { socket.request().url.query } finally { socket.cancel() }
        }
        assertEquals("session=$process", query())
        receive("live_session_snapshot", detail)
        receive("live_session_event", """{"type":"event","processInstanceId":"$process","sequence":1,"event":{"type":"turn_start"}}""")
        assertEquals("session=$process&since=1", query())
        receive("live_session_snapshot", detail.dropLast(1) + ""","replayEpoch":"new"}""")
        assertEquals("session=$process&since=0&epoch=new", query())
        assertTrue(repo.details.value[key]!!.entries.isEmpty())
    }

    @Test fun oversizedResponsesAreRejectedBeforeDecode() = runBlocking {
        handler = {
            it.sendResponseHeaders(200, 16L * 1024 * 1024 + 1)
            it.close()
        }
        val error = runCatching { client.list() }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("大小限制"))
    }

    @Test fun liveUrlsRequireHttpsAndNeverAcceptEmbeddedCredentials() {
        listOf("http://192.168.1.10:7777", "http://example.test", "https://user:pass@example.test", "https://example.test?token=x", "https://example.test/#secret").forEach {
            assertTrue(it, runCatching { validateLiveBaseUrl(it) }.isFailure)
        }
        assertEquals("example.test", validateLiveBaseUrl("https://example.test").host)
        assertTrue(runCatching { client.path("a/../../chat/slots") }.isFailure)
        assertTrue(runCatching { edgeAuthorization("x\r\nInjected: y") }.isFailure)
    }

    @Test fun cookieBindingIncludesBackendOriginAndCredentialButNotDisplayName() {
        assertEquals(liveCookieBinding(backend), liveCookieBinding(backend.copy(name = "renamed")))
        assertNotEquals(liveCookieBinding(backend), liveCookieBinding(backend.copy(baseUrl = "https://different.test")))
        assertNotEquals(liveCookieBinding(backend), liveCookieBinding(backend.copy(token = "different-fixture")))
        assertFalse(liveCookieBinding(backend).contains(backend.token))
    }

    private suspend fun repository(cache: LiveDetailCache = NoLiveDetailCache): LivePiRepository {
        cookies.save(backend, cookie)
        handler = { when (it.requestURI.path) {
            "/api/live-sessions/repo-candidates" -> reply(it, """{"repos":[]}""")
            "/api/live-sessions/$process" -> reply(it, detail)
            "/api/live-session-meta" -> reply(it, """{"meta":{}}""")
            else -> reply(it, "{}", 404)
        } }
        val repo = LivePiRepository(MutableStateFlow(listOf(backend)), scope, cookies, cache).also { repositories.add(it) }
        withTimeout(5000) { while (repo.candidates(backend.id).isFailure) delay(20) }
        calls.clear()
        return repo
    }

    @Test fun modelChoicesAreReusedBrieflyButForceRefreshAndAuthChangesBypassCache() = runBlocking {
        val repo = repository()
        val key = SessionKey(backend.id, process)
        handler = { reply(it, """{"result":{"models":[{"provider":"fixture","id":"model"}]}}""") }
        calls.clear()
        assertEquals("model", repo.models(key).getOrThrow().single().id)
        assertEquals("model", repo.models(key).getOrThrow().single().id)
        assertEquals(1, calls.size)
        assertTrue(repo.models(key, force = true).isSuccess)
        assertEquals(2, calls.size)
        cookies.save(backend, null)
        // Even if a server fixture accepts the request, an old authenticated cache is not reused.
        repo.models(key)
        assertEquals(3, calls.size)
    }

    @Test fun machineOrganizationFailureDoesNotTurnConnectedLiveRowsIntoAnEmptyList() = runBlocking {
        val repo = repository()
        handler = { when (it.requestURI.path) {
            "/api/live-sessions" -> reply(it, """{"sessions":[{"processInstanceId":"$process","sessionId":"session-fixture","cwd":"/allowed"}]}""")
            "/api/live-session-meta" -> reply(it, """{"meta":{}}""")
            "/api/live-session-groups" -> reply(it, "{}", 500)
            else -> reply(it, "{}", 404)
        } }
        assertTrue(repo.refreshMachine(backend.id).isSuccess)
        withTimeout(5000) { while (repo.sessions.value.isEmpty()) delay(20) }
        assertTrue(repo.backendStates.value[backend.id]!!.connected)
        assertNotNull(repo.organization.value[backend.id]!!.error)
        assertFalse(repo.organization.value[backend.id]!!.loaded)
        assertEquals(process, repo.sessions.value.single().key.slotKey)
        assertTrue(calls.all { it.method == "GET" })
        val groupReads = calls.count { it.path == "/api/live-session-groups" }
        repo.refreshAll()
        assertEquals(groupReads, calls.count { it.path == "/api/live-session-groups" })
    }

    @Test fun malformedGroupWriteAcknowledgementIsUnconfirmedAndNeverRetried() = runBlocking {
        val repo = repository()
        handler = { reply(it, "{}") }
        val result = repo.createGroup(backend.id, "Work")
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("未确认"))
        assertEquals(1, calls.size)
    }

    @Test fun startWithAGroupSendsTheMembershipCallAfterTheStartAndLeavesDefaultStartAlone() = runBlocking {
        val repo = repository()
        handler = { when {
            it.requestURI.path == "/api/live-sessions/start" -> reply(it, """{"ok":true,"result":{"processInstanceId":"$process"}}""")
            it.requestURI.path == "/api/live-sessions" -> reply(it, """{"sessions":[{"processInstanceId":"$process","sessionId":"session-fixture","cwd":"/allowed"}]}""")
            it.requestURI.path == "/api/live-session-meta" -> reply(it, """{"meta":{}}""")
            it.requestURI.path == "/api/live-session-order" -> reply(it, """{"order":[],"sectionOrder":[]}""")
            else -> reply(it, """{"groups":[{"id":"work","name":"Work","sessionIds":["session-fixture"]}]}""")
        } }
        assertEquals(SessionKey(backend.id, process), repo.start(backend.id, "/allowed/project", groupId = "work").getOrThrow())
        val membership = calls.single { it.path == "/api/live-session-groups/work/members" }
        assertEquals("POST", membership.method)
        assertTrue(membership.body.contains("\"processInstanceId\":\"$process\""))
        assertTrue(calls.none { it.path.endsWith("/claim") || it.path.contains("/commands") })
        assertEquals(listOf("work"), repo.organization.value[backend.id]!!.groups.map { it.id })
        calls.clear()
        // No group selected: exactly the previous single start call, no membership write.
        assertEquals(SessionKey(backend.id, process), repo.start(backend.id, "/allowed/project").getOrThrow())
        assertEquals(1, calls.count { it.path == "/api/live-sessions/start" })
        assertTrue(calls.none { it.path.contains("/members") })
    }

    @Test fun groupFailureAfterStartIsReportedWithoutRepeatingTheStart() = runBlocking {
        val repo = repository()
        handler = { when {
            it.requestURI.path == "/api/live-sessions/start" -> reply(it, """{"ok":true,"result":{"processInstanceId":"$process"}}""")
            it.requestURI.path == "/api/live-sessions" -> reply(it, """{"sessions":[{"processInstanceId":"$process","sessionId":"session-fixture","cwd":"/allowed"}]}""")
            it.requestURI.path == "/api/live-session-meta" -> reply(it, """{"meta":{}}""")
            it.requestURI.path == "/api/live-session-order" -> reply(it, """{"order":[],"sectionOrder":[]}""")
            it.requestURI.path.contains("/members") -> reply(it, """{"error":"group_not_found"}""", 404)
            else -> reply(it, """{"groups":[]}""")
        } }
        val result = repo.start(backend.id, "/allowed/project", groupId = "work")
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("加入分组失败"))
        assertEquals(1, calls.count { it.path == "/api/live-sessions/start" })
    }

    @Test fun groupMovesAreScopedToTheMachineAndExpiredAuthPurgesOrganization() = runBlocking {
        val repo = repository()
        handler = { when (it.requestURI.path) {
            "/api/live-sessions" -> reply(it, """{"sessions":[{"processInstanceId":"$process","sessionId":"session-fixture","cwd":"/allowed"}]}""")
            "/api/live-session-meta" -> reply(it, """{"meta":{}}""")
            "/api/live-session-order" -> reply(it, """{"order":[],"sectionOrder":[]}""")
            else -> reply(it, """{"groups":[{"id":"work","name":"Work","sessionIds":["session-fixture"]}]}""")
        } }
        assertTrue(repo.refreshMachine(backend.id).isSuccess)
        val key = SessionKey(backend.id, process)
        val before = calls.size
        assertTrue(repo.moveGroup(key, "group-from-another-machine").isFailure)
        assertEquals(before, calls.size)
        assertTrue(repo.moveGroup(key, "work").isSuccess)
        assertTrue(calls.none { it.path.endsWith("/claim") || it.path.endsWith("/commands") })
        handler = { reply(it, """{"error":"authentication_required"}""", 401) }
        assertTrue(repo.refreshMachine(backend.id).isFailure)
        assertTrue(repo.organization.value.isEmpty())
        assertTrue(repo.backendStates.value[backend.id]!!.needsToken)
    }

    @Test fun plainInputSucceedsWithoutTakingControlEvenWhenAnotherClientHoldsIt() = runBlocking {
        val repo = repository()
        val key = SessionKey(backend.id, process)
        repo.focus(key)
        assertTrue(repo.refresh(key).isSuccess)
        // The fixture session is already claimed by another client.
        assertEquals("other-client-lease", repo.details.value[key]?.summary?.claim?.leaseId)
        handler = {
            if (it.requestURI.path.endsWith("/commands")) reply(it, """{"ok":true,"result":{}}""")
            else reply(it, detail)
        }
        calls.clear()
        // Same rule as the WebUI: typing, renaming and switching model are shared;
        // they neither need nor take exclusive control.
        assertTrue(repo.send(key, "hello from the phone").isSuccess)
        assertTrue(repo.rename(key, "Title").isSuccess)
        val bodies = calls.filter { it.path.endsWith("/commands") }.map { it.body }
        assertEquals(2, bodies.size)
        assertTrue(bodies.first().contains("\"type\":\"input\""))
        assertTrue(bodies.none { it.contains("leaseId") })
        assertTrue(calls.none { it.path.endsWith("/claim") || it.path.endsWith("/renew") })
        assertTrue(repo.leases.value.isEmpty())
    }

    @Test fun asrConfigReadsAvailabilityAndModelWithoutClaiming() = runBlocking {
        cookies.save(backend, cookie)
        handler = {
            reply(it, """{"available":true,"defaultModel":"qwen3-asr-flash-realtime","maxAudioBytes":10485760,"languages":[]}""")
        }
        val config = client.asrConfig()
        assertTrue(config.available)
        assertEquals("qwen3-asr-flash-realtime", config.defaultModel)
        assertEquals(10_485_760L, config.maxAudioBytes)
        assertEquals("GET", calls.single().method)
        assertEquals("/api/asr/config", calls.single().path)
        assertEquals(backend.baseUrl, calls.single().origin)
        assertTrue(calls.none { it.path.contains("/claim") })
    }

    @Test fun machineLoadIsReadOnlyAndKeepsTheLastReadingOnFailure() = runBlocking {
        val repo = repository()
        handler = { reply(it, """{"cpuCount":8,"cpuPercent":23.4,"load1":1.2,"load5":1.0,"load15":0.8,"memoryTotalBytes":34359738368,"memoryUsedBytes":17179869184,"memoryAvailableBytes":17179869184,"memoryUsedPercent":50.0,"gpu":{"count":1,"name":"AMD GPU","utilizationPercent":37.5,"memoryUsedBytes":2147483648,"memoryTotalBytes":8589934592,"memoryUsedPercent":25.0},"disk":{"totalBytes":536870912000,"usedBytes":268435456000,"availableBytes":268435456000,"usedPercent":50.0},"sampledAt":123}""") }
        calls.clear()
        repo.refreshMachineLoads()
        val loaded = repo.machineLoads.value[backend.id]
        assertNotNull(loaded)
        assertEquals(8, loaded?.load?.cpuCount)
        assertEquals(23.4, loaded?.load?.cpuPercent ?: -1.0, 0.0)
        assertEquals(50.0, loaded?.load?.memoryUsedPercent ?: -1.0, 0.0)
        assertEquals(37.5, loaded?.load?.gpu?.utilizationPercent ?: -1.0, 0.0)
        assertEquals(25.0, loaded?.load?.gpu?.memoryUsedPercent ?: -1.0, 0.0)
        assertEquals(50.0, loaded?.load?.disk?.usedPercent ?: -1.0, 0.0)
        assertNull(loaded?.error)
        assertEquals(listOf("/api/system/load"), calls.map { it.path })
        assertEquals(listOf("GET"), calls.map { it.method })
        assertTrue(repo.leases.value.isEmpty())

        handler = { reply(it, """{"error":"unavailable"}""", 500) }
        repo.refreshMachineLoads()
        val failed = repo.machineLoads.value[backend.id]
        assertNotNull(failed?.load)
        assertNotNull(failed?.error)
        assertEquals(8, failed?.load?.cpuCount)
    }

    @Test fun machineNetParsesTheContractAndKeepsTheLastReadingOnFailure() = runBlocking {
        val repo = repository()
        handler = { reply(it, """{"rxBytesPerSec":null,"txBytesPerSec":null}""") }
        val partial = client.machineNet()
        assertEquals(0L, partial.sampledAt)
        assertEquals(0, partial.sampleMs)
        assertNull(partial.rxBytesPerSec)
        assertNull(partial.txBytesPerSec)
        assertNull(partial.rxTotalBytes)
        assertNull(partial.txTotalBytes)

        handler = { reply(it, """{"sampledAt":1730000000000,"sampleMs":500,"rxBytesPerSec":12345.6,"txBytesPerSec":6789.0,"rxTotalBytes":123456789,"txTotalBytes":9876543}""") }
        calls.clear()
        repo.refreshMachineNets()
        val loaded = repo.machineNets.value[backend.id]
        assertNotNull(loaded)
        assertEquals(1730000000000L, loaded?.net?.sampledAt)
        assertEquals(500, loaded?.net?.sampleMs)
        assertEquals(12345.6, loaded?.net?.rxBytesPerSec ?: -1.0, 0.0)
        assertEquals(6789.0, loaded?.net?.txBytesPerSec ?: -1.0, 0.0)
        assertEquals(123456789L, loaded?.net?.rxTotalBytes)
        assertEquals(9876543L, loaded?.net?.txTotalBytes)
        assertNull(loaded?.error)
        assertEquals(listOf("/api/system/net"), calls.map { it.path })
        assertEquals(listOf("GET"), calls.map { it.method })
        assertTrue(repo.leases.value.isEmpty())

        handler = { reply(it, """{"error":"net_load_unavailable","message":"无法读取网卡流量"}""", 500) }
        repo.refreshMachineNets()
        val failed = repo.machineNets.value[backend.id]
        assertNotNull(failed?.net)
        assertNotNull(failed?.error)
        assertEquals(123456789L, failed?.net?.rxTotalBytes)
    }

    @Test fun machineNetDecodesExplicitlyNullTotals() = runBlocking {
        handler = { reply(it, """{"sampledAt":1730000000000,"sampleMs":500,"rxBytesPerSec":null,"txBytesPerSec":null,"rxTotalBytes":null,"txTotalBytes":null}""") }
        val unsupported = client.machineNet()
        assertEquals(1730000000000L, unsupported.sampledAt)
        assertEquals(500, unsupported.sampleMs)
        assertNull(unsupported.rxBytesPerSec)
        assertNull(unsupported.txBytesPerSec)
        assertNull(unsupported.rxTotalBytes)
        assertNull(unsupported.txTotalBytes)
    }

    @Test fun modelAndThinkingSwitchesAreSharedEvenWhenAnotherClientHoldsControl() = runBlocking {
        val repo = repository()
        val key = SessionKey(backend.id, process)
        repo.focus(key)
        assertTrue(repo.refresh(key).isSuccess)
        assertEquals("other-client-lease", repo.details.value[key]?.summary?.claim?.leaseId)
        handler = {
            if (it.requestURI.path.endsWith("/commands")) reply(it, """{"ok":true,"result":{}}""")
            else reply(it, detail)
        }
        calls.clear()
        // The WebUI sends both through its shared command path; the phone must match.
        assertTrue(repo.setModel(key, "anthropic", "claude-sonnet").isSuccess)
        assertTrue(repo.setThinking(key, "high").isSuccess)
        val bodies = calls.filter { it.path.endsWith("/commands") }.map { it.body }
        assertEquals(2, bodies.size)
        assertTrue(bodies[0].contains("\"type\":\"set_model\""))
        assertTrue(bodies[1].contains("\"type\":\"input\"") && bodies[1].contains("/effort high"))
        assertTrue(bodies.none { it.contains("leaseId") })
        assertTrue(calls.none { it.path.endsWith("/claim") || it.path.endsWith("/renew") })
        assertTrue(repo.leases.value.isEmpty())
    }

    @Test fun abortStillRequiresAnExplicitLease() = runBlocking {
        val repo = repository()
        val key = SessionKey(backend.id, process)
        handler = {
            if (it.requestURI.path.endsWith("/commands")) reply(it, """{"ok":true,"result":{}}""")
            else reply(it, detail)
        }
        calls.clear()
        // The fixture never returns a lease for /claim, so an interrupt cannot proceed.
        assertTrue(repo.abort(key).isFailure)
        assertTrue(calls.any { it.path.endsWith("/claim") })
        assertTrue(calls.none { it.path.endsWith("/commands") })
    }

    @Test fun sameSessionRefocusKeepsDetailWhenBackgroundListIsTransientlyEmpty() = runBlocking {
        val repo = repository()
        val key = SessionKey(backend.id, process)
        fun lists(sessions: String) {
            handler = { when (it.requestURI.path) {
                "/api/live-sessions" -> reply(it, """{"sessions":$sessions}""")
                "/api/live-session-meta" -> reply(it, """{"meta":{}}""")
                "/api/live-session-groups" -> reply(it, """{"groups":[]}""")
                "/api/live-session-order" -> reply(it, """{"order":[],"sectionOrder":[]}""")
                else -> reply(it, detail)
            } }
        }
        val listed = """[{"processInstanceId":"$process","sessionId":"session-fixture","cwd":"/allowed"}]"""
        lists(listed)
        repo.refreshMachine(backend.id).getOrThrow()
        repo.focus(key)
        repo.refresh(key).getOrThrow()
        val original = repo.details.value.getValue(key)

        // Compose may dispose the old entry before or after focusing the new entry.
        repo.unfocus(key)
        repo.focus(key)
        assertEquals(original, repo.details.value[key])
        lists("[]")
        repo.refreshMachine(backend.id).getOrThrow()
        assertTrue(repo.backendStates.value.getValue(backend.id).connected)
        assertEquals(original, repo.details.value[key])
        assertFalse(repo.cachedSnapshots.value.containsKey(key))
        repo.unfocus(key)
        repo.focus(key)
        assertEquals(original, repo.details.value[key])

        lists(listed)
        handler = { if (it.requestURI.path == "/api/live-sessions/$process") {
            reply(it, serverDetail(revision = 2, entry = "background-update"))
        } else reply(it, "{}", 404) }
        repo.refresh(key).getOrThrow()
        assertEquals("background-update", repo.details.value.getValue(key).entries.single().text())
        assertFalse(repo.cachedSnapshots.value.containsKey(key))

        val replacement = detail.replace("session-fixture", "session-replacement")
        handler = { reply(it, replacement) }
        repo.refresh(key).getOrThrow()
        assertEquals("session-replacement", repo.details.value.getValue(key).summary.sessionId)
        lists("""[{"processInstanceId":"$process","sessionId":"session-next","cwd":"/allowed"}]""")
        repo.refreshMachine(backend.id).getOrThrow()
        assertNull(repo.details.value[key])
    }

    @Test fun oldSameKeyScreenCannotUnfocusItsReplacement() = runBlocking {
        val repo = repository()
        val key = SessionKey(backend.id, process)
        repo.focus(key)
        repo.refresh(key).getOrThrow()

        repo.focus(key) // The replacement screen is composed first.
        repo.unfocus(key) // Then the old entry is disposed.
        handler = { reply(it, serverDetail(revision = 2, entry = "new-screen")) }
        repo.refresh(key).getOrThrow()
        assertEquals("new-screen", repo.details.value.getValue(key).entries.single().text())
        assertEquals(setOf(key), repo.details.value.keys)

        repo.unfocus(key)
        repo.focus(key)
        assertEquals("new-screen", repo.details.value.getValue(key).entries.single().text())
    }

    @Test fun switchingScreensDropsOnlyThePreviousSessionsDetail() = runBlocking {
        val repo = repository()
        val first = SessionKey(backend.id, process)
        val second = SessionKey(backend.id, "process-second")
        val secondDetail = detail.replace(process, second.slotKey).replace("session-fixture", "session-second")
        repo.focus(first)
        repo.refresh(first).getOrThrow()

        repo.focus(second)
        repo.unfocus(first)
        assertNull(repo.details.value[first])
        handler = { reply(it, secondDetail) }
        repo.refresh(second).getOrThrow()
        assertEquals(second.slotKey, repo.details.value.getValue(second).summary.processInstanceId)
        assertEquals(setOf(second), repo.details.value.keys)

        repo.focus(first)
        repo.unfocus(second)
        assertNull(repo.details.value[second])
        handler = { reply(it, serverDetail(revision = 3, entry = "first-again")) }
        repo.refresh(first).getOrThrow()
        assertEquals(setOf(first), repo.details.value.keys)
        assertEquals("first-again", repo.details.value.getValue(first).entries.single().text())
    }

    @Test fun openingIsReadOnlyAndPublicLeaseIdDoesNotEstablishOwnership() = runBlocking {
        val repo = repository()
        val key = SessionKey(backend.id, process)
        repo.focus(key)
        assertTrue(repo.refresh(key).isSuccess)
        assertEquals("other-client-lease", repo.details.value[key]?.summary?.claim?.leaseId)
        assertTrue(repo.leases.value.isEmpty())
        assertTrue(calls.all { it.method == "GET" })
        assertTrue(calls.none { it.path.endsWith("/claim") || it.path.endsWith("/commands") })
    }

    @Test fun anotherClientsLeaseBlocksInterruptButNeverBlocksPlainInput() = runBlocking {
        val repo = repository()
        val key = SessionKey(backend.id, process)
        // Interrupting running work still needs exclusive control and must never steal it.
        handler = { reply(it, """{"error":"lease_held","message":"owned elsewhere"}""", 423) }
        assertTrue(repo.abort(key).isFailure)
        assertTrue(calls.isNotEmpty() && calls.all { it.path.endsWith("/claim") })
        assertTrue(repo.leases.value.isEmpty())
        // Typing is shared, exactly like the WebUI: no claim, no retry, no lease.
        handler = { reply(it, """{"ok":true,"result":{}}""") }
        calls.clear()
        assertTrue(repo.send(key, "synthetic input").isSuccess)
        assertTrue(calls.none { it.path.endsWith("/claim") || it.path.endsWith("/renew") })
    }

    @Test fun staleLeaseIsRevalidatedBeforeAnInterruptAndNothingIsDispatchedOnFailure() = runBlocking {
        val repo = repository()
        val key = SessionKey(backend.id, process)
        handler = { if (it.requestURI.path.endsWith("/claim")) reply(it, """{"ok":true,"result":{"leaseId":"lease-fixture","expiresAt":999999}}""")
            else reply(it, """{"error":"invalid_lease"}""", 423) }
        assertTrue(repo.claim(key).isSuccess)
        assertTrue(repo.abort(key).isFailure)
        assertEquals(listOf("/api/live-sessions/$process/claim", "/api/live-sessions/$process/renew"), calls.map { it.path })
        assertTrue(calls.none { it.path.endsWith("/commands") })
        assertTrue(repo.leases.value.isEmpty())
    }

    @Test fun blankInputDoesNotEvenClaim() = runBlocking {
        val repo = repository()
        assertTrue(repo.send(SessionKey(backend.id, process), "  ").isFailure)
        assertTrue(calls.isEmpty())
    }

    @Test fun backgroundReleasesOnlyLocallyOwnedLease() = runBlocking {
        val repo = repository()
        val key = SessionKey(backend.id, process)
        handler = { if (it.requestURI.path.endsWith("/claim")) reply(it, """{"ok":true,"result":{"leaseId":"lease-fixture"}}""") else reply(it, """{"ok":true}""") }
        assertTrue(repo.claim(key).isSuccess)
        repo.setForeground(false)
        withTimeout(5000) { while (calls.none { it.path.endsWith("/release") }) delay(20) }
        assertTrue(repo.leases.value.isEmpty())
        assertEquals(1, calls.count { it.path.endsWith("/release") })
    }

    @Test fun extensionAnswersAreExplicitWithoutImplicitClaim() = runBlocking {
        val repo = repository()
        handler = { reply(it, """{"ok":true,"result":{}}""") }
        val request = com.sam.pidash.domain.model.LiveUiRequest("request-fixture", "confirm", "Approve?")
        assertTrue(repo.answer(SessionKey(backend.id, process), request, "true").isSuccess)
        assertEquals(1, calls.size)
        assertTrue(calls.single().path.endsWith("/commands"))
        assertTrue(calls.single().body.contains("\"type\":\"answer_ui\""))
        assertTrue(repo.leases.value.isEmpty())
    }

    @Test fun invalidExtensionSelectionDoesNotSendOrClaim() = runBlocking {
        val repo = repository()
        val request = com.sam.pidash.domain.model.LiveUiRequest("request-fixture", "select", options = listOf("safe"))
        assertTrue(repo.answer(SessionKey(backend.id, process), request, "invented-option").isFailure)
        assertTrue(calls.isEmpty())
    }

    @Test fun cacheLoadMarksProvenanceAndServerSnapshotAlwaysWins() = runBlocking {
        val cache = MemoryDetailCache().apply {
            cached = LiveCachedDetail(cachedDetail(revision = 1, entry = "disk-old"), truncated = true)
        }
        val repo = repository(cache)
        val key = SessionKey(backend.id, process)

        repo.focus(key)
        withTimeout(5000) { while (!repo.cachedSnapshots.value.containsKey(key) || repo.details.value[key] == null) delay(10) }
        assertEquals("disk-old", repo.details.value[key]!!.entries.single().text())
        assertTrue(repo.cachedSnapshots.value.getValue(key).truncated)

        handler = { if (it.requestURI.path == "/api/live-sessions/$process") reply(it, serverDetail(revision = 2, entry = "server-new"))
            else reply(it, "{}", 404) }
        assertTrue(repo.refresh(key).isSuccess)
        assertEquals("server-new", repo.details.value[key]!!.entries.single().text())
        assertFalse(repo.cachedSnapshots.value.containsKey(key))
    }

    @Test fun aLateDiskLoadNeverOverwritesAServerSnapshot() = runBlocking {
        val gate = CountDownLatch(1)
        val cache = MemoryDetailCache().apply {
            loadGate = gate
            cached = LiveCachedDetail(cachedDetail(revision = 1, entry = "disk-old"), truncated = false)
        }
        val repo = repository(cache)
        val key = SessionKey(backend.id, process)

        repo.focus(key)
        assertTrue(cache.loadStarted.await(5, TimeUnit.SECONDS))
        handler = { if (it.requestURI.path == "/api/live-sessions/$process") reply(it, serverDetail(revision = 3, entry = "server-new"))
            else reply(it, "{}", 404) }
        assertTrue(repo.refresh(key).isSuccess)
        assertEquals("server-new", repo.details.value[key]!!.entries.single().text())

        gate.countDown()
        withTimeout(5000) { while (!cache.loadFinished) delay(10) }
        delay(100)
        assertEquals("server-new", repo.details.value[key]!!.entries.single().text())
        assertFalse(repo.cachedSnapshots.value.containsKey(key))
    }

    @Test fun changedCookieWhileCacheLoadsNeverDisplaysOldContent() = runBlocking {
        val gate = CountDownLatch(1)
        val cache = MemoryDetailCache().apply {
            loadGate = gate
            cached = LiveCachedDetail(cachedDetail(revision = 1, entry = "old-account"), truncated = false)
        }
        val repo = repository(cache)
        val key = SessionKey(backend.id, process)
        repo.focus(key)
        assertTrue(cache.loadStarted.await(5, TimeUnit.SECONDS))
        cookies.save(backend, null)
        gate.countDown()
        withTimeout(5000) { while (!cache.loadFinished) delay(10) }
        delay(100)
        assertNull(repo.details.value[key])
        assertFalse(repo.cachedSnapshots.value.containsKey(key))
    }

    @Test fun aWriteRacingLogoutIsRemovedAfterItFinishes() = runBlocking {
        val gate = CountDownLatch(1)
        val cache = MemoryDetailCache().apply { saveGate = gate }
        val repo = repository(cache)
        val key = SessionKey(backend.id, process)
        repo.focus(key)
        assertTrue(repo.refresh(key).isSuccess)
        repo.unfocus(key)
        assertTrue(cache.saveStarted.await(5, TimeUnit.SECONDS))
        cookies.save(backend, null)
        gate.countDown()
        withTimeout(5000) { while (cache.removed.none { it.processInstanceId == process }) delay(10) }
        assertTrue(cache.removed.any { it.processInstanceId == process })
    }

    @Test fun anAuthoritativeSnapshotCanReplaceACacheWithHigherOldSequence() = runBlocking {
        val old = cachedDetail(revision = 30, entry = "old-cache")
        val cache = MemoryDetailCache().apply {
            cached = LiveCachedDetail(old.copy(summary = old.summary.copy(eventSequence = 100)), truncated = false)
        }
        val repo = repository(cache)
        val key = SessionKey(backend.id, process)
        repo.focus(key)
        withTimeout(5000) { while (repo.details.value[key] == null) delay(10) }
        handler = { if (it.requestURI.path == "/api/live-sessions/$process") reply(it, serverDetail(revision = 1, entry = "authoritative")) else reply(it, "{}", 404) }
        assertTrue(repo.refresh(key).isSuccess)
        assertEquals("authoritative", repo.details.value[key]!!.entries.single().text())
        assertFalse(repo.cachedSnapshots.value.containsKey(key))
    }

    @Test fun shutdownRemovesTheSnapshotOnlyAfterAcknowledgement() = runBlocking {
        val cache = MemoryDetailCache()
        val repo = repository(cache)
        val key = SessionKey(backend.id, process)
        repo.focus(key)
        handler = { reply(it, detail.replace("\"status\":", "\"capabilities\":[\"session_shutdown\"],\"status\":")) }
        repo.refresh(key).getOrThrow()
        handler = { reply(it, "{}", 500) }
        assertTrue(repo.shutdown(key).isFailure)
        assertTrue(cache.removed.isEmpty())
        handler = { reply(it, "{}") }
        repo.shutdown(key).getOrThrow()
        assertEquals(process, cache.removed.single().processInstanceId)
        assertNull(repo.details.value[key])
    }

    @Test fun firstCompleteListPrunesUnfocusedDiskFilesButFailedListDoesNot() = runBlocking {
        val root = java.nio.file.Files.createTempDirectory("pidash-disk-list").toFile()
        try {
            val aes = javax.crypto.KeyGenerator.getInstance("AES").apply { init(128) }.generateKey()
            val cache = EncryptedLiveDetailCache(root, AesGcmLiveDetailCipher { aes })
            val key = liveDetailCacheKey(backend, cookie, process)!!
            val other = key.copy(processInstanceId = "closed")
            val body = cachedDetail(1, "disk")
            assertTrue(cache.save(key, body))
            assertTrue(cache.save(other, body.copy(summary = body.summary.copy(processInstanceId = "closed"))))
            val repo = repository(cache)
            assertTrue(repo.refreshMachine(backend.id).isFailure)
            assertEquals(2, cache.stats().entries)
            handler = { when (it.requestURI.path) {
                "/api/live-sessions" -> reply(it, """{"sessions":[{"processInstanceId":"$process","sessionId":"session-fixture","cwd":"/allowed"}]}""")
                "/api/live-session-meta" -> reply(it, """{"meta":{}}""")
                else -> reply(it, "{}", 404)
            } }
            repo.refreshMachine(backend.id).getOrThrow()
            assertNull(cache.load(other))
            assertNotNull(cache.load(key))
        } finally { root.deleteRecursively() }
    }

    @Test fun unauthorizedAndRemovedSessionsClearTheirCachedBodies() = runBlocking {
        val cache = MemoryDetailCache()
        val repo = repository(cache)
        val key = SessionKey(backend.id, process)

        handler = { when (it.requestURI.path) {
            "/api/live-sessions" -> reply(it, """{"sessions":[{"processInstanceId":"$process","sessionId":"session-fixture","cwd":"/allowed"}]}""")
            "/api/live-session-meta" -> reply(it, """{"meta":{}}""")
            else -> reply(it, "{}", 404)
        } }
        assertTrue(repo.refreshMachine(backend.id).isSuccess)
        withTimeout(5000) { while (repo.sessions.value.isEmpty()) delay(10) }

        handler = { when (it.requestURI.path) {
            "/api/live-sessions" -> reply(it, """{"sessions":[]}""")
            "/api/live-session-meta" -> reply(it, """{"meta":{}}""")
            else -> reply(it, "{}", 404)
        } }
        assertTrue(repo.refreshMachine(backend.id).isSuccess)
        withTimeout(5000) { while (cache.removed.none { it.processInstanceId == process }) delay(10) }

        handler = { reply(it, """{"error":"authentication_required"}""", 401) }
        assertTrue(repo.refreshMachine(backend.id).isFailure)
        withTimeout(5000) { while (backend.id !in cache.clearedBackends) delay(10) }
        assertTrue(cache.removed.any { it.processInstanceId == process })
    }

    private data class Call(val method: String, val path: String, val origin: String?, val authorization: String?, val cookie: String?, val body: String)
    private class MemoryCookies : LiveCookieStore {
        private val values = ConcurrentHashMap<String, String>()
        override fun load(backend: Backend): String? = values[liveCookieBinding(backend)]
        override fun save(backend: Backend, cookie: String?) {
            if (cookie == null) values.remove(liveCookieBinding(backend)) else values[liveCookieBinding(backend)] = cookie
        }
    }
    private fun kotlinx.serialization.json.JsonElement.text(): String =
        (this as kotlinx.serialization.json.JsonObject)["text"]!!.toString().trim('"')

    private fun cachedDetail(revision: Long, entry: String): LiveDetail =
        pidashJson.decodeFromJsonElement(LiveDetail.serializer(), pidashJson.parseToJsonElement(serverDetail(revision, entry)))

    private fun serverDetail(revision: Long, entry: String): String =
        """{"summary":{"processInstanceId":"$process","sessionId":"session-fixture","cwd":"/allowed/project","revision":$revision},"entries":[{"text":"$entry"}]}"""

    private class MemoryDetailCache : LiveDetailCache {
        @Volatile var cached: LiveCachedDetail? = null
        @Volatile var loadGate: CountDownLatch? = null
        @Volatile var saveGate: CountDownLatch? = null
        @Volatile var loadFinished = false
        val loadStarted = CountDownLatch(1)
        val saveStarted = CountDownLatch(1)
        val removed = CopyOnWriteArrayList<LiveDetailCacheKey>()
        val clearedBackends = CopyOnWriteArrayList<String>()

        override suspend fun load(key: LiveDetailCacheKey, now: Long): LiveCachedDetail? {
            loadStarted.countDown()
            return try {
                loadGate?.await(5, TimeUnit.SECONDS)
                cached
            } finally {
                loadFinished = true
            }
        }

        override suspend fun save(key: LiveDetailCacheKey, detail: LiveDetail, now: Long): Boolean {
            saveStarted.countDown()
            saveGate?.await(5, TimeUnit.SECONDS)
            return true
        }
        override suspend fun retainListed(backendId: String, listed: Set<LiveDetailCacheKey>) = Unit
        override suspend fun remove(key: LiveDetailCacheKey) { removed += key }
        override suspend fun stats(): com.sam.pidash.data.local.LiveDetailCacheStats =
            com.sam.pidash.data.local.LiveDetailCacheStats()

        override suspend fun clearAll() {
            cached = null
        }

        override suspend fun clearBackend(backendId: String) { clearedBackends += backendId }
    }

    private fun reply(exchange: FixtureExchange, body: String, status: Int = 200) {
        replyBytes(exchange, body.toByteArray(), "application/json", status)
    }

    private fun replyBytes(exchange: FixtureExchange, bytes: ByteArray, contentType: String, status: Int = 200) {
        exchange.responseHeaders.set("Content-Type", contentType)
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }
}
