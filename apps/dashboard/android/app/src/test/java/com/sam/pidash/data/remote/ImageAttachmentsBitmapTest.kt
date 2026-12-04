package com.sam.pidash.data.remote

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Exercises real Bitmap codecs with synthetic user-sized images; no device or server is needed. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ImageAttachmentsBitmapTest {
    @Test fun smallFileWithOneOversizedEdgeIsScaledToTwoThousand() {
        val raw = encode(bitmap(100, 2500) { Color.BLUE }, Bitmap.CompressFormat.PNG)
        assertTrue(raw.size < ImageAttachments.MAX_IMAGE_BYTES)

        val image = ImageAttachments.prepare(raw, "image/png")
        val decoded = decode(image)

        assertEquals("image/jpeg", image.mimeType)
        assertEquals(80, decoded.width)
        assertEquals(2000, decoded.height)
        assertTrue(rawOf(image).size <= ImageAttachments.MAX_IMAGE_BYTES)
        decoded.recycle()
    }

    @Test fun compliantPngAndGifKeepTheirExactOriginalBytes() {
        val png = encode(bitmap(40, 60) { Color.TRANSPARENT }, Bitmap.CompressFormat.PNG)
        // A valid single-frame GIF exercises bounds decoding without converting animation to JPEG.
        val gif = byteArrayOf(
            0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 1, 0, 1, 0, 0x80.toByte(), 0, 0,
            0, 0, 0, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x2c, 0, 0, 0, 0,
            1, 0, 1, 0, 0, 2, 2, 0x44, 1, 0, 0x3b,
        )

        assertArrayEquals(png, rawOf(ImageAttachments.prepare(png, "image/png")))
        assertArrayEquals(gif, rawOf(ImageAttachments.prepare(gif, "image/gif")))
    }

    @Test fun transparentPixelsGetAWhiteBackgroundForJpeg() {
        val raw = encode(bitmap(32, 2100) { Color.TRANSPARENT }, Bitmap.CompressFormat.PNG)
        val decoded = decode(ImageAttachments.prepare(raw, "image/png"))
        assertEquals(Color.WHITE, decoded.getPixel(decoded.width / 2, decoded.height / 2))
        decoded.recycle()
    }

    @Test fun largeFileIsCompressedBelowTheProtocolLimit() {
        var seed = 42
        val raw = encode(bitmap(2100, 1200) {
            seed = seed * 1103515245 + 12345
            seed or (0xFF shl 24)
        }, Bitmap.CompressFormat.PNG)
        assertTrue(raw.size > ImageAttachments.MAX_IMAGE_BYTES)

        val image = ImageAttachments.prepare(raw, "image/png")
        val decoded = decode(image)
        assertTrue(rawOf(image).size <= ImageAttachments.MAX_IMAGE_BYTES)
        assertEquals(2000, maxOf(decoded.width, decoded.height))
        decoded.recycle()
    }

    private fun bitmap(width: Int, height: Int, color: () -> Int): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            val pixels = IntArray(width * height) { color() }
            it.setPixels(pixels, 0, width, 0, 0, width, height)
        }

    private fun encode(bitmap: Bitmap, format: Bitmap.CompressFormat): ByteArray = try {
        ByteArrayOutputStream().also {
            assertTrue(bitmap.compress(format, 90, it))
        }.toByteArray()
    } finally {
        bitmap.recycle()
    }

    private fun rawOf(image: com.sam.pidash.domain.model.LiveImage): ByteArray =
        Base64.decode(image.data, Base64.DEFAULT)

    private fun decode(image: com.sam.pidash.domain.model.LiveImage): Bitmap {
        val bytes = rawOf(image)
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: throw IOException("Test output did not decode")
    }
}
