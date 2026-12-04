package com.sam.pidash.data.remote

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.util.Base64
import com.sam.pidash.domain.model.LiveImage
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlin.math.roundToInt

/**
 * Image attachments for Live input.
 *
 * Limits mirror `shared/src/live-sessions.ts` exactly (3 MiB each, 4 images,
 * 6 MiB total) so the server never has to reject a message the UI allowed.
 * `validate` is pure and unit tested; only `read` touches Android APIs.
 */
internal object ImageAttachments {
    const val MAX_IMAGE_BYTES = 3 * 1024 * 1024
    const val MAX_IMAGES = 4
    const val MAX_TOTAL_BYTES = 6 * 1024 * 1024
    private const val MAX_SOURCE_BYTES = 24 * 1024 * 1024
    internal const val MAX_EDGE = 2000
    private const val MAX_SAMPLED_PIXELS = 8 * 1024 * 1024
    private const val INITIAL_JPEG_QUALITY = 88
    private const val MIN_JPEG_QUALITY = 40
    private const val JPEG_QUALITY_STEP = 12

    val ALLOWED_MIMES = setOf("image/png", "image/jpeg", "image/webp", "image/gif")

    /** `image/jpg`, `image/x-png` and extension-only names are all real-world cases. */
    fun normalizeMime(type: String?, name: String? = null): String? {
        val clean = type?.lowercase()?.substringBefore(';')?.trim().orEmpty()
        if (clean in ALLOWED_MIMES) return clean
        if (clean == "image/jpg" || clean == "image/pjpeg") return "image/jpeg"
        if (clean == "image/x-png") return "image/png"
        val extension = name?.substringAfterLast('.', "")?.lowercase().orEmpty()
        return when (extension) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            else -> null
        }
    }

    /** Some providers hand out `application/octet-stream`; the file signature is the truth. */
    fun sniffMime(bytes: ByteArray): String? {
        fun starts(vararg prefix: Int): Boolean =
            bytes.size >= prefix.size && prefix.indices.all { bytes[it] == prefix[it].toByte() }
        return when {
            starts(0x89, 0x50, 0x4E, 0x47) -> "image/png"
            starts(0xFF, 0xD8, 0xFF) -> "image/jpeg"
            starts(0x47, 0x49, 0x46, 0x38) -> "image/gif"
            bytes.size >= 12 && starts(0x52, 0x49, 0x46, 0x46) &&
                String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP" -> "image/webp"
            else -> null
        }
    }

    /** Returns a user-facing reason, or null when the set is sendable. */
    fun validate(images: List<LiveImage>): String? {
        if (images.size > MAX_IMAGES) return "最多附加 $MAX_IMAGES 张图片"
        var total = 0L
        for (image in images) {
            if (image.mimeType !in ALLOWED_MIMES) return "只支持 PNG/JPEG/WebP/GIF 图片"
            if (image.data.isBlank()) return "图片内容为空"
            val bytes = try {
                Base64.decode(image.data, Base64.DEFAULT).size
            } catch (_: IllegalArgumentException) {
                return "无法读取图片内容"
            }
            if (bytes > MAX_IMAGE_BYTES) return "单张图片不能超过 3 MB"
            total += bytes
        }
        return if (total > MAX_TOTAL_BYTES) "图片合计不能超过 6 MB" else null
    }

    /** A power-of-two sample bounds both dimensions and ARGB pixel memory before decoding. */
    internal fun decodeSampleSize(width: Int, height: Int): Int {
        require(width > 0 && height > 0)
        var sample = 1
        while (
            ceilingDiv(maxOf(width, height), sample) >= MAX_EDGE * 2L ||
            ceilingDiv(width, sample) * ceilingDiv(height, sample) > MAX_SAMPLED_PIXELS
        ) {
            sample *= 2
        }
        return sample
    }

    private fun ceilingDiv(value: Int, divisor: Int): Long =
        (value.toLong() + divisor - 1) / divisor

    /** Preserves aspect ratio and never enlarges an image; its longest edge is at most maxEdge. */
    internal fun fitDimensions(width: Int, height: Int, maxEdge: Int = MAX_EDGE): Pair<Int, Int> {
        require(width > 0 && height > 0 && maxEdge > 0)
        val largest = maxOf(width, height)
        if (largest <= maxEdge) return width to height
        val scale = maxEdge.toDouble() / largest
        return (width * scale).roundToInt().coerceIn(1, maxEdge) to
            (height * scale).roundToInt().coerceIn(1, maxEdge)
    }

    internal fun nextJpegQuality(quality: Int): Int? =
        if (quality <= MIN_JPEG_QUALITY) null
        else maxOf(MIN_JPEG_QUALITY, quality - JPEG_QUALITY_STEP)

    fun read(context: Context, uri: Uri): Result<LiveImage> = runCatching {
        val name = FileAttachments.displayName(context, uri)
        // Never trust the provider's mime alone: fall back to the name, then to the bytes.
        val declared = normalizeMime(context.contentResolver.getType(uri), name)
        val raw = context.contentResolver.openInputStream(uri)?.use(::readBounded)
            ?: throw IOException("无法读取这张图片")
        val type = declared ?: sniffMime(raw) ?: throw IOException("只支持 PNG/JPEG/WebP/GIF 图片")
        prepare(raw, type)
    }

    private fun readBounded(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream(256 * 1024)
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > MAX_SOURCE_BYTES) throw IOException("图片文件超过 24 MB，请先裁剪或压缩")
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    /** Uses original bytes and decode bounds for every sendability decision. */
    internal fun prepare(raw: ByteArray, type: String): LiveImage {
        if (raw.size > MAX_SOURCE_BYTES) throw IOException("图片文件超过 24 MB，请先裁剪或压缩")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("无法解码这张图片")
        if (raw.size <= MAX_IMAGE_BYTES && maxOf(bounds.outWidth, bounds.outHeight) <= MAX_EDGE) {
            // Keeping compliant originals also preserves GIF animation and PNG transparency.
            return LiveImage(type, Base64.encodeToString(raw, Base64.NO_WRAP))
        }
        return downscale(raw, bounds.outWidth, bounds.outHeight)
    }

    private fun downscale(raw: ByteArray, sourceWidth: Int, sourceHeight: Int): LiveImage {
        var bitmap = try {
            BitmapFactory.decodeByteArray(
                raw,
                0,
                raw.size,
                BitmapFactory.Options().apply {
                    inSampleSize = decodeSampleSize(sourceWidth, sourceHeight)
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                },
            ) ?: throw IOException("无法解码这张图片")
        } catch (error: OutOfMemoryError) {
            throw IOException("图片像素过大，无法处理，请先裁剪或缩小")
        }
        try {
            if (bitmap.width.toLong() * bitmap.height > MAX_SAMPLED_PIXELS) {
                throw IOException("图片像素过大，无法安全处理，请先裁剪或缩小")
            }
            bitmap = scaleDown(bitmap, MAX_EDGE)
            bitmap = flattenOnWhite(bitmap)
            val out = ByteArrayOutputStream(256 * 1024)
            while (true) {
                var quality: Int? = INITIAL_JPEG_QUALITY
                while (quality != null) {
                    out.reset()
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) {
                        throw IOException("无法压缩这张图片")
                    }
                    if (out.size() <= MAX_IMAGE_BYTES) {
                        return LiveImage("image/jpeg", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
                    }
                    quality = nextJpegQuality(quality)
                }
                val edge = maxOf(bitmap.width, bitmap.height)
                if (edge <= 1) throw IOException("压缩后仍超过 3 MB，请先裁剪")
                bitmap = scaleDown(bitmap, (edge / 2).coerceAtLeast(1))
            }
        } catch (error: OutOfMemoryError) {
            throw IOException("图片像素过大，无法处理，请先裁剪或缩小")
        } finally {
            bitmap.recycle()
        }
    }

    private fun scaleDown(source: Bitmap, maxEdge: Int): Bitmap {
        val (width, height) = fitDimensions(source.width, source.height, maxEdge)
        if (width == source.width && height == source.height) return source
        val scaled = Bitmap.createScaledBitmap(source, width, height, true)
        if (scaled !== source) source.recycle()
        return scaled
    }

    /** JPEG has no alpha: composite first so transparent pixels do not become black. */
    private fun flattenOnWhite(source: Bitmap): Bitmap {
        if (!source.hasAlpha()) return source
        val flattened = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(flattened)
            canvas.drawColor(Color.WHITE)
            canvas.drawBitmap(source, 0f, 0f, null)
        } catch (error: Throwable) {
            flattened.recycle()
            throw error
        }
        source.recycle()
        return flattened
    }
}