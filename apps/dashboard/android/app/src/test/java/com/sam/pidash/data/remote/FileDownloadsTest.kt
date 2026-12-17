package com.sam.pidash.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileDownloadsTest {
    @Test fun knownBinaryFormatsBypassTextPreview() {
        listOf(
            "/tmp/archive.zip", "/tmp/archive.RAR?download=1", "/tmp/a.7z", "/tmp/a.tar",
            "/tmp/a.tar.gz", "/tmp/a.tgz", "/tmp/a.bz2", "/tmp/a.xz", "/tmp/a.zst",
            "/tmp/report.docx", "/tmp/book.xlsx", "/tmp/slides.pptx", "/tmp/photo.png",
            "/tmp/app.apk", "/tmp/database.sqlite", "/tmp/movie.mp4",
        ).forEach { path -> assertTrue(path, isBinaryDownloadPath(path)) }
    }

    @Test fun textPdfHtmlAndUnknownFormatsKeepTheirExistingPreviewRouting() {
        listOf(
            "/tmp/notes.txt", "/tmp/README.md", "/tmp/report.pdf", "/tmp/index.html",
            "/tmp/source.kt", "/tmp/Makefile", "/tmp/archive.zip/notes.txt", "/tmp/file.unknown",
        ).forEach { path -> assertFalse(path, isBinaryDownloadPath(path)) }
    }

    @Test fun fileNameUsesTheResolvedBasenameIncludingHomePaths() {
        assertEquals("report.zip", downloadFileName("~/Documents/report.zip"))
        assertEquals("~report.zip", downloadFileName("/tmp/~report.zip"))
        assertEquals("~~~~", downloadFileName("/tmp/~~~~"))
        assertEquals("my report.zip", downloadFileName("/tmp/my report.zip"))
        assertEquals("my%20report.zip", downloadFileName("/tmp/my%20report.zip"))
        assertEquals("report.zip", downloadFileName("/tmp/report.zip?download=1#ignored"))
        assertEquals(".env", downloadFileName("/tmp/.env"))
    }

    @Test fun fileNameRemovesControlAndPlatformUnsafePunctuation() {
        assertEquals("a_b_c", downloadFileName("/tmp/a:b*c?d\"e<f>g|h\\i.zip"))
        assertEquals("a_b_c-d_e_f_g_h-i.zip", downloadFileName("/tmp/a:b*c-d\"e<f>g|h-i.zip"))
        assertEquals("e.zip", downloadFileName("/tmp/a:b\\c/d\\e.zip"))
        assertEquals("a_b.zip", downloadFileName("/tmp/a:b.zip"))
        assertEquals("line_break.zip", downloadFileName("/tmp/line\nbreak.zip"))
        assertEquals("report.zip", downloadFileName("/tmp/report .zip"))
        assertEquals("download", downloadFileName("/"))
        assertEquals("download", downloadFileName("~"))
        assertEquals("download", downloadFileName("/tmp/.."))
    }

    @Test fun longNamesAreBoundedInUtf8WithoutLosingTheExtensionOrSplittingEmoji() {
        val chinese = downloadFileName("/tmp/" + "资".repeat(150) + ".zip")
        assertTrue(chinese.endsWith(".zip"))
        assertTrue(chinese.toByteArray(Charsets.UTF_8).size <= 180)
        val emoji = downloadFileName("/tmp/" + "😀".repeat(100) + ".tar.gz")
        assertTrue(emoji.endsWith(".gz"))
        assertTrue(emoji.toByteArray(Charsets.UTF_8).size <= 180)
        assertFalse(emoji.any { it == '\uFFFD' })
        assertFalse(emoji.removeSuffix(".gz").last().isHighSurrogate())
    }
}
