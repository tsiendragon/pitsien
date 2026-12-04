package com.sam.pidash.data.local

import android.content.Context
import android.os.Build
import com.sam.pidash.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private const val MAX_CRASH_REPORTS = 3
private const val MAX_BREADCRUMBS = 30

internal enum class DiagnosticsConnectionState {
    CONNECTED,
    DISCONNECTED,
    RECONNECTING,
    NEEDS_AUTH,
    UNKNOWN,
}

@Serializable
private data class LiveBreadcrumb(
    val timestampMs: Long,
    val backendId: String,
    val slotKey: String,
    val detailPresent: Boolean,
    val timelineCount: Int,
    val rowCount: Int,
    val cachedSnapshot: Boolean,
    val connectionState: DiagnosticsConnectionState,
)

/**
 * Runs [block] and falls back on the two failures a phone's storage actually produces: a full or
 * unwritable disk ([IOException]) and a directory the app may no longer read ([SecurityException]).
 * Errors such as OutOfMemoryError are deliberately not caught.
 */
private inline fun <T> onDiskFailure(fallback: T, block: () -> T): T = try {
    block()
} catch (_: IOException) {
    fallback
} catch (_: SecurityException) {
    fallback
}

/** Persists a small, credential-free Live state trail and the last three fatal exceptions. */
class DiagnosticsStore internal constructor(
    private val directory: File,
    private val versionCode: Int,
    private val versionName: String,
    private val androidSdk: Int,
    private val now: () -> Long,
) {
    constructor(context: Context) : this(
        File(context.filesDir, "diagnostics"),
        BuildConfig.VERSION_CODE,
        BuildConfig.VERSION_NAME,
        Build.VERSION.SDK_INT,
        System::currentTimeMillis,
    )

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }
    private val breadcrumbsFile = File(directory, "breadcrumbs.jsonl")
    private val breadcrumbs = ArrayDeque<LiveBreadcrumb>()
    private var breadcrumbsLoaded = false

    fun installUncaughtExceptionHandler() {
        val original = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(
            chainedUncaughtExceptionHandler(original) { thread, throwable -> writeCrash(thread, throwable) },
        )
    }

    /**
     * Appends one entry to the in-memory trail and persists the bounded trail.
     *
     * @return true when the trail reached disk. A failed write (full disk, revoked directory)
     * keeps the entry in memory and reports false so the caller can show a notice instead of
     * crashing; the trail stays bounded at [MAX_BREADCRUMBS] either way.
     *
     * Records identifiers and UI state only; message bodies, credentials and backend errors are
     * not accepted. Reads and writes files: call it from a background dispatcher.
     */
    internal fun recordLiveBreadcrumb(
        backendId: String,
        slotKey: String,
        detailPresent: Boolean,
        timelineCount: Int,
        rowCount: Int,
        cachedSnapshot: Boolean,
        connectionState: DiagnosticsConnectionState,
    ): Boolean = synchronized(lock) {
        loadBreadcrumbs()
        breadcrumbs.addLast(
            LiveBreadcrumb(
                timestampMs = now(),
                backendId = redactDiagnosticValue(backendId),
                slotKey = redactDiagnosticValue(slotKey),
                detailPresent = detailPresent,
                timelineCount = timelineCount.coerceAtLeast(0),
                rowCount = rowCount.coerceAtLeast(0),
                cachedSnapshot = cachedSnapshot,
                connectionState = connectionState,
            ),
        )
        while (breadcrumbs.size > MAX_BREADCRUMBS) breadcrumbs.removeFirst()
        writeAtomically(
            breadcrumbsFile,
            breadcrumbs.joinToString(separator = "\n", postfix = "\n") {
                json.encodeToString(LiveBreadcrumb.serializer(), it)
            },
        )
    }

    /**
     * Returns crash reports newest first, followed by breadcrumbs oldest first.
     *
     * Reports a failed [Result] only when the diagnostics directory itself cannot be read, so the
     * UI can show a notice; a single unreadable crash log is described inside the text instead.
     *
     * Reads crash logs from disk: never call it on the main thread.
     */
    fun exportText(): Result<String> = synchronized(lock) {
        try {
            Result.success(report())
        } catch (error: IOException) {
            Result.failure(error)
        } catch (error: SecurityException) {
            Result.failure(error)
        }
    }

    private fun report(): String = buildString {
        loadBreadcrumbs()
        appendLine("PiDash diagnostics")
        appendLine("versionCode=$versionCode")
        appendLine("versionName=$versionName")
        appendLine("androidSdk=$androidSdk")
        appendLine("exportedAt=${Instant.ofEpochMilli(now())}")
        appendLine()
        appendLine("== Recent crashes (newest first) ==")
        val crashes = crashFiles().sortedByDescending { it.name }
        if (crashes.isEmpty()) appendLine("(none)")
        crashes.forEach { crash ->
            appendLine("-- ${crash.name} --")
            append(crashReportText(crash))
            if (!endsWith('\n')) appendLine()
        }
        appendLine()
        appendLine("== Live breadcrumbs (oldest first, at most $MAX_BREADCRUMBS) ==")
        if (breadcrumbs.isEmpty()) appendLine("(none)")
        breadcrumbs.forEach { entry ->
            appendLine(
                "${Instant.ofEpochMilli(entry.timestampMs)} " +
                    "backendId=${entry.backendId} slotKey=${entry.slotKey} " +
                    "detail=${entry.detailPresent} timeline=${entry.timelineCount} " +
                    "rows=${entry.rowCount} cachedSnapshot=${entry.cachedSnapshot} " +
                    "connection=${entry.connectionState}",
            )
        }
    }

    /**
     * Writes one crash report and prunes older ones.
     *
     * Runs on the crashing thread before the process dies, so it must stay synchronous; a failed
     * write returns false and never replaces the fatal exception (see [chainedUncaughtExceptionHandler]).
     */
    internal fun writeCrash(thread: Thread, throwable: Throwable): Boolean {
        val timestamp = now()
        val stacktrace = StringWriter().also { writer ->
            PrintWriter(writer).use { throwable.printStackTrace(it) }
        }.toString()
        val report = buildString {
            appendLine("PiDash crash report")
            appendLine("versionCode=$versionCode")
            appendLine("versionName=$versionName")
            appendLine("androidSdk=$androidSdk")
            appendLine("timestampMs=$timestamp")
            appendLine("time=${Instant.ofEpochMilli(timestamp)}")
            appendLine("thread=${redactDiagnosticValue(thread.name)} id=${thread.id}")
            appendLine("stacktrace:")
            append(stacktrace)
        }
        return synchronized(lock) {
            val target = File(directory, "crash-$timestamp-${UUID.randomUUID()}.log")
            val persisted = writeAtomically(target, report)
            pruneCrashReports()
            persisted
        }
    }

    private fun loadBreadcrumbs() {
        if (breadcrumbsLoaded) return
        breadcrumbsLoaded = true
        breadcrumbs.addAll(readStoredBreadcrumbs())
    }

    /** A missing, unreadable or unparsable trail degrades to no history; the new entry still lands in memory. */
    private fun readStoredBreadcrumbs(): List<LiveBreadcrumb> = onDiskFailure(emptyList()) {
        if (!breadcrumbsFile.isFile) {
            emptyList()
        } else {
            breadcrumbsFile.readLines().mapNotNull(::decodeBreadcrumb).takeLast(MAX_BREADCRUMBS)
        }
    }

    /** One corrupt line is skipped so it cannot hide the rest of the trail. */
    private fun decodeBreadcrumb(line: String): LiveBreadcrumb? = try {
        json.decodeFromString(LiveBreadcrumb.serializer(), line)
    } catch (_: IllegalArgumentException) {
        null
    }

    /** A report that cannot be read is described in place, keeping the rest of the export usable. */
    private fun crashReportText(crash: File): String = onDiskFailure("Unable to read crash report") {
        crash.readText()
    }

    private fun crashFiles(): List<File> = onDiskFailure(emptyList()) {
        directory.listFiles().orEmpty().filter {
            it.isFile && it.name.startsWith("crash-") && it.name.endsWith(".log")
        }
    }

    /** Failing to prune only leaves extra files behind; nothing is lost, so the error is ignored. */
    private fun pruneCrashReports() {
        onDiskFailure(Unit) {
            crashFiles().sortedBy { it.name }.dropLast(MAX_CRASH_REPORTS).forEach { it.delete() }
        }
    }

    /**
     * Writes [content] through a synced temporary file so a reader never sees a torn trail.
     *
     * @return false when the storage refused the write (full disk, revoked directory, unsupported
     * atomic move). Diagnostics are optional, so callers degrade instead of failing; Errors such
     * as OutOfMemoryError are not caught.
     */
    private fun writeAtomically(target: File, content: String): Boolean {
        val temporary = File(directory, ".${target.name}.${UUID.randomUUID()}.tmp")
        return try {
            if (!directory.isDirectory && !directory.mkdirs()) {
                false
            } else {
                FileOutputStream(temporary).use { stream ->
                    stream.write(content.toByteArray(Charsets.UTF_8))
                    // fsync keeps a report readable after a power loss, but it blocks: every
                    // caller reaches this from a background dispatcher or an already-dying thread.
                    stream.fd.sync()
                }
                moveIntoPlace(temporary, target)
                true
            }
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        } finally {
            temporary.delete()
        }
    }

    /** A filesystem without atomic replace still gets a consistent file, just not an atomic swap. */
    private fun moveIntoPlace(temporary: File, target: File) {
        try {
            Files.move(
                temporary.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}

/**
 * Preserves the original fatal-exception path even when diagnostic persistence itself fails.
 *
 * Only exceptions are swallowed: an [Error] such as OutOfMemoryError is left to propagate after
 * the original handler ran in `finally`, so a failing handler cannot hide the real crash.
 */
internal fun chainedUncaughtExceptionHandler(
    original: Thread.UncaughtExceptionHandler?,
    writeCrash: (Thread, Throwable) -> Unit,
): Thread.UncaughtExceptionHandler = Thread.UncaughtExceptionHandler { thread, throwable ->
    try {
        writeCrash(thread, throwable)
    } catch (_: Exception) {
        // A secondary diagnostics failure must never replace or suppress the fatal exception.
    } finally {
        original?.uncaughtException(thread, throwable)
    }
}

private val sensitiveAssignment = Regex(
    "(?i)\\b(token|access[_-]?token|refresh[_-]?token|cookie|set-cookie|authorization|proxy-authorization|password|passwd|secret|api[_-]?key|message|content|prompt)\\b(\\s*[:=]\\s*).*",
)

/** Removes accidental credential/message assignments from identifiers without truncating stack traces. */
internal fun redactDiagnosticValue(value: String): String = value.lineSequence().joinToString(" ") { line ->
    sensitiveAssignment.replace(line) { match ->
        "${match.groupValues[1]}${match.groupValues[2]}[REDACTED]"
    }
}