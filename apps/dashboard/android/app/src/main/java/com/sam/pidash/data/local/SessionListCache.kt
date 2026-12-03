package com.sam.pidash.data.local

import android.content.Context
import com.sam.pidash.data.remote.pidashJson
import com.sam.pidash.domain.model.Backend
import com.sam.pidash.domain.model.LiveSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

interface SessionListCache {
    suspend fun load(backend: Backend): List<LiveSummary>?
    suspend fun save(backend: Backend, list: List<LiveSummary>)
    suspend fun clear(backendId: String)
    suspend fun clearAll()
}

object NoSessionListCache : SessionListCache {
    override suspend fun load(backend: Backend): List<LiveSummary>? = null
    override suspend fun save(backend: Backend, list: List<LiveSummary>) = Unit
    override suspend fun clear(backendId: String) = Unit
    override suspend fun clearAll() = Unit
}

@Serializable
private data class SessionListEnvelope(
    val version: Int,
    val sessions: List<LiveSummary>,
)

/** Encrypted, credential-bound session summaries for offline startup. */
class EncryptedSessionListCache(
    private val root: File,
    private val cipher: LiveDetailCipher,
) : SessionListCache {
    constructor(context: Context) : this(
        root = File(File(context.noBackupFilesDir, DETAIL_ROOT_DIRECTORY), ROOT_DIRECTORY),
        cipher = AesGcmLiveDetailCipher(::androidLiveDetailKey),
    )

    private val lock = Any()

    override suspend fun load(backend: Backend): List<LiveSummary>? = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val file = fileFor(backend.id)
            if (!file.isFile) return@synchronized null
            try {
                val encrypted = file.readBytes()
                val plaintext = cipher.decrypt(encrypted, aad(backend))
                val envelope = pidashJson.decodeFromString(SessionListEnvelope.serializer(), plaintext.toString(Charsets.UTF_8))
                if (envelope.version != VERSION) {
                    file.delete()
                    null
                } else envelope.sessions
            } catch (_: Exception) {
                file.delete()
                null
            }
        }
    }

    override suspend fun save(backend: Backend, list: List<LiveSummary>) = withContext(Dispatchers.IO) {
        val sessions = list.filter { it.status != "closed" }
            .sortedByDescending { it.lastActivityAt }.take(MAX_SESSIONS)
        val plaintext = pidashJson.encodeToString(
            SessionListEnvelope.serializer(), SessionListEnvelope(VERSION, sessions),
        ).toByteArray(Charsets.UTF_8)
        val encrypted = try {
            cipher.encrypt(plaintext, aad(backend))
        } catch (_: Exception) {
            return@withContext
        }
        synchronized(lock) {
            try {
                if (!root.isDirectory && !root.mkdirs()) return@synchronized
                val file = fileFor(backend.id)
                val temporary = File(root, file.name + ".tmp")
                FileOutputStream(temporary).use { output ->
                    output.write(encrypted)
                    output.fd.sync()
                }
                try {
                    Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: Exception) {
                    Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            } catch (_: Exception) {
                // This cache is optional; never fail an authoritative server refresh.
            }
        }
    }

    override suspend fun clear(backendId: String) = withContext(Dispatchers.IO) {
        synchronized(lock) { fileFor(backendId).delete() }
        Unit
    }

    override suspend fun clearAll() = withContext(Dispatchers.IO) {
        synchronized(lock) { root.deleteRecursively() }
        Unit
    }

    private fun fileFor(backendId: String): File = File(root, sha256(backendId) + ".bin")
    private fun aad(backend: Backend): ByteArray = liveCookieBinding(backend).toByteArray(Charsets.UTF_8)

    private companion object {
        const val DETAIL_ROOT_DIRECTORY = "live-detail-cache-v1"
        const val ROOT_DIRECTORY = "session-lists"
        const val VERSION = 1
        const val MAX_SESSIONS = 200
    }
}
