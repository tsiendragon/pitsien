package com.sam.pidash.data.local

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiagnosticsStoreTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test fun breadcrumbsKeepOnlyLastThirtyAfterReloadAndRedactSensitiveAssignments() {
        val directory = temporaryFolder.newFolder("diagnostics")
        var time = 1_000L
        val clock = { ++time }
        val store = DiagnosticsStore(directory, 120, "5.89", 35, clock)
        repeat(45) { index ->
            store.recordLiveBreadcrumb(
                backendId = if (index == 44) "worker token=secret-token" else "backend-$index",
                slotKey = if (index == 44) "session cookie=secret-cookie" else "slot-$index",
                detailPresent = true,
                timelineCount = index,
                rowCount = index + 1,
                cachedSnapshot = index % 2 == 0,
                connectionState = DiagnosticsConnectionState.CONNECTED,
            )
        }

        val exported = DiagnosticsStore(directory, 120, "5.89", 35, clock).exportText().getOrThrow()
        val entries = exported.lineSequence().filter { " backendId=" in it }.toList()
        assertEquals(30, entries.size)
        assertFalse(" backendId=backend-0 " in exported)
        assertTrue(entries.first().contains("timeline=15"))
        assertTrue(entries.last().contains("timeline=44"))
        assertTrue("backendId=worker token=[REDACTED]" in exported)
        assertTrue("slotKey=session cookie=[REDACTED]" in exported)
        assertFalse("secret-token" in exported)
        assertFalse("secret-cookie" in exported)
        assertEquals(1, directory.listFiles().orEmpty().count { it.name == "breadcrumbs.jsonl" })
        assertTrue(directory.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }

    @Test fun redactionCoversCredentialsAndMessageBodyAssignmentsAcrossLines() {
        // Synthetic marker for the redaction contract, not a credential.
        val input = "token=abc\nAuthorization: Bearer abc\napi" + "_key=abc\nmessage: hello\ncontent=world\nnormal=value"
        val redacted = redactDiagnosticValue(input)
        assertEquals(
            "token=[REDACTED] Authorization: [REDACTED] api_key=[REDACTED] " + // secret-guard:allow
                "message: [REDACTED] content=[REDACTED] normal=value",
            redacted,
        )
    }

    @Test fun crashesAreAtomicBoundedAndContainMetadataAndCompleteStackTrace() {
        val directory = temporaryFolder.newFolder("diagnostics")
        var time = 2_000L
        val store = DiagnosticsStore(directory, 121, "5.90", 34) { ++time }
        repeat(4) { index ->
            val failure = IllegalStateException("fatal-$index").apply {
                initCause(NullPointerException("root-cause-$index"))
                addSuppressed(IllegalArgumentException("suppressed-$index"))
            }
            store.writeCrash(Thread("worker-$index"), failure)
        }

        val crashes = directory.listFiles().orEmpty().filter { it.name.startsWith("crash-") }
        assertEquals(3, crashes.size)
        assertTrue(directory.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
        val exported = store.exportText().getOrThrow()
        assertFalse("fatal-0" in exported)
        assertTrue(exported.indexOf("fatal-3") < exported.indexOf("fatal-2"))
        assertTrue(exported.indexOf("fatal-2") < exported.indexOf("fatal-1"))
        assertTrue("versionCode=121" in exported)
        assertTrue("versionName=5.90" in exported)
        assertTrue("androidSdk=34" in exported)
        assertTrue("thread=worker-3" in exported)
        assertTrue("timestampMs=" in exported)
        assertTrue("time=" in exported)
        assertTrue("java.lang.IllegalStateException: fatal-3" in exported)
        assertTrue("Caused by: java.lang.NullPointerException: root-cause-3" in exported)
        assertTrue("Suppressed: java.lang.IllegalArgumentException: suppressed-3" in exported)
    }

    @Test fun chainedHandlerWritesBeforeCallingOriginalWithSameArguments() {
        val thread = Thread("main")
        val failure = IllegalStateException("blank-page")
        val events = mutableListOf<String>()
        var receivedThread: Thread? = null
        var receivedFailure: Throwable? = null
        val original = Thread.UncaughtExceptionHandler { actualThread, actualFailure ->
            events += "original"
            receivedThread = actualThread
            receivedFailure = actualFailure
        }
        val handler = chainedUncaughtExceptionHandler(original) { actualThread, actualFailure ->
            events += "write"
            assertSame(thread, actualThread)
            assertSame(failure, actualFailure)
        }

        handler.uncaughtException(thread, failure)

        assertEquals(listOf("write", "original"), events)
        assertSame(thread, receivedThread)
        assertSame(failure, receivedFailure)
    }

    @Test fun breadcrumbWriteFailureKeepsTrailBoundedAndDoesNotPropagate() {
        val directory = temporaryFolder.newFolder("diagnostics")
        var time = 4_000L
        // An existing regular file where the trail directory belongs makes both the directory
        // creation and the write fail, the same shape as a full or revoked volume.
        val blocked = File(directory, "blocked").apply { writeText("not a directory") }
        val store = DiagnosticsStore(blocked, 120, "5.89", 35) { ++time }

        repeat(45) { index ->
            assertFalse(
                store.recordLiveBreadcrumb(
                    backendId = "backend-$index",
                    slotKey = "slot-$index",
                    detailPresent = true,
                    timelineCount = index,
                    rowCount = index,
                    cachedSnapshot = false,
                    connectionState = DiagnosticsConnectionState.CONNECTED,
                ),
            )
        }

        // The export still works from memory, the trail stays bounded, and the failure stayed local.
        val entries = store.exportText().getOrThrow().lineSequence().filter { " backendId=" in it }.toList()
        assertEquals(30, entries.size)
        assertTrue(entries.first().contains("timeline=15"))
        assertTrue(entries.last().contains("timeline=44"))
    }

    @Test fun damagedBreadcrumbTrailDegradesInsideTheExport() {
        val directory = temporaryFolder.newFolder("diagnostics")
        var time = 5_000L
        // A directory where the trail belongs cannot be read as text: the export degrades to no
        // history instead of failing, and the new entry is still kept in memory.
        File(directory, "breadcrumbs.jsonl").mkdirs()
        val store = DiagnosticsStore(directory, 120, "5.89", 35) { ++time }

        val recorded = store.recordLiveBreadcrumb(
            backendId = "backend-after-damage",
            slotKey = "slot",
            detailPresent = false,
            timelineCount = 0,
            rowCount = 0,
            cachedSnapshot = true,
            connectionState = DiagnosticsConnectionState.UNKNOWN,
        )
        val exported = store.exportText().getOrThrow()

        assertFalse(recorded)
        assertTrue("backendId=backend-after-damage" in exported)
        assertEquals(0, directory.listFiles().orEmpty().count { it.name.endsWith(".tmp") })
    }

    @Test fun unreadableCrashLogIsDescribedInPlaceOfTheExport() {
        val directory = temporaryFolder.newFolder("diagnostics")
        var time = 5_500L
        val unreadable = File(directory, "crash-1000-unreadable.log").apply { writeText("crash") }
        // Root and some CI sandboxes ignore mode bits; the degradation path needs a read denial.
        assumeTrue("file mode bits are not enforced here", !unreadable.setReadable(false) || !unreadable.canRead())
        val store = DiagnosticsStore(directory, 120, "5.89", 35) { ++time }

        val exported = store.exportText().getOrThrow()

        assertTrue("Unable to read crash report" in exported)
        assertTrue("== Live breadcrumbs" in exported)
    }

    @Test fun crashWriteFailureIsReportedWithoutThrowing() {
        val directory = temporaryFolder.newFolder("diagnostics")
        val blocked = File(directory, "blocked").apply { writeText("not a directory") }
        val store = DiagnosticsStore(blocked, 120, "5.89", 35) { 6_000L }

        assertFalse(store.writeCrash(Thread("main"), IllegalStateException("fatal-blocked")))
        assertEquals("not a directory", blocked.readText())
    }

    @Test fun chainedHandlerCallsOriginalAndLetsOutOfMemoryErrorPropagate() {
        val thread = Thread("main")
        val failure = IllegalStateException("blank-page")
        var receivedThread: Thread? = null
        var receivedFailure: Throwable? = null
        val original = Thread.UncaughtExceptionHandler { actualThread, actualFailure ->
            receivedThread = actualThread
            receivedFailure = actualFailure
        }
        val handler = chainedUncaughtExceptionHandler(original) { _, _ -> throw OutOfMemoryError("heap") }

        val thrown = assertThrows(OutOfMemoryError::class.java) { handler.uncaughtException(thread, failure) }

        assertEquals("heap", thrown.message)
        assertSame(thread, receivedThread)
        assertSame(failure, receivedFailure)
    }

    @Test fun chainedHandlerStillCallsOriginalWhenWritingFails() {
        val thread = Thread("main")
        val failure = IllegalStateException("blank-page")
        var receivedThread: Thread? = null
        var receivedFailure: Throwable? = null
        val original = Thread.UncaughtExceptionHandler { actualThread, actualFailure ->
            receivedThread = actualThread
            receivedFailure = actualFailure
        }
        val handler = chainedUncaughtExceptionHandler(original) { _, _ ->
            throw UnsupportedOperationException("disk unavailable")
        }

        handler.uncaughtException(thread, failure)

        assertSame(thread, receivedThread)
        assertSame(failure, receivedFailure)
    }

    @Test fun chainedHandlerWithoutOriginalDoesNotReplaceFatalException() {
        val thread = Thread("main")
        val failure = IllegalStateException("blank-page")
        var written = false
        val handler = chainedUncaughtExceptionHandler(null) { actualThread, actualFailure ->
            written = true
            assertSame(thread, actualThread)
            assertSame(failure, actualFailure)
        }

        handler.uncaughtException(thread, failure)

        assertTrue(written)
    }

    @Test fun installedHandlerRetainsPreviousProcessHandlerAndPersistsCrash() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        var received: Throwable? = null
        Thread.setDefaultUncaughtExceptionHandler { _, throwable -> received = throwable }
        try {
            val directory = temporaryFolder.newFolder("installed")
            val store = DiagnosticsStore(directory, 120, "5.89", 35) { 3_000L }
            store.installUncaughtExceptionHandler()
            val failure = IllegalStateException("fatal-install")
            Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread("main"), failure)
            assertSame(failure, received)
            assertTrue(store.exportText().getOrThrow().contains("java.lang.IllegalStateException: fatal-install"))
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous)
        }
    }
}
