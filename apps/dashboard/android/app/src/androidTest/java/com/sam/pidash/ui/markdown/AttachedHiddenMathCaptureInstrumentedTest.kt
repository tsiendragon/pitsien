package com.sam.pidash.ui.markdown

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Measures software draw and window capture while an attached math WebView is hidden. */
@RunWith(AndroidJUnit4::class)
class AttachedHiddenMathCaptureInstrumentedTest {

    private companion object {
        const val Tag = "AttachedHiddenMath"
        const val Formula = "x^2+\\frac{1}{2}"
        const val FontCssPx = 40f
        val Colors = listOf("#FF000000", "#000000")
    }

    private data class HostState(
        val name: String,
        val visibility: Int,
        val alpha: Float,
        val clipped1x1: Boolean,
        val gone: Boolean = false,
    )

    @Test
    fun hiddenAttachedWebViewSoftwareDrawProbe() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val scenario = ActivityScenario.launch(ComponentActivity::class.java)
        val states = listOf(
            HostState("VISIBLE_alpha1_clipParent1x1", View.VISIBLE, 1f, clipped1x1 = true),
            HostState("VISIBLE_alpha0_fullWindow", View.VISIBLE, 0f, clipped1x1 = false),
            HostState("INVISIBLE_fullWindow", View.INVISIBLE, 1f, clipped1x1 = false),
            HostState("GONE_fullWindow", View.GONE, 1f, clipped1x1 = false, gone = true),
        )
        val results = JSONArray()
        val failures = mutableListOf<String>()
        try {
            states.forEach { state ->
                try {
                    results.put(probeState(scenario, state))
                } catch (error: Throwable) {
                    val message = "${state.name}: ${error.stackTraceToString()}"
                    Log.e(Tag, "STATE-ERROR $message")
                    failures += message
                    results.put(JSONObject().put("state", state.name).put("error", message))
                }
            }
        } finally {
            val evidence = JSONObject()
                .put("experiment", "attached hidden WebView: View.draw versus window PixelCopy")
                .put("productionRenderer", false)
                .put("apiLevel", Build.VERSION.SDK_INT)
                .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
                .put("webViewPackage", WebView.getCurrentWebViewPackage()?.packageName)
                .put("webViewVersion", WebView.getCurrentWebViewPackage()?.versionName)
                .put("document", MathDocumentUrl)
                .put("formula", Formula)
                .put("fontCssPx", FontCssPx)
                .put("cssColors", JSONArray(Colors))
                .put("density", context.resources.displayMetrics.density)
                .put("pixelRules", JSONObject()
                    .put("nonZeroAlphaPixels", "Color.alpha(pixel) != 0")
                    .put("opaquePixels", "Color.alpha(pixel) == 255")
                    .put("nonWhitePixels", "alpha > 32 && 255-max(R,G,B) > 48"))
                .put("states", results)
            Log.i(Tag, "SUMMARY $evidence")
            writeEvidence(context, evidence)
            scenario.close()
        }
        assertTrue("one or more attached states could not be probed: $failures", failures.isEmpty())
    }

    private fun probeState(
        scenario: ActivityScenario<ComponentActivity>,
        state: HostState,
    ): JSONObject {
        val pageFinished = CountDownLatch(1)
        val pageError = AtomicReference<String?>(null)
        val webRef = AtomicReference<WebView?>(null)
        val parentRef = AtomicReference<FrameLayout?>(null)
        scenario.onActivity { activity: Activity ->
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            activity.window.setBackgroundDrawable(ColorDrawable(Color.WHITE))
            val web = WebView(activity).apply {
                setBackgroundColor(Color.WHITE)
                configureMathSettings(settings)
                visibility = state.visibility
                alpha = state.alpha
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        if (url == MathDocumentUrl) pageFinished.countDown()
                    }

                    override fun onReceivedError(
                        view: WebView,
                        request: android.webkit.WebResourceRequest,
                        error: android.webkit.WebResourceError,
                    ) {
                        pageError.set("${request.url} ${error.errorCode} ${error.description}")
                    }
                }
            }
            val parent = FrameLayout(activity).apply {
                setBackgroundColor(Color.WHITE)
                clipChildren = true
                clipToPadding = true
                val metrics = activity.resources.displayMetrics
                val childWidth = if (state.clipped1x1) metrics.widthPixels else FrameLayout.LayoutParams.MATCH_PARENT
                val childHeight = if (state.clipped1x1) metrics.heightPixels else FrameLayout.LayoutParams.MATCH_PARENT
                addView(web, FrameLayout.LayoutParams(childWidth, childHeight))
            }
            if (state.clipped1x1) {
                val windowRoot = FrameLayout(activity).apply {
                    setBackgroundColor(Color.WHITE)
                    addView(parent, FrameLayout.LayoutParams(1, 1))
                }
                activity.setContentView(windowRoot, ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ))
            } else {
                activity.setContentView(parent, ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ))
            }
            webRef.set(web)
            parentRef.set(parent)
            web.loadUrl(MathDocumentUrl)
        }
        val web = checkNotNull(webRef.get())
        val parent = checkNotNull(parentRef.get())
        try {
            assertTrue(
                "onPageFinished timed out for ${state.name}; error=${pageError.get()}",
                pageFinished.await(60, TimeUnit.SECONDS),
            )
            assertTrue("page error for ${state.name}: ${pageError.get()}", pageError.get() == null)
            startFrameCounter(web)
            val cases = JSONArray()
            Colors.forEach { cssColor ->
                val typesetRaw = eval(web, mathTypesetScript(Formula, false, cssColor, FontCssPx), 20_000)
                val typeset = JSONObject(decodeString(typesetRaw)
                    ?: error("no typeset result for ${state.name} $cssColor: $typesetRaw"))
                assertTrue("KaTeX failed for ${state.name} $cssColor: $typeset", typeset.optBoolean("ok"))
                val visual = awaitVisualState(web)
                val geometry = readGeometry(web, parent)
                val computedColor = evalString(web, "getComputedStyle(document.getElementById('out')).color")
                val draw = captureViewDraw(web)
                val pixelCopy = captureWindow(scenario, web)
                val record = JSONObject()
                    .put("cssColor", cssColor)
                    .put("computedCssColor", computedColor)
                    .put("typeset", typeset)
                    .put("onPageFinished", true)
                    .put("visualState", visual)
                    .put("geometry", geometry)
                    .put("viewDraw", draw)
                    .put("windowPixelCopy", pixelCopy)
                cases.put(record)
                Log.i(Tag, "CASE ${state.name} $record")
            }
            return JSONObject()
                .put("state", state.name)
                .put("requestedVisibility", visibilityName(state.visibility))
                .put("requestedAlpha", state.alpha.toDouble())
                .put("parentClippedTo1x1PhysicalPx", state.clipped1x1)
                .put("gone", state.gone)
                .put("cases", cases)
        } finally {
            scenario.onActivity {
                (web.parent as? ViewGroup)?.removeView(web)
                web.destroy()
            }
        }
    }

    private fun readGeometry(web: WebView, parent: FrameLayout): JSONObject {
        val result = AtomicReference<JSONObject>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val location = IntArray(2)
            val visibleRect = Rect()
            web.getLocationInWindow(location)
            val hasVisibleRect = web.getGlobalVisibleRect(visibleRect)
            val rect = Rect(location[0], location[1], location[0] + web.width, location[1] + web.height)
            result.set(JSONObject()
                .put("attached", web.isAttachedToWindow)
                .put("visibility", visibilityName(web.visibility))
                .put("windowVisibility", visibilityName(web.windowVisibility))
                .put("isShown", web.isShown)
                .put("alpha", web.alpha.toDouble())
                .put("viewWidthPx", web.width)
                .put("viewHeightPx", web.height)
                .put("parentWidthPx", parent.width)
                .put("parentHeightPx", parent.height)
                .put("parentClipChildren", parent.clipChildren)
                .put("windowRect", rect.toShortString())
                .put("globalVisibleRect", if (hasVisibleRect) visibleRect.toShortString() else JSONObject.NULL)
                .put("rootWidthPx", web.rootView.width)
                .put("rootHeightPx", web.rootView.height))
        }
        return result.get()
    }

    /** Waits for fonts and two rAF deltas; a hidden page may legitimately stop producing frames. */
    private fun awaitVisualState(web: WebView): JSONObject {
        eval(web, """
            (function(){
              window.__hiddenProbeFramesAtTypeset = window.__hiddenProbeFrames || 0;
              window.__hiddenProbeFontsSettled = false;
              document.fonts.ready.then(function(){ window.__hiddenProbeFontsSettled = true; });
              return 0;
            })()
        """.trimIndent())
        val deadline = System.currentTimeMillis() + 5_000
        var last = JSONObject()
        while (System.currentTimeMillis() < deadline) {
            val raw = evalString(web, """
                JSON.stringify({
                  fontsSettled: !!window.__hiddenProbeFontsSettled,
                  fontsStatus: document.fonts.status,
                  frames: (window.__hiddenProbeFrames || 0) -
                    (window.__hiddenProbeFramesAtTypeset || 0)
                })
            """.trimIndent())
            if (raw != null) {
                last = runCatching { JSONObject(raw) }.getOrDefault(last)
                if (last.optBoolean("fontsSettled") && last.optInt("frames") >= 2) {
                    return last.put("visualWaitCompleted", true)
                }
            }
            Thread.sleep(25)
        }
        return last.put("visualWaitCompleted", false).put("visualWaitTimedOutAfterMs", 5_000)
    }

    private fun startFrameCounter(web: WebView) {
        eval(web, """
            (function(){
              window.__hiddenProbeFrames = 0;
              (function loop(){
                requestAnimationFrame(function(){ window.__hiddenProbeFrames++; loop(); });
              })();
              return 0;
            })()
        """.trimIndent())
    }

    /** Direct software rasterisation; unlike PixelCopy this does not require visible content. */
    private fun captureViewDraw(web: WebView): JSONObject {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val size = AtomicReference(0 to 0)
        instrumentation.runOnMainSync { size.set(web.width to web.height) }
        val (width, height) = size.get()
        if (width <= 0 || height <= 0) return JSONObject().put("error", "empty view ${width}x$height")
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        instrumentation.runOnMainSync { web.draw(Canvas(bitmap)) }
        return classify("View.draw(Canvas(bitmap))", bitmap)
    }

    /** Captures the full WebView window rect, including areas clipped out by its parent. */
    private fun captureWindow(
        scenario: ActivityScenario<ComponentActivity>,
        web: WebView,
    ): JSONObject {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val geometry = AtomicReference<Triple<Rect, Int, Int>>()
        instrumentation.runOnMainSync {
            val location = IntArray(2)
            web.getLocationInWindow(location)
            geometry.set(Triple(
                Rect(location[0], location[1], location[0] + web.width, location[1] + web.height),
                web.rootView.width,
                web.rootView.height,
            ))
        }
        val (requested, rootWidth, rootHeight) = geometry.get()
        val rect = Rect(
            requested.left.coerceAtLeast(0),
            requested.top.coerceAtLeast(0),
            requested.right.coerceAtMost(rootWidth),
            requested.bottom.coerceAtMost(rootHeight),
        )
        if (rect.isEmpty) return JSONObject().put("error", "empty window rect $rect")
        val bitmap = Bitmap.createBitmap(rect.width(), rect.height(), Bitmap.Config.ARGB_8888)
        val result = AtomicInteger(PixelCopy.ERROR_UNKNOWN)
        val done = CountDownLatch(1)
        scenario.onActivity { activity ->
            PixelCopy.request(activity.window, rect, bitmap, { code ->
                result.set(code)
                done.countDown()
            }, Handler(Looper.getMainLooper()))
        }
        if (!done.await(10, TimeUnit.SECONDS)) {
            return JSONObject().put("source", "PixelCopy").put("error", "callback timeout")
        }
        val capture = classify("PixelCopy", bitmap)
        capture.put("resultCode", result.get())
            .put("result", if (result.get() == PixelCopy.SUCCESS) "SUCCESS" else pixelCopyError(result.get()))
            .put("requestedRect", rect.toShortString())
        return capture
    }

    private fun classify(source: String, bitmap: Bitmap): JSONObject {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        var nonZeroAlpha = 0
        var opaque = 0
        var nonWhite = 0
        val inkColors = LinkedHashSet<String>()
        pixels.forEach { pixel ->
            val alpha = Color.alpha(pixel)
            if (alpha != 0) nonZeroAlpha++
            if (alpha == 255) opaque++
            val darkness = 255 - maxOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel))
            if (alpha > 32 && darkness > 48) {
                nonWhite++
                if (inkColors.size < 8) inkColors += String.format("#%08X", pixel)
            }
        }
        return JSONObject()
            .put("source", source)
            .put("widthPx", bitmap.width)
            .put("heightPx", bitmap.height)
            .put("nonZeroAlphaPixels", nonZeroAlpha)
            .put("opaquePixels", opaque)
            .put("nonWhitePixels", nonWhite)
            .put("sampleInkColorsArgb", JSONArray(inkColors.toList()))
    }

    private fun eval(web: WebView, script: String, timeoutMs: Long = 10_000): String? {
        val latch = CountDownLatch(1)
        val value = AtomicReference<String?>(null)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            web.evaluateJavascript(script) { result ->
                value.set(result)
                latch.countDown()
            }
        }
        return if (latch.await(timeoutMs, TimeUnit.MILLISECONDS)) value.get() else null
    }

    private fun decodeString(raw: String?): String? {
        if (raw == null) return null
        return runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull()
    }

    private fun evalString(web: WebView, script: String): String? = decodeString(eval(web, script))

    private fun visibilityName(value: Int): String = when (value) {
        View.VISIBLE -> "VISIBLE"
        View.INVISIBLE -> "INVISIBLE"
        View.GONE -> "GONE"
        else -> value.toString()
    }

    private fun pixelCopyError(code: Int): String = when (code) {
        PixelCopy.ERROR_DESTINATION_INVALID -> "destination invalid"
        PixelCopy.ERROR_SOURCE_INVALID -> "source invalid"
        PixelCopy.ERROR_TIMEOUT -> "timeout"
        PixelCopy.ERROR_SOURCE_NO_DATA -> "source no data"
        else -> "code $code"
    }

    private fun writeEvidence(context: android.content.Context, payload: JSONObject) {
        val text = payload.toString(2)
        runCatching { File(context.filesDir, "hidden-host-evidence.json").writeText(text) }
            .onFailure { Log.e(Tag, "evidence write failed: $it") }
    }
}
