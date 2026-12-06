package com.sam.pidash.data.remote

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.sam.pidash.domain.model.LiveImage
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Attachments other than images.
 *
 * The WebUI only sends the *path* of a dropped file because the file sits on the
 * agent's own machine. A phone file is not on that machine, so text files are
 * inlined as one fenced block (with an explicit truncation note) and a PDF is
 * rasterised into ordinary image parts — the two shapes the Live protocol
 * already accepts, so no server change is involved.
 */
object FileAttachments {
    const val MAX_FILES = 3
    /** Per-file inline cap; the whole prompt must stay under the 128 KiB limit. */
    const val MAX_FILE_BYTES = 32 * 1024
    const val MAX_TOTAL_BYTES = 96 * 1024
    const val MAX_PDF_PAGES = 4
    /** Word files are uploaded whole to the Dashboard host instead of inlined. */
    const val MAX_UPLOAD_BYTES = 10 * 1024 * 1024
    /** Readable page width; a page wider than this is wasted on a phone-sized image. */
    private const val PDF_RENDER_WIDTH = 1240
    /** Pi resizes images to 2000x2000 before sending, so a longer page is never seen. */
    private const val PDF_MAX_EDGE = 2000
    /**
     * Per-page byte budget. One PDF is at most [MAX_PDF_PAGES] pages, and those plus base64
     * padding have to fit the shared 6 MiB message total. Without the headroom a full PDF
     * passes the per-image check and then fails the whole set in `ImageAttachments.validate`.
     */
    val PDF_PAGE_BYTES: Int = minOf(
        ImageAttachments.MAX_IMAGE_BYTES,
        ImageAttachments.MAX_TOTAL_BYTES / MAX_PDF_PAGES - 16 * 1024,
    )
    /** (percent, JPEG quality) per attempt, sharpest first; later steps shrink the raster. */
    private val PDF_JPEG_STEPS = listOf(100 to 80, 100 to 62, 75 to 62, 55 to 56, 40 to 50)

    /** Text types worth inlining; anything else is refused rather than guessed. */
    val WORD_EXTENSIONS = setOf("doc", "docx", "docm", "dotx")
    val WORD_MIMES = setOf(
        "application/msword",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.ms-word.document.macroenabled.12",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.template",
    )

    /**
     * Spreadsheets travel the same way as Word: uploaded whole, then referenced by path.
     *
     * Inlining is not an option — a .xlsx is a zip archive, so [decodeText] rightly refuses it,
     * and the agent needs the real file to open it with its own tooling. CSV stays in the text
     * path because it is legitimately readable text.
     */
    val SHEET_EXTENSIONS = setOf("xls", "xlsx", "xlsm", "xlsb", "ods")
    val SHEET_MIMES = setOf(
        "application/vnd.ms-excel",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.ms-excel.sheet.macroenabled.12",
        "application/vnd.ms-excel.sheet.binary.macroenabled.12",
        "application/vnd.oasis.opendocument.spreadsheet",
    )

    val TEXT_EXTENSIONS = setOf(
        "md", "markdown", "mdx", "json", "jsonl", "yaml", "yml", "toml", "ini", "conf", "cfg", "env",
        "csv", "tsv", "txt", "log", "py", "sh", "bash", "zsh", "ts", "tsx", "js", "jsx", "sql",
        "xml", "html", "css", "scss", "go", "rs", "java", "kt", "kts", "swift", "c", "h", "cpp", "hpp",
        "rb", "php", "lua", "tf", "gradle", "properties", "diff", "patch",
    )

    fun extensionOf(name: String): String = name.substringAfterLast('.', "").lowercase()

    fun isTextFile(name: String): Boolean = extensionOf(name) in TEXT_EXTENSIONS

    fun isPdf(name: String): Boolean = extensionOf(name) == "pdf"

    fun isWordFile(name: String, mime: String? = null): Boolean =
        extensionOf(name) in WORD_EXTENSIONS || mime?.lowercase() in WORD_MIMES

    fun isSheetFile(name: String, mime: String? = null): Boolean =
        extensionOf(name) in SHEET_EXTENSIONS || mime?.lowercase() in SHEET_MIMES

