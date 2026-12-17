package com.sam.pidash.ui.live

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileDownloadTest {
    @Test fun completeWriteFlushesAndClosesWithoutDeletingTheDocument() {
        val target = ByteArrayOutputStream()
        var deleted = false
        val result = saveDownloadedBytes(
            byteArrayOf(0, 1, 2, -1),
            openTarget = { target },
            deleteTarget = { deleted = true; true },
        )
        assertTrue(result.isSuccess)
        assertArrayEquals(byteArrayOf(0, 1, 2, -1), target.toByteArray())
        assertFalse(deleted)
    }

    @Test fun failedWriteDeletesThePartialTargetWhenTheProviderAllowsIt() {
        var deleted = false
        val failing = object : OutputStream() {
            override fun write(value: Int) = throw IOException("disk full")
        }
        val result = saveDownloadedBytes(
            byteArrayOf(1, 2, 3),
            openTarget = { failing },
            deleteTarget = { deleted = true; true },
        )
        assertTrue(deleted)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("已清理未完成文件"))
    }

    @Test fun closeFailureAlsoCleansUpTheTarget() {
        var deleted = false
        val failingClose = object : OutputStream() {
            override fun write(value: Int) = Unit
            override fun close() = throw IOException("close failed")
        }
        val result = saveDownloadedBytes(
            byteArrayOf(1, 2),
            openTarget = { failingClose },
            deleteTarget = { deleted = true; true },
        )
        assertTrue(result.isFailure)
        assertTrue(deleted)
    }

    @Test fun failedCleanupIsExplicitAboutAPossiblePartialFile() {
        val failing = object : OutputStream() {
            override fun write(value: Int) = throw IOException("interrupted")
        }
        val result = saveDownloadedBytes(
            byteArrayOf(1),
            openTarget = { failing },
            deleteTarget = { false },
        )
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("可能残留未完成文件"))
    }

    @Test fun nullOpenResultDeletesTheTargetAndConfirmsSuccessfulCleanup() {
        var deleteAttempted = false
        val result = saveDownloadedBytes(
            byteArrayOf(1),
            openTarget = { null },
            deleteTarget = { deleteAttempted = true; true },
        )
        assertTrue(result.isFailure)
        assertTrue(deleteAttempted)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("已清理未完成文件"))
    }

    @Test fun nullOpenResultWarnsWhenTheTargetCannotBeDeleted() {
        var deleteAttempted = false
        val result = saveDownloadedBytes(
            byteArrayOf(1),
            openTarget = { null },
            deleteTarget = { deleteAttempted = true; false },
        )
        assertTrue(result.isFailure)
        assertTrue(deleteAttempted)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("目标位置可能残留未完成文件，请手动检查并删除"))
    }

    @Test fun openExceptionDeletesTheTargetAndConfirmsSuccessfulCleanup() {
        var deleteAttempted = false
        val result = saveDownloadedBytes(
            byteArrayOf(1),
            openTarget = { throw IOException("provider failed") },
            deleteTarget = { deleteAttempted = true; true },
        )
        assertTrue(result.isFailure)
        assertTrue(deleteAttempted)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("已清理未完成文件"))
    }

    @Test fun openExceptionWarnsWhenDeletionThrows() {
        var deleteAttempted = false
        val result = saveDownloadedBytes(
            byteArrayOf(1),
            openTarget = { throw IOException("provider failed") },
            deleteTarget = { deleteAttempted = true; throw IOException("delete failed") },
        )
        assertTrue(result.isFailure)
        assertTrue(deleteAttempted)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("目标位置可能残留未完成文件，请手动检查并删除"))
    }
}
