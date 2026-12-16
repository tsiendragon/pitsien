package com.sam.pidash.ui.markdown

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sam.pidash.ui.theme.PiDashTheme
import com.sam.pidash.ui.theme.PiType
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class MermaidRendererTest {
    @get:Rule val compose = createComposeRule()

    private val source = "flowchart LR\n  A[Start] --> B{Ready?}"
    private val fence = "```MeRmAiD\n$source\n```"
    private val request = MermaidRequest(source, dark = false, density = 2f, fontSizePx = 32f)
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun onlyMermaidFencesRequestDiagramsAndPendingAndFailedKeepVerbatimSource() {
        assertEquals(MdBlock.Code("MeRmAiD", source), MarkdownParser.parse(fence).single())
        val state = MutableStateFlow<MermaidLayout>(MermaidLayout.Pending)
        val requests = mutableListOf<MermaidRequest>()
        val renderer = MermaidRenderer { requests += it; state }
        compose.setContent {
            CompositionLocalProvider(LocalMermaidRenderer provides renderer) {
                PiDashTheme { MarkdownBody("$fence\n```kotlin\nval x = 1\n```") }
            }
        }
        compose.onNodeWithText(source).assertIsDisplayed()
        compose.onNodeWithText("val x = 1").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(source, requests.single().source)
            state.value = MermaidLayout.Failed
        }
        compose.onNodeWithText(source).assertIsDisplayed()
        compose.onNodeWithText("val x = 1").assertIsDisplayed()
    }

    @Test fun readyBitmapFits360dpAtDoubleFontScaleAndOpensZoomViewer() {
        val state = MutableStateFlow<MermaidLayout>(MermaidLayout.Pending)
        lateinit var actual: MermaidRequest
        val renderer = MermaidRenderer { actual = it; state }
        val density = Density(2f, 2f)
        compose.setContent {
            CompositionLocalProvider(LocalMermaidRenderer provides renderer, LocalDensity provides density) {
                PiDashTheme(darkTheme = true) { MarkdownBody(fence, style = PiType.body) }
            }
        }
        compose.onNodeWithText(source).assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(actual.dark)
            assertEquals(density.density, actual.density)
            assertEquals(with(density) { PiType.body.fontSize.toPx() }, actual.fontSizePx)
            state.value = MermaidLayout.Ready(Bitmap.createBitmap(1600, 400, Bitmap.Config.ARGB_8888))
        }
        compose.onNodeWithText(source).assertDoesNotExist()
        val image = compose.onNodeWithContentDescription(source).assertIsDisplayed()
        val bounds = image.getUnclippedBoundsInRoot()
        assertEquals(360.dp, bounds.width)
        assertEquals(90.dp, bounds.height)
        image.performClick()
        compose.onNodeWithContentDescription("关闭图片").assertIsDisplayed().performClick()
        compose.runOnIdle {
            state.value = MermaidLayout.Ready(Bitmap.createBitmap(100, 3000, Bitmap.Config.ARGB_8888))
        }
        assertEquals(600.dp, image.getUnclippedBoundsInRoot().height)
    }

    @Test fun cacheCoalescesPendingAndSerializesUntilCompletionAndCachesFailures() {
        val gate = CompletableDeferred<Unit>()
        val calls = mutableListOf<MermaidRequest>()
        val cache = CachingMermaidRenderer {
            calls += it
            gate.await()
            if (it.dark) error("script error")
            MermaidLayout.Ready(Bitmap.createBitmap(20, 10, Bitmap.Config.ARGB_8888))
        }
        val first = cache.render(request)
        assertSame(first, cache.render(request.copy()))
        val dark = cache.render(request.copy(dark = true))
        val dense = cache.render(request.copy(density = 3f))
        val large = cache.render(request.copy(fontSizePx = 64f))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(request), calls)
        assertSame(MermaidLayout.Pending, first.value)
        gate.complete(Unit)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(4, calls.size)
        assertSame(first, cache.render(request))
        assertSame(dark, cache.render(request.copy(dark = true)))
        assertSame(MermaidLayout.Failed, dark.value)
        assertTrue(listOf(first, dense, large).all { it.value is MermaidLayout.Ready })
        cache.dispose()
        assertSame(MermaidLayout.Failed, cache.render(request).value)
    }

    @Suppress("DEPRECATION") // WebSettings still exposes the legacy permissions on API 34.
    @Test fun assetsArePackagedAndTheHostLoadsOnlyTheLocalDocumentWithMathSettings() {
        val html = context.assets.open("mermaid/index.html").bufferedReader().use { it.readText() }
        assertTrue(html.contains("src=\"./mermaid.min.js\""))
        assertTrue(html.contains("securityLevel: 'strict'"))
        assertTrue(context.assets.open("mermaid/mermaid.min.js").use { it.read() >= 0 })
        val page = WebViewMermaidRenderer(context)
        val host = page.host
        assertEquals(0f, host.alpha)
        assertFalse(host.isClickable || host.isFocusable)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, host.importantForAccessibility)
        assertEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS, host.descendantFocusability)
        assertEquals(0, host.childCount)
        val result = page.renderer.render(request)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, host.childCount)
        val view = host.getChildAt(0) as WebView
        val shadow = shadowOf(view)
        assertEquals(MermaidDocumentUrl, shadow.lastLoadedUrl)
        assertNull(shadow.getJavascriptInterface("Android"))
        assertNull(shadow.getJavascriptInterface("PiDash"))
        assertFalse(view.isClickable || view.isFocusable)
        with(view.settings) {
            assertEquals(100, textZoom)
            assertTrue(javaScriptEnabled)
            assertFalse(javaScriptCanOpenWindowsAutomatically)
            assertTrue(allowFileAccess)
            assertFalse(allowFileAccessFromFileURLs)
            assertFalse(allowUniversalAccessFromFileURLs)
            assertFalse(allowContentAccess)
            assertFalse(domStorageEnabled)
            assertFalse(databaseEnabled)
            assertFalse(supportMultipleWindows())
            assertTrue(mediaPlaybackRequiresUserGesture)
            assertTrue(blockNetworkLoads)
            assertTrue(blockNetworkImage)
            assertFalse(loadsImagesAutomatically)
            assertEquals(WebSettings.LOAD_NO_CACHE, cacheMode)
            assertFalse(builtInZoomControls || displayZoomControls || useWideViewPort || loadWithOverviewMode)
        }
        page.dispose()
        assertSame(MermaidLayout.Failed, result.value)
        assertTrue(shadow.wasDestroyCalled())
        assertEquals(0, host.childCount)
    }

    @Test fun noPageResponseTimesOutAndReleasesTheQueue() {
        val page = WebViewMermaidRenderer(context)
        val first = page.renderer.render(request)
        val second = page.renderer.render(request.copy(source = "graph TD; X-->Y"))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(9))
        assertSame(MermaidLayout.Failed, first.value)
        assertSame(MermaidLayout.Pending, second.value)
        page.dispose()
        assertSame(MermaidLayout.Failed, second.value)
    }

    @Test fun allowlistRejectsNavigationNetworkAndDirectoryEscapes() {
        assertTrue(mermaidAssetRequestAllowed("file:///android_asset/mermaid/index.html"))
        assertTrue(mermaidAssetRequestAllowed("file:///android_asset/mermaid/mermaid.min.js"))
        listOf(null, "", "https://example.org", "http://example.org", "content://local", "data:text/html,test",
            "javascript:alert(1)", "file:///data/local/a", MathDocumentUrl, MermaidAssetPrefix + "../katex/index.html",
            MermaidAssetPrefix + "%2e%2e/secret", MermaidAssetPrefix + "..\\secret",
        ).forEach { assertFalse(it, mermaidAssetRequestAllowed(it)) }
    }

    @Test fun blankCaptureIsNotAReadyDiagram() {
        val bitmap = Bitmap.createBitmap(10, 20, Bitmap.Config.ARGB_8888)
        assertFalse(bitmap.hasContent())
        bitmap.eraseColor(Color.WHITE)
        assertFalse(bitmap.hasContent())
        bitmap.setPixel(5, 19, Color.BLACK)
        assertTrue(bitmap.hasContent())
    }
}
