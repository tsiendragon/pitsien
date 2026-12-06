package com.sam.pidash.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileAttachmentsTest {
    @Test fun acceptsTheRequestedTextTypesAndPdf() {
        listOf("notes.md", "data.json", "app.py", "ci.yaml", "ci.yml", "a.txt", "nginx.conf", "rows.csv", "a.pdf", "report.docx")
            .forEach { assertTrue(it, FileAttachments.isSupported(it)) }
        listOf("run.exe", "lib.so", "photo.png", "archive.zip", "noextension")
            .forEach { assertFalse(it, FileAttachments.isSupported(it)) }
    }

    @Test fun extensionMatchingIsCaseInsensitive() {
        assertTrue(FileAttachments.isTextFile("README.MD"))
        assertTrue(FileAttachments.isPdf("Paper.PDF"))
        assertEquals("json", FileAttachments.extensionOf("a.b.JSON"))
    }

    @Test fun binaryContentIsRefusedRatherThanMangled() {
        assertNull(FileAttachments.decodeText(byteArrayOf(0x4d, 0x5a, 0x00, 0x01)))
        assertEquals("héllo\n", FileAttachments.decodeText("héllo\n".toByteArray()))
        assertEquals("", FileAttachments.decodeText(ByteArray(0)))
    }

    @Test fun validateEnforcesCountTotalAndEmptiness() {
        fun file(name: String, size: Int) =
            FileAttachments.TextAttachment(name, "x".repeat(size), size, truncated = false)
        assertNull(FileAttachments.validate(listOf(file("a.txt", 10))))
        assertTrue(FileAttachments.validate(List(FileAttachments.MAX_FILES + 1) { file("a.txt", 1) })!!.contains("最多"))
        assertTrue(FileAttachments.validate(listOf(file("a.txt", FileAttachments.MAX_TOTAL_BYTES + 1)))!!.contains("合计"))
        assertTrue(FileAttachments.validate(listOf(file("a.txt", 0)))!!.contains("空文件"))
    }

    @Test fun prefixNamesEachFileAndStatesTruncation() {
        val text = FileAttachments.prefix(
            listOf(
                FileAttachments.TextAttachment("rows.csv", "a,b\n1,2", 12, truncated = false),
                FileAttachments.TextAttachment("big.log", "line", 999_999, truncated = true),
            )
        )
        assertTrue(text.startsWith("文件：rows.csv（12 B）\n```csv\na,b\n1,2\n```"))
        assertTrue(text.contains("已截断"))
        assertTrue(text.contains("```log"))
    }

    @Test fun spreadsheetsAreUploadedWholeInsteadOfBeingRefused() {
        listOf("book.xlsx", "BOOK.XLSX", "old.xls", "macro.xlsm", "binary.xlsb", "sheet.ods")
            .forEach { assertTrue(it, FileAttachments.isSheetFile(it)) }
        assertTrue(FileAttachments.isSheetFile("export", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
        assertTrue(FileAttachments.isSheetFile("legacy", "application/vnd.ms-excel"))
        // An xlsx is a zip: it must never be inlined as text, and csv stays text.
        assertFalse(FileAttachments.isTextFile("book.xlsx"))
        assertTrue(FileAttachments.isTextFile("rows.csv"))
        assertTrue(FileAttachments.isSupported("book.xlsx"))
        assertTrue(FileAttachments.isUploadable("book.xlsx"))
        // Unrelated binaries stay refused.
        assertFalse(FileAttachments.isSupported("archive.zip"))
        assertFalse(FileAttachments.isSheetFile("notes.md"))
    }

    @Test fun wordDocumentsAreUploadedRatherThanDecodedAsText() {        assertTrue(FileAttachments.isWordFile("report.DOCX"))
        assertTrue(FileAttachments.isWordFile("legacy.doc"))
        assertTrue(FileAttachments.isWordFile("memo", "application/msword"))
        assertFalse(FileAttachments.isWordFile("report.pdf"))
        assertFalse(FileAttachments.isTextFile("report.docx"))
        val prefix = FileAttachments.uploadedPrefix(
            listOf(FileAttachments.UploadedFile("report.docx", "/tmp/pi-dashboard-uploads/1-report.docx", 2_048)),
        )
        assertTrue(prefix.contains("report.docx"))
        assertTrue(prefix.contains("2.0 KB"))
        assertTrue(prefix.contains("/tmp/pi-dashboard-uploads/1-report.docx"))
    }

    @Test fun emptyPrefixKeepsTheMessageUntouched() {
        assertEquals("hi", com.sam.pidash.domain.model.composeOutgoing("hi", filePrefix = ""))
        assertEquals("文件：a.txt\n\nhi", com.sam.pidash.domain.model.composeOutgoing("hi", filePrefix = "文件：a.txt"))
    }

    @Test fun pdfPagesStayUnderTheLongestEdgeAndInsideTheMessageBudget() {
        // A4 at 72 dpi: at the old fixed 1240 width this rendered 1240x1755, and a strip page was unbounded.
        val a4 = FileAttachments.pdfRenderSteps(pageWidth = 595, pageHeight = 842)
        assertEquals(1240, a4.first().width)
        assertEquals(1755, a4.first().height)
        a4.forEach { step ->
            assertTrue("${step.width}x${step.height}", maxOf(step.width, step.height) <= 2000)
        }
        // Tall pages used to overflow 2000: the longest edge now caps them instead.
        val tall = FileAttachments.pdfRenderSteps(pageWidth = 595, pageHeight = 3000)
        assertTrue("${tall.first().height}", tall.first().height in 1990..2000)
        assertTrue(tall.first().width < tall.first().height)
        // Later steps never grow and never sharpen.
        assertEquals(a4.map { it.width to it.height }.sortedByDescending { it.first }, a4.map { it.width to it.height })
        assertEquals(a4.map { it.quality }.sortedDescending(), a4.map { it.quality })
        assertTrue(a4.last().width < a4.first().width)
        assertTrue(a4.last().quality < a4.first().quality)
        // Degenerate page boxes must still produce a renderable bitmap.
        FileAttachments.pdfRenderSteps(pageWidth = 0, pageHeight = 0).forEach { step ->
            assertTrue(step.width >= 1 && step.height >= 1)
            assertTrue(step.width <= 2000 && step.height <= 2000)
        }
    }

    @Test fun eachPdfPageLeavesRoomForTheWholeImageSet() {
        // 4 pages + base64 + prompt text have to fit the 6 MiB message total, not just 3 MiB each.
        assertTrue(FileAttachments.PDF_PAGE_BYTES * FileAttachments.MAX_PDF_PAGES <= ImageAttachments.MAX_TOTAL_BYTES)
        assertTrue(FileAttachments.PDF_PAGE_BYTES <= ImageAttachments.MAX_IMAGE_BYTES)
        assertTrue(FileAttachments.PDF_PAGE_BYTES >= 1024 * 1024)
    }

    @Test fun theFilePickerTreatsPhotosAsImagesNotUnsupportedFiles() {
        assertTrue(FileAttachments.isImage("IMG_0001.jpg"))
        assertTrue(FileAttachments.isImage("a.PNG"))
        assertTrue(FileAttachments.isImage("photo", "image/webp"))
        assertTrue(FileAttachments.isImage("blob", "application/octet-stream").not())
        assertFalse(FileAttachments.isImage("notes.md"))
        assertFalse(FileAttachments.isImage("a.pdf"))
    }
}