    /** Whole-file uploads: Word documents and spreadsheets. */
    fun isUploadable(name: String, mime: String? = null): Boolean =
        isWordFile(name, mime) || isSheetFile(name, mime)

    fun isSupported(name: String): Boolean = isTextFile(name) || isPdf(name) || isUploadable(name)

    /**
     * The file picker also lists photos, so accept them by mime type or by name and hand
     * them to the image pipeline instead of refusing with "unsupported type".
     */
    fun isImage(name: String, mime: String? = null): Boolean {
        if (ImageAttachments.normalizeMime(mime, name) != null) return true
        return extensionOf(name) in setOf("png", "jpg", "jpeg", "webp", "gif")
    }

    data class TextAttachment(
        val name: String,
        val text: String,
        val sizeBytes: Int,
        val truncated: Boolean,
    )

    /** A whole Word document sent to the dashboard host; the prompt carries only its path. */
    data class UploadRequest(val name: String, val data: String, val sizeBytes: Int)
    data class UploadedFile(val name: String, val path: String, val sizeBytes: Int)

    /** Decode UTF-8 text; a NUL byte means binary and is refused, never mangled. */
    fun decodeText(bytes: ByteArray): String? {
        if (bytes.isEmpty()) return ""
        if (bytes.any { it == 0.toByte() }) return null
        val text = bytes.toString(Charsets.UTF_8)
        val controls = text.count { it.isISOControl() && it != '\n' && it != '\r' && it != '\t' }
        if (controls > text.length / 50) return null
        return text
    }

    fun validate(files: List<TextAttachment>): String? = when {
        files.size > MAX_FILES -> "最多附加 $MAX_FILES 个文本文件"
        files.sumOf { it.sizeBytes } > MAX_TOTAL_BYTES -> "附件合计超出 ${MAX_TOTAL_BYTES / 1024} KB"
        files.any { it.text.isEmpty() } -> "存在空文件"
        else -> null
    }

    fun humanSize(bytes: Int): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format("%.1f KB", bytes / 1024.0)
        else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    }

    /**
     * One fenced block per file, headed by name and size so the agent knows what
     * it is reading. Truncation is stated instead of silently cutting the file.
     */
    /** Path references for files uploaded to the host; pi reads the real file there. */
    fun uploadedPrefix(files: List<UploadedFile>): String = files.joinToString("\n\n") { file ->
        "文件：${file.name}（${humanSize(file.sizeBytes)}，已上传到 Dashboard）\n路径：${file.path}"
    }

    fun prefix(files: List<TextAttachment>): String = files.joinToString("\n\n") { file ->
        val fence = "```"
        val language = extensionOf(file.name)
        val note = if (file.truncated) "，已截断：只发送前 ${MAX_FILE_BYTES / 1024} KB" else ""
        "文件：${file.name}（${humanSize(file.sizeBytes)}$note）\n$fence$language\n${file.text.trimEnd()}\n$fence"
    }

    /**
     * Read a whole document for server upload. The bytes stay local until the
     * explicit upload request; no filename/path is inferred from the display name.
     */
    suspend fun readForUpload(context: Context, uri: Uri): Result<UploadRequest> = withContext(Dispatchers.IO) {
        runCatching {
            val name = displayName(context, uri)
            if (!isUploadable(name, runCatching { context.contentResolver.getType(uri) }.getOrNull())) {
                throw IllegalArgumentException("不是文档或表格：$name")
            }
            val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_UPLOAD_BYTES) throw IllegalArgumentException(
                        "$name 超过 ${MAX_UPLOAD_BYTES / (1024 * 1024)} MB，无法上传"
                    )
                    output.write(buffer, 0, read)
                }
                output.toByteArray()
            } ?: throw IllegalArgumentException("无法读取 $name")
            if (bytes.isEmpty()) throw IllegalArgumentException("$name 是空文件")
            UploadRequest(name, Base64.getEncoder().encodeToString(bytes), bytes.size)
        }
    }

    suspend fun readText(context: Context, uri: Uri): Result<TextAttachment> = withContext(Dispatchers.IO) {
        runCatching {
            val name = displayName(context, uri)
            if (!isTextFile(name)) throw IllegalArgumentException("不支持的文件类型：$name")
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw IllegalArgumentException("无法读取 $name")
            val text = decodeText(bytes) ?: throw IllegalArgumentException("$name 看起来是二进制文件")
            val cut = text.length > MAX_FILE_BYTES
            TextAttachment(
                name = name,
                text = if (cut) text.take(MAX_FILE_BYTES) else text,
                sizeBytes = bytes.size,
                truncated = cut,
            )
        }
    }

    /** One raster size and JPEG quality tried for a PDF page. */
    data class PdfRenderStep(val width: Int, val height: Int, val quality: Int)

    /**
     * Render attempts for one page, sharpest first. The first keeps [PDF_RENDER_WIDTH] and only
     * narrows when the page is tall enough for [PDF_MAX_EDGE] to bind, so an A4 page still
     * renders 1240x1755 instead of overflowing the longest edge. Later steps shrink the raster,
     * because a dense scan can stay over [PDF_PAGE_BYTES] even at a low JPEG quality.
     */
    fun pdfRenderSteps(pageWidth: Int, pageHeight: Int): List<PdfRenderStep> {
        val sourceWidth = pageWidth.coerceAtLeast(1)
        val sourceHeight = pageHeight.coerceAtLeast(1)
        val width = minOf(
            PDF_RENDER_WIDTH,
            (PDF_MAX_EDGE.toLong() * sourceWidth / sourceHeight).toInt().coerceAtLeast(1),
        )
        val height = (width.toDouble() * sourceHeight / sourceWidth).roundToInt().coerceIn(1, PDF_MAX_EDGE)
        return PDF_JPEG_STEPS.map { (percent, quality) ->
            PdfRenderStep(
                width = (width.toLong() * percent / 100).toInt().coerceAtLeast(1),
                height = (height.toLong() * percent / 100).toInt().coerceAtLeast(1),
                quality = quality,
            )
        }
    }

    /**
     * Render one page at [step]'s size; null when the JPEG still exceeds [PDF_PAGE_BYTES].
     * Rendering straight into the target bitmap avoids a second, blurrier rescale.
     */
    private fun renderPdfPage(page: PdfRenderer.Page, step: PdfRenderStep): ByteArray? {
        val bitmap = Bitmap.createBitmap(step.width, step.height, Bitmap.Config.ARGB_8888)
        try {
            // PDF pages are transparent by default; white avoids black backgrounds.
            bitmap.eraseColor(Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, step.quality, out)
            return out.toByteArray().takeIf { it.size <= PDF_PAGE_BYTES }
        } finally {
            bitmap.recycle()
        }
    }

    /** PDF pages become normal image parts: readable, and within the protocol limits. */
    suspend fun pdfPages(context: Context, uri: Uri): Result<List<LiveImage>> = withContext(Dispatchers.IO) {
        runCatching {
            val name = displayName(context, uri)
            if (!isPdf(name)) throw IllegalArgumentException("不是 PDF：$name")
            val descriptor: ParcelFileDescriptor = context.contentResolver.openFileDescriptor(uri, "r")
                ?: throw IllegalArgumentException("无法读取 $name")
            descriptor.use { pdf ->
                PdfRenderer(pdf).use { renderer ->
                    val pages = minOf(renderer.pageCount, MAX_PDF_PAGES)
                    if (pages == 0) throw IllegalArgumentException("$name 没有页面")
                    (0 until pages).map { index ->
                        renderer.openPage(index).use { page ->
                            val data = pdfRenderSteps(page.width, page.height)
                                .firstNotNullOfOrNull { step -> renderPdfPage(page, step) }
                                ?: throw IllegalArgumentException(
                                    "$name 第 ${index + 1} 页压缩后仍超过 ${PDF_PAGE_BYTES / 1024} KB，无法发送"
                                )
                            LiveImage("image/jpeg", Base64.getEncoder().encodeToString(data))
                        }
                    }
                }
            }
        }
    }

    fun displayName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index)?.takeIf { it.isNotBlank() }?.let { return it }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "文件"
    }
}
