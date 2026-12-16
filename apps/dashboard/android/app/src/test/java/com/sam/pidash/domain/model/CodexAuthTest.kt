package com.sam.pidash.domain.model

import com.sam.pidash.data.remote.pidashJson
import com.sam.pidash.ui.backends.pollCodexAuthAttempt
import kotlinx.coroutines.runBlocking
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodexAuthTest {
    @Test fun attemptParsesPublicEventsAndTerminalStatesWithoutCredentials() {
        val attempt = pidashJson.decodeFromString(CodexAuthAttempt.serializer(), """
            {"status":"needs_code","events":[
              {"type":"progress","message":"Waiting for browser"},
              {"type":"auth_url","url":"https://auth.openai.com/authorize","instructions":"Open this URL"},
              {"type":"device_code","userCode":"ABCD-1234","verificationUri":"https://auth.openai.com/codex/device","intervalSeconds":5,"expiresInSeconds":900}
            ],"prompt":{"id":"manual","message":"Paste redirect","placeholder":"https://localhost:1455/..."},"error":null}
        """)
        assertTrue(attempt.status == "needs_code" && !attempt.terminal)
        assertEquals("Waiting for browser", attempt.events.first().message)
        assertEquals("https://auth.openai.com/authorize", attempt.authUrl?.url)
        assertEquals("ABCD-1234", attempt.deviceCode?.userCode)
        assertEquals("manual", attempt.prompt?.id)
        assertNull(attempt.error)
        assertFalse(pidashJson.decodeFromString(CodexAuthAttempt.serializer(), """{"status":"working"}""").terminal)
        assertTrue(pidashJson.decodeFromString(CodexAuthAttempt.serializer(), """{"status":"done"}""").terminal)
        assertTrue(pidashJson.decodeFromString(CodexAuthAttempt.serializer(), """{"status":"failed","error":"denied"}""").terminal)
        assertTrue(pidashJson.decodeFromString(CodexAuthAttempt.serializer(), """{"status":"cancelled"}""").terminal)
    }

    @Test fun devicePollingHonorsIntervalButNeverGoesBelowTwoSeconds() {
        fun attempt(interval: Int?) = CodexAuthAttempt(status = "working", events = listOf(
            CodexAuthEvent(type = "device_code", userCode = "code", verificationUri = "https://example.test", intervalSeconds = interval),
        ))
        assertEquals(2_000L, attempt(null).pollIntervalMillis())
        assertEquals(2_000L, attempt(0).pollIntervalMillis())
        assertEquals(2_000L, attempt(1).pollIntervalMillis())
        assertEquals(5_000L, attempt(5).pollIntervalMillis())
        assertEquals(2_000L, CodexAuthAttempt(status = "working").pollIntervalMillis())
    }

    @Test fun completedPollingRefreshesAccountBeforeReturning() = runBlocking {
        var statusReads = 0
        val result = pollCodexAuthAttempt(
            readAttempt = { Result.success(CodexAuthAttempt(status = "done")) },
            readStatus = {
                statusReads++
                Result.success(CodexAuthStatus(signedIn = true, accountId = "account-fixture"))
            },
        ).getOrThrow()
        assertEquals("done", result.attempt.status)
        assertEquals("account-fixture", result.refreshedStatus?.accountId)
        assertEquals(1, statusReads)
    }

    @Test fun failedPollCanBeRetriedWithoutChangingTheAttempt() = runBlocking {
        var reads = 0
        suspend fun read(): Result<CodexAuthAttempt> {
            reads++
            return if (reads == 1) Result.failure(IOException("offline"))
            else Result.success(CodexAuthAttempt(status = "done"))
        }
        val failed = pollCodexAuthAttempt(
            readAttempt = ::read,
            readStatus = { error("status must not be read for a failed poll") },
        )
        assertTrue(failed.isFailure)
        val retried = pollCodexAuthAttempt(
            readAttempt = ::read,
            readStatus = { Result.success(CodexAuthStatus(signedIn = true)) },
        ).getOrThrow()
        assertEquals("done", retried.attempt.status)
        assertEquals(2, reads)
    }

    @Test fun accountStatusContainsOnlyPublicIdentity() {
        val signedIn = pidashJson.decodeFromString(CodexAuthStatus.serializer(), """{"signedIn":true,"accountId":"account-fixture"}""")
        assertTrue(signedIn.signedIn)
        assertEquals("account-fixture", signedIn.accountId)
        assertFalse(pidashJson.decodeFromString(CodexAuthStatus.serializer(), """{"signedIn":false}""").signedIn)
    }
}
