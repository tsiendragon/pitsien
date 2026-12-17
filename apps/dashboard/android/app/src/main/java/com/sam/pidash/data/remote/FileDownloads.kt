package com.sam.pidash.data.remote

/** Known binary formats that must not be decoded by the plain-text preview. */
private val ARCHIVE_DOWNLOAD_EXTENSIONS = setOf(
    "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "tbz2", "xz", "txz", "zst", "lz4", "br",
    "jar", "war", "ear", "apk", "aab", "iso", "dmg",
)

private val OTHER_BINARY_DOWNLOAD_EXTENSIONS = setOf(
    "ppt", "pptx", "pptm", "odp",
    "png", "jpg", "jpeg", "gif", "webp", "bmp", "heic", "heif",
    "mp3", "wav", "ogg", "flac", "m4a", "mp4", "mov", "mkv", "avi", "webm",
    "exe", "msi", "dll", "so", "dylib", "bin", "class", "wasm",
    "db", "sqlite", "sqlite3", "parquet", "avro", "ttf", "otf", "woff", "woff2",
)

private val BINARY_DOWNLOAD_EXTENSIONS = ARCHIVE_DOWNLOAD_EXTENSIONS + OTHER_BINARY_DOWNLOAD_EXTENSIONS +
    FileAttachments.WORD_EXTENSIONS + FileAttachments.SHEET_EXTENSIONS

private fun downloadBaseName(path: String): String = path.trim()
    .substringBefore('?').substringBefore('#')
    .trimEnd('/', '\\')
    .substringAfterLast('/')
    .substringAfterLast('\\')

/** Whether this path is a known binary format that goes straight to download instead of text preview. */
internal fun isBinaryDownloadPath(path: String): Boolean =
    FileAttachments.extensionOf(downloadBaseName(path)) in BINARY_DOWNLOAD_EXTENSIONS

private const val MAX_DOWNLOAD_NAME_BYTES = 180
private val UNSAFE_DOWNLOAD_NAME_CHARS = setOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')

private fun String.takeUtf8Bytes(limit: Int): String {
    val result = StringBuilder()
    var bytes = 0
    var index = 0
    while (index < length) {
        val codePoint = Character.codePointAt(this, index)
        val value = String(Character.toChars(codePoint))
        val size = value.toByteArray(Charsets.UTF_8).size
        if (bytes + size > limit) break
        result.append(value)
        bytes += size
        index += Character.charCount(codePoint)
    }
    return result.toString()
}

/**
 * A safe display name for SAF: only the basename, no control/path punctuation, and a bounded
 * UTF-8 length. Truncation keeps a conventional short extension and never splits a code point.
 */
fun downloadFileName(path: String): String {
    // `~` can be a home-directory marker or a real basename; retain a real basename.
    val basename = downloadBaseName(path)
    if (basename.isBlank() || basename.all { it == '.' } || basename == "~") return "download"
    val cleaned = buildString(basename.length) {
        basename.forEach { char ->
            append(if (char.isISOControl() || char in UNSAFE_DOWNLOAD_NAME_CHARS) '_' else char)
        }
    }.trim().trimEnd(' ', '.')
    if (cleaned.isBlank() || cleaned.all { it == '.' }) return "download"

    val dot = cleaned.lastIndexOf('.')
    val hasExtension = dot > 0 && dot < cleaned.lastIndex && cleaned.length - dot <= 24
    val extension = if (hasExtension) cleaned.substring(dot) else ""
    val stem = if (hasExtension) cleaned.substring(0, dot) else cleaned
    val stemLimit = (MAX_DOWNLOAD_NAME_BYTES - extension.toByteArray(Charsets.UTF_8).size).coerceAtLeast(1)
    val shortened = stem.takeUtf8Bytes(stemLimit).trimEnd(' ', '.')
    return shortened.ifBlank { "download" } + extension
}
