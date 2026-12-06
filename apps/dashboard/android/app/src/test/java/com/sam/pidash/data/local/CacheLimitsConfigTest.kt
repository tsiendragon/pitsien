package com.sam.pidash.data.local

import com.sam.pidash.domain.model.Backend
import com.sam.pidash.domain.model.LiveDetail
import com.sam.pidash.domain.model.LiveSummary
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import javax.crypto.KeyGenerator

/** Verifies that changing limitsProvider at runtime takes effect without rebuilding the cache. */
class CacheLimitsConfigTest {
    private lateinit var directory: java.nio.file.Path
    private val cookie = "c".repeat(64)
    private val backend = Backend("backend-fixture", "fixture", "https://fixture.invalid", "token-fixture")

    @Before fun setup() { directory = Files.createTempDirectory("pidash-limits-config") }
    @After fun teardown() { directory.toFile().deleteRecursively() }

    @Test fun changingProviderTakesEffectOnNextSaveWithoutRebuild() = runBlocking {
        var limits = LiveDetailCacheLimits(
            maxEntries = 2,
            maxTotalBytes = LiveDetailCacheLimits.DEFAULT_MAX_TOTAL_BYTES,
            maxEntryBytes = LiveDetailCacheLimits.DEFAULT_MAX_ENTRY_BYTES,
        )
        val cache = EncryptedLiveDetailCache(directory.toFile(), AesGcmLiveDetailCipher { aesKey }) { limits }

        // Save 3 sessions with maxEntries=2: oldest should be evicted.
        for (i in 1..3) {
            val key = liveDetailCacheKey(backend, cookie, "process-$i")!!
            assertTrue(cache.save(key, detail("process-$i"), now = i * 1_000L))
        }
        assertEquals(2, retainedFiles().size)
        assertNull(cache.load(liveDetailCacheKey(backend, cookie, "process-1")!!, now = 3_000))
        assertNotNull(cache.load(liveDetailCacheKey(backend, cookie, "process-3")!!, now = 3_000))

        // Raise the limit to 3; saving a 4th session should NOT evict anything.
        limits = limits.copy(maxEntries = 3)
        val key4 = liveDetailCacheKey(backend, cookie, "process-4")!!
        assertTrue(cache.save(key4, detail("process-4"), now = 4_000))
        assertEquals(3, retainedFiles().size)
        assertNotNull(cache.load(liveDetailCacheKey(backend, cookie, "process-2")!!, now = 4_000))
        assertNotNull(cache.load(key4, now = 4_000))
    }

    private fun retainedFiles(): List<java.io.File> =
        directory.toFile().walkTopDown().filter { it.isFile && it.name.endsWith(".bin") }.toList()

    private fun detail(process: String) = LiveDetail(
        summary = LiveSummary(
            processInstanceId = process,
            sessionId = "session-fixture",
            cwd = "/allowed/project",
        ),
        entries = listOf(buildJsonObject { put("text", JsonPrimitive("body-$process")) }),
        pendingUi = emptyList(),
    )

    private companion object {
        val aesKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    }
}
