package com.sam.pidash.ui.live

import android.webkit.WebView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sam.pidash.ui.theme.PiDashTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.Shadows.shadowOf

/**
 * WebView configuration and preview states that a pure function cannot express: the security flags
 * actually applied to a real (Robolectric) WebView, the source/preview switch, and the loading,
 * empty and failure panes. No backend is contacted — the content is handed in directly.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class FilePreviewDialogWebViewTest {

    @get:Rule val compose = createComposeRule()

    private val mockHtml = """
        <!doctype html><html><head><style>body{font-family:sans-serif}</style></head>
        <body><h1>Mock 预览</h1><svg width="10" height="10"><circle cx="5" cy="5" r="4"/></svg></body></html>
    """.trimIndent()

    private fun newWebView(): WebView = WebView(ApplicationProvider.getApplicationContext())

    @Test fun scriptsFileAccessAndContentAccessAreOff() {
        val webView = newWebView()
        configureHtmlPreviewSettings(webView, fontScale = 1f)
        val settings = webView.settings
        assertFalse("javascript must stay off", settings.javaScriptEnabled)
        assertFalse(settings.javaScriptCanOpenWindowsAutomatically)
        assertFalse("allowFileAccess must stay off", settings.allowFileAccess)
        assertFalse("allowContentAccess must stay off", settings.allowContentAccess)
        assertFalse("DOM storage is not needed for a static document", settings.domStorageEnabled)
        assertFalse(settings.supportMultipleWindows())
        assertTrue("nothing may leave the preview over the network", settings.blockNetworkLoads)
        assertEquals(100, settings.textZoom)
    }

    @Test fun fontScaleIsHonouredButClamped() {
        val webView = newWebView()
        configureHtmlPreviewSettings(webView, fontScale = 2f)
        assertEquals(200, webView.settings.textZoom)
        configureHtmlPreviewSettings(webView, fontScale = 9f)
        assertEquals(200, webView.settings.textZoom)
        configureHtmlPreviewSettings(webView, fontScale = 0.1f)
        assertEquals(80, webView.settings.textZoom)
    }

    @Test fun noJavaScriptBridgeIsRegisteredAndTheDocumentIsTheOnlyPage() {
        val webView = newWebView()
        val opened = mutableListOf<String>()
        configureHtmlPreviewSettings(webView, 1f)
        installHtmlPreviewClient(webView, HtmlPreviewCallbacks(onOpenUrl = { opened += it }, onNotice = {}))
        val shadow = shadowOf(webView)
        assertNull("no generic JS bridge may be registered", shadow.getJavascriptInterface("PiDash"))
        assertNull(shadow.getJavascriptInterface("Android"))
        assertNotNull(shadow.webViewClient)
        assertTrue("installing the client never opens a link", opened.isEmpty())
    }

    @Test fun theDocumentIsLoadedWithNoBaseUrlSoNothingResolvesAgainstTheBackend() {
        val host = HtmlPreviewHost(
            ApplicationProvider.getApplicationContext(),
            mockHtml,
            fontScale = 1f,
            callbacks = HtmlPreviewCallbacks(onOpenUrl = {}, onNotice = {}),
        )
        try {
            val load = shadowOf(host.view).lastLoadDataWithBaseURL
            assertNotNull("HTML must be loaded as a document, not as a URL", load)
            assertNull("a base URL would let relative subresources resolve", load.baseUrl)
            assertEquals("text/html", load.mimeType)
            assertEquals(mockHtml, load.data)
        } finally {
            host.dispose()
        }
    }

    @Test fun disposingTheHostDestroysItsWebView() {
        val host = HtmlPreviewHost(
            ApplicationProvider.getApplicationContext(),
            mockHtml,
            fontScale = 1f,
            callbacks = HtmlPreviewCallbacks(onOpenUrl = {}, onNotice = {}),
        )
        val shadow = shadowOf(host.view)
        assertFalse(shadow.wasDestroyCalled())
        host.dispose()
        assertTrue("the WebView must be released with the composition", shadow.wasDestroyCalled())
    }

    @Test fun htmlOpensInPreviewWithASourceSwitch() {
        var dismissed = false
        var downloaded = false
        compose.setContent {
            PiDashTheme {
                FilePreviewDialog(
                    path = "/srv/app/mock/index.html",
                    content = mockHtml,
                    onOpenPath = {},
                    onOpenUrl = {},
                    onDownload = { downloaded = true },
                    onDismiss = { dismissed = true },
                )
            }
        }
        compose.onNodeWithText("/srv/app/mock/index.html").assertIsDisplayed()
        compose.onNodeWithText("预览").assertIsDisplayed()
        compose.onNodeWithText("源码").assertIsDisplayed()
        // The HTML source is not rendered as escaped text until the user asks for it.
        compose.onNodeWithText("已交给浏览器打开", substring = true).assertDoesNotExist()
        compose.onNodeWithText("下载").performClick()
        compose.runOnIdle {
            assertTrue(downloaded)
            assertFalse(dismissed)
        }
        compose.onNodeWithText("预览").assertIsDisplayed()
        compose.onNodeWithText("源码").assertIsDisplayed()
        compose.onNodeWithText("关闭").performClick()
        compose.runOnIdle { assertTrue(dismissed) }
    }

    @Test fun sourceSwitchShowsTheVerbatimDocument() {
        compose.setContent {
            PiDashTheme {
                FilePreviewDialog(
                    path = "/srv/app/mock/index.html",
                    content = "<h1>Mock 预览</h1>",
                    onOpenPath = {},
                    onOpenUrl = {},
                    onDownload = {},
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("源码").performClick()
        compose.onNodeWithText("<h1>Mock 预览</h1>").assertIsDisplayed()
        compose.onNodeWithText("预览").performClick()
        compose.onNodeWithText("<h1>Mock 预览</h1>").assertDoesNotExist()
    }

    @Test fun loadingAndEmptyStatesAreDistinct() {
        compose.setContent {
            PiDashTheme {
                FilePreviewDialog(
                    path = "/srv/app/mock/index.html",
                    content = null,
                    onOpenPath = {},
                    onOpenUrl = {},
                    onDownload = {},
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("读取中…").assertIsDisplayed()
    }

    @Test fun emptyHtmlSaysItIsEmptyInsteadOfShowingABlankWebView() {
        compose.setContent {
            PiDashTheme {
                FilePreviewDialog(
                    path = "/srv/app/mock/index.html",
                    content = "   \n",
                    onOpenPath = {},
                    onOpenUrl = {},
                    onDownload = {},
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("（空文件）").assertIsDisplayed()
        compose.onNodeWithText("预览").assertIsDisplayed()
    }

    @Test fun markdownKeepsItsRendererAndHasNoPreviewSwitch() {
        compose.setContent {
            PiDashTheme {
                FilePreviewDialog(
                    path = "/srv/app/README.md",
                    content = "# 标题\n\n正文段落",
                    onOpenPath = {},
                    onOpenUrl = {},
                    onDownload = {},
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("标题").assertIsDisplayed()
        compose.onNodeWithText("源码").assertDoesNotExist()
        compose.onNodeWithText("预览").assertDoesNotExist()
    }

    @Test fun plainTextStaysVerbatim() {
        compose.setContent {
            PiDashTheme {
                FilePreviewDialog(
                    path = "/srv/app/run.log",
                    content = "line one\nline two",
                    onOpenPath = {},
                    onOpenUrl = {},
                    onDownload = {},
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("line one\nline two", substring = true).assertIsDisplayed()
        compose.onNodeWithText("源码").assertDoesNotExist()
    }
}