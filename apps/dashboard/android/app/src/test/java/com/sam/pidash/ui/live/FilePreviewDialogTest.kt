package com.sam.pidash.ui.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure routing/security decisions behind the in-app HTML preview. They are plain functions so the
 * rules that matter (what opens in a WebView, what leaves the app, what is refused) are testable
 * without a server, a WebView, or a real Mock page.
 */
class FilePreviewDialogTest {

    // --- extension routing -------------------------------------------------------------

    @Test fun htmlAndHtmGetTheWebViewPane() {
        assertTrue(isHtmlPreviewPath("/home/me/project/mock/index.html"))
        assertTrue(isHtmlPreviewPath("/home/me/project/mock/INDEX.HTM"))
        assertTrue(isHtmlPreviewPath("/home/me/project/mock/page.html?v=2#top"))
        assertEquals(FilePreviewMode.Preview, defaultPreviewMode("/srv/app/home.html"))
    }

    @Test fun otherFormatsStayInTheSourcePane() {
        assertFalse(isHtmlPreviewPath("/srv/app/README.md"))
        assertFalse(isHtmlPreviewPath("/srv/app/log.jsonl"))
        assertFalse(isHtmlPreviewPath("/srv/app/report.pdf"))
        // "html" as a directory name or a prefix is not the extension.
        assertFalse(isHtmlPreviewPath("/srv/html/notes.txt"))
        assertFalse(isHtmlPreviewPath("/srv/app/html.md"))
        assertEquals(FilePreviewMode.Source, defaultPreviewMode("/srv/app/README.md"))
    }

    @Test fun onlyHtmlOffersThePreviewSwitch() {
        assertEquals(listOf(FilePreviewMode.Preview, FilePreviewMode.Source), previewModesFor("/srv/app/a.html"))
        // Markdown/plain keep exactly one pane, so no preview switch appears.
        assertEquals(listOf(FilePreviewMode.Source), previewModesFor("/srv/app/a.md"))
        assertEquals(listOf(FilePreviewMode.Source), previewModesFor("/srv/app/a.log"))
    }

    @Test fun previewAndSourceHaveDistinctLabels() {
        val labels = previewModesFor("/srv/app/a.html").map { it.id to it.label }
        assertEquals(listOf("preview" to "预览", "source" to "源码"), labels)
    }

    // --- link policy -------------------------------------------------------------------

    @Test fun webLinksAreHandedToTheExistingExternalOpener() {
        assertEquals(WebNavigation.External("https://example.com/mock"), webNavigationFor("https://example.com/mock"))
        assertEquals(WebNavigation.External("http://localhost:8787/index.html"), webNavigationFor("http://localhost:8787/index.html"))
    }

    @Test fun everyOtherSchemeIsRefused() {
        listOf(
            "javascript:alert(1)",
            "JavaScript:alert(document.cookie)",
            "file:///etc/passwd",
            "content://com.example/file",
            "intent://scan/#Intent;scheme=zxing;end",
            "data:text/html,<script>alert(1)</script>",
            "about:blank",
            "/relative/link.html",
            "./relative.html",
            "#fragment",
            "",
        ).forEach { url ->
            assertEquals("expected $url to be refused", WebNavigation.Blocked, webNavigationFor(url))
        }
    }

    @Test fun malformedWebLinksAreRefused() {
        assertTrue(webNavigationFor("https://") is WebNavigation.Blocked)
        assertTrue(webNavigationFor("https://exa mple.com") is WebNavigation.Blocked)
        assertTrue(webNavigationFor("https://example.com/\npath") is WebNavigation.Blocked)
    }

    // --- subresource policy ------------------------------------------------------------

    @Test fun onlyTheInlineDocumentItselfMayLoad() {
        // loadDataWithBaseURL(null, …) resolves the document against `data:`; `about:` never fetches.
        assertTrue(inlineWebResourceAllowed("data:text/html;charset=utf-8,<p>hi</p>"))
        assertTrue(inlineWebResourceAllowed("DATA:image/svg+xml,%3Csvg/%3E"))
        assertTrue(inlineWebResourceAllowed("about:blank"))
    }

    @Test fun networkFileAndBlobRequestsAreIntercepted() {
        listOf(
            "https://cdn.example.com/app.css",
            "http://127.0.0.1:8787/app.js",
            "file:///sdcard/app.css",
            "content://media/app.js",
            "blob:https://example.com/1234",
            "//cdn.example.com/app.css",
            "app.css",
            "images/logo.png",
        ).forEach { url ->
            assertFalse("expected $url to be intercepted", inlineWebResourceAllowed(url))
        }
    }

    // --- link callbacks ----------------------------------------------------------------

    private class Recorder {
        val opened = mutableListOf<String>()
        val notices = mutableListOf<String>()
    }

    @Test fun routingReportsExternalLinksOnceAndNeverNavigates() {
        val recorder = Recorder()
        val callbacks = HtmlPreviewCallbacks(
            onOpenUrl = { recorder.opened += it },
            onNotice = { recorder.notices += it },
        )
        assertTrue(routeWebNavigation("https://example.com/docs", callbacks))
        assertEquals(listOf("https://example.com/docs"), recorder.opened)
        assertEquals(1, recorder.notices.size)
        assertTrue(recorder.notices.single().startsWith("已交给浏览器打开"))
    }

    @Test fun routingRefusesOtherSchemesWithAnExplanation() {
        val recorder = Recorder()
        val callbacks = HtmlPreviewCallbacks(onOpenUrl = { recorder.opened += it }, onNotice = { recorder.notices += it })
        assertTrue(routeWebNavigation("javascript:alert(1)", callbacks))
        assertTrue(recorder.opened.isEmpty())
        assertEquals(1, recorder.notices.size)
        assertTrue(recorder.notices.single().contains("仅支持 http(s)"))
    }

    // --- loading / error / empty state text --------------------------------------------

    @Test fun mainFrameFailureIsReportedAndSubresourceFailureIsNot() {
        assertEquals(null, documentFailureMessage(false, "net::ERR_BLOCKED_BY_CLIENT"))
        val mainFrame = documentFailureMessage(true, "net::ERR_FAILED")
        assertTrue("a document failure must surface", mainFrame != null && mainFrame.startsWith("无法渲染此 HTML"))
        assertTrue(mainFrame!!.endsWith("net::ERR_FAILED"))
    }

    @Test fun documentFailureTextFallsBackWhenThePlatformSaysNothing() {
        assertEquals("无法渲染此 HTML", documentFailureMessage(true, null))
        assertEquals("无法渲染此 HTML", documentFailureMessage(true, "   "))
    }
}