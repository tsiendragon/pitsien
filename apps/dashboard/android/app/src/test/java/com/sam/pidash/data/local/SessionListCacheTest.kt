package com.sam.pidash.data.local

import com.sam.pidash.domain.model.Backend
import com.sam.pidash.domain.model.LiveSummary
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import javax.crypto.KeyGenerator

class SessionListCacheTest {
    private lateinit var directory: java.nio.file.Path
    private val backend = Backend("backend-fixture", "fixture", "https://fixture.invalid", "token-fixture")
    private lateinit var cache: EncryptedSessionListCache

    @Before fun setup() {
        directory = Files.createTempDirectory("pidash-session-list")
        cache = EncryptedSessionListCache(directory.toFile(), AesGcmLiveDetailCipher { aesKey })
    }

    @After fun teardown() { directory.toFile().deleteRecursively() }

    @Test fun roundTripsEncryptedSummariesAndRejectsChangedCredentialsOrOrigin() = runBlocking {
        val expected = summary("one", sessionName = "private session title")
        cache.save(backend, listOf(expected))
        assertEquals(listOf(expected), cache.load(backend))
        assertNull(cache.load(backend.copy(token = "new-token")))
        cache.save(backend, listOf(expected))
        assertNull(cache.load(backend.copy(baseUrl = "https://other.invalid")))
        cache.save(backend, listOf(expected))
        directory.toFile().walkTopDown().filter { it.isFile }.forEach { file ->
            assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains("private session title"))
        }
    }

    @Test fun clearOnlyRemovesTheRequestedBackend() = runBlocking {
        val other = backend.copy(id = "other")
        cache.save(backend, listOf(summary("one")))
        cache.save(other, listOf(summary("two")))
        cache.clear(backend.id)
        assertNull(cache.load(backend))
        assertEquals("two", cache.load(other)!!.single().processInstanceId)
    }

    @Test fun keepsTheMostRecent200NonClosedSummaries() = runBlocking {
        val input = listOf(summary("closed", status = "closed")) +
            (0 until 205).map { summary("process-$it", lastActivityAt = it.toLong()) }
        cache.save(backend, input)
        val loaded = cache.load(backend)!!
        assertEquals(200, loaded.size)
        assertEquals((5 until 205).map { "process-$it" }.toSet(), loaded.map { it.processInstanceId }.toSet())
        assertEquals("process-204", loaded.first().processInstanceId)
        assertEquals("process-5", loaded.last().processInstanceId)
        assertFalse(loaded.any { it.status == "closed" })
    }

    private fun summary(
        process: String,
        sessionName: String? = null,
        status: String = "idle",
        lastActivityAt: Long = 0,
    ) = LiveSummary(
        processInstanceId = process,
        sessionId = "session-$process",
        sessionName = sessionName,
        cwd = "/fixture",
        status = status,
        lastActivityAt = lastActivityAt,
    )

    private companion object {
        val aesKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    }
}
