package com.sam.pidash.ui.live

import java.io.IOException
import java.io.OutputStream

/**
 * Writes a completed download to the selected document. On failure, deletion is attempted because
 * the provider may have created the target even if opening its output stream failed.
 */
internal fun saveDownloadedBytes(
    bytes: ByteArray,
    openTarget: () -> OutputStream?,
    deleteTarget: () -> Boolean,
): Result<Unit> {
    var opening = true
    try {
        val output = openTarget() ?: throw IOException("无法打开目标文件")
        opening = false
        output.use { stream ->
            stream.write(bytes)
            stream.flush()
        }
        return Result.success(Unit)
    } catch (error: Exception) {
        val removed = runCatching { deleteTarget() }.getOrDefault(false)
        val cleanup = if (removed) "已清理未完成文件" else "目标位置可能残留未完成文件，请手动检查并删除"
        val reason = error.message ?: if (opening) "无法打开目标文件" else "写入失败"
        return Result.failure(IOException("保存文件失败：$reason；$cleanup", error))
    }
}
