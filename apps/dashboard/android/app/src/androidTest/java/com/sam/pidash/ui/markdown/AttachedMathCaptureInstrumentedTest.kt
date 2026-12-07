package com.sam.pidash.ui.markdown

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import android.view.View
import android.view.WindowManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Attached-window capture probe for the shipped KaTeX page.
 *
 * This is **not** the production renderer. [WebViewMathRenderer] keeps its WebView detached and
 * rasterises it with `draw(Canvas(Bitmap))`, which yields an all-transparent bitmap here
 * (`final-current-math-evidence.log`). This test answers the narrower question: is the blank
 * raster caused by the content/assets, or by the detached + software draw path? A pass is never
 * evidence that the production renderer works.
 *
 * Host: `androidx.activity.ComponentActivity`, already declared in the *debug* app manifest by
 * `debugImplementation(androidx.compose.ui.test.manifest)`, so it lives in the target package and
 * process where the instrumentation can observe it. An activity declared in the androidTest
 * manifest runs in the test package's own process — that is why the earlier probe timed out in
 * `startActivitySync` and never reached `onCreate`.
 *
 * Two capture paths per formula:
 *  * window `PixelCopy` — the compositor's own buffer, i.e. what is really on screen;
 *  * `View.draw(Canvas(Bitmap))` on the *attached* view — isolates attachment from the software
 *    raster path the renderer uses.
 */
@RunWith(AndroidJUnit4::class)
class AttachedMathCaptureInstrumentedTest {

    private companion object {
        const val Tag = "AttachedMathEvidence"
        val displayTex = "\\sum_{k=1}^{n} k^2 = \\frac{n(n+1)(2n+1)}{6}"
        val inlineTex = listOf("\\frac{1}{2}", "x^2")

        /**
         * CSS px type sizes. The viewport is 411 CSS px wide on this device, so the display sum
         * needs a small size to stay fully inside it; the inline formulas are short enough for
         * the production 45 px target to be representable.
         */
        const val DisplayCssFontPx = 16f
        const val InlineCssFontPx = 30f

        /**
         * CSS colour used for the attached probe.
         *
         * The production renderer formats an Android ARGB int as `#%08X`, i.e. `Color.BLACK`
         * becomes `#FF000000`. CSS parses 8-digit hex as **RGBA**, so that string means
         * "red, fully transparent" — the text is painted with alpha 0. This probe deliberately
         * passes a plain `#000000` so the geometry/question is separated from that encoding bug;
         * the bug itself is measured separately in [measureProductionColorEncoding].
         */
        const val ProbeCssColor = "#000000"
        const val ExpectedKatexVersion = "0.16.22"
    }

    private data class Capture(
        val source: String,
        val width: Int,
        val height: Int,
        val nonWhitePixels: Int,
        val nonOpaquePixels: Int,
        val colors: List<String>,
        val inkWidthPx: Int,
        val inkHeightPx: Int,
        val inkOrigin: String?,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("source", source)
            .put("widthPx", width)
            .put("heightPx", height)
            .put("nonWhitePixels", nonWhitePixels)
            .put("nonOpaquePixels", nonOpaquePixels)
            .put("inkWidthPx", inkWidthPx)
            .put("inkHeightPx", inkHeightPx)
            .put("inkOrigin", inkOrigin ?: JSONObject.NULL)
            .put("sampleColors", JSONArray(colors))
    }

    @Test
    fun attachedWebViewPaintsDisplayAndInlineFormulas() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val loadedResources = Collections.synchronizedList(mutableListOf<String>())
        val blockedResources = Collections.synchronizedList(mutableListOf<String>())
        val pageFinished = CountDownLatch(1)
        val pageError = AtomicReference<String?>(null)
        val webRef = AtomicReference<WebView?>(null)
        val scenario = ActivityScenario.launch(ComponentActivity::class.java)
        val formulaResults = JSONArray()
        var control: JSONObject? = null
        try {
            scenario.onActivity { activity: Activity ->
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                activity.window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.WHITE))
                val web = WebView(activity).apply {
                    setBackgroundColor(Color.WHITE)
                    // The exact production settings function: nothing loosened, nothing added,
                    // except dropping the renderer's offscreen LAYER_TYPE_SOFTWARE override.
                    configureMathSettings(settings)
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: WebView,
                            request: WebResourceRequest,
                        ): WebResourceResponse? {
                            val url = request.url?.toString()
                            if (mathAssetRequestAllowed(url)) {
                                loadedResources += (url ?: "null")
                                return null
                            }
                            blockedResources += (url ?: "null")
                            return WebResourceResponse(
                                "text/plain", "utf-8", 403, "Blocked", emptyMap(),
                                ByteArrayInputStream(ByteArray(0)),
                            )
                        }

                        override fun onPageFinished(view: WebView, url: String) {
                            if (url == MathDocumentUrl) pageFinished.countDown()
                        }

                        override fun onReceivedError(
                            view: WebView,
                            request: WebResourceRequest,
                            error: WebResourceError,
                        ) {
                            pageError.set("${request.url} ${error.errorCode} ${error.description}")
                        }
                    }
                }
                val container = FrameLayout(activity).apply {
                    setBackgroundColor(Color.WHITE)
                    addView(
                        web,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT,
                        ),
                    )
                }
                activity.setContentView(container)
                webRef.set(web)
                web.loadUrl(MathDocumentUrl)
            }

            val web = checkNotNull(webRef.get()) { "WebView was not created" }
            assertTrue(
                "onPageFinished never fired for $MathDocumentUrl; onReceivedError=${pageError.get()}",
                pageFinished.await(90, TimeUnit.SECONDS),
            )
            assertTrue("WebView reported an error: ${pageError.get()}", pageError.get() == null)
            assertTrue("page finished but the WebView is not attached", web.isAttachedToWindow)

            val density = context.resources.displayMetrics.density
            val requests = listOf(displayTex to true) + inlineTex.map { it to false }
            requests.forEachIndexed { index, (tex, display) ->
                eval(web, "document.getElementById('out').textContent = ''; 1")
                startFrameCounter(web)
                // The production typesetting script, verbatim: same #out element, same
                // throwOnError, same CSS-px sizing rule as WebViewMathRenderer.typeset().
                val cssFontPx = if (display) DisplayCssFontPx else InlineCssFontPx
                val raw = eval(web, mathTypesetScript(tex, display, ProbeCssColor, cssFontPx), 20_000)
                    ?: error("no JS answer for formula $index")
                val typeset = JSONObject(
                    decodeString(raw) ?: error("unparsable JS result for formula $index: $raw"),
                )
                assertTrue("KaTeX rejected formula $index: $typeset", typeset.optBoolean("ok", false))
                val cssWidth = typeset.optDouble("w", 0.0)
                val cssHeight = typeset.optDouble("h", 0.0)
                assertTrue("zero bbox for formula $index: $typeset", cssWidth > 0.0 && cssHeight > 0.0)

                // Visual state: document.fonts.ready settled *and* composited frames delivered.
                val state = awaitVisualState(web)
                assertTrue("fonts.ready never settled for formula $index: $state", state.optBoolean("fontsSettled"))
                assertTrue("no composited frames for formula $index: $state", state.optInt("frames") >= 2)

                // The production renderer measures its bbox synchronously, in the same JS turn as
                // katex.render, i.e. while most KaTeX faces are still loading (pending > 0). Re-measure
                // once fonts have settled to see whether those numbers are the final ones.
                val settledBox = evalString(
                    web,
                    """
                    (function(){
                      var r = document.getElementById('out').getBoundingClientRect();
                      return JSON.stringify({w: r.width, h: r.height});
                    })()
                    """.trimIndent(),
                )?.let { runCatching { JSONObject(it) }.getOrNull() }
                val settledWidthCss = settledBox?.optDouble("w", cssWidth) ?: cssWidth
                val settledHeightCss = settledBox?.optDouble("h", cssHeight) ?: cssHeight

                val expectedWidthPx = (settledWidthCss * density).toInt()
                val expectedHeightPx = (settledHeightCss * density).toInt()
                // Font family actually applied to the typeset output, sampled while the formula
                // is still in the DOM (the later capture sanity check replaces the body).
                val appliedFont = evalString(
                    web,
                    "getComputedStyle(document.querySelector('.katex')||document.getElementById('out')).fontFamily",
                )
                val pixelCopy = captureWindow(scenario, web, index)
                val attachedDraw = captureAttachedDraw(web, index)

                val record = JSONObject()
                    .put("index", index)
                    .put("tex", tex)
                    .put("display", display)
                    .put("katexVersion", typeset.optString("katexVersion"))
                    .put("pageResources", typeset.optJSONArray("resources") ?: JSONArray())
                    .put("appliedFontFamily", appliedFont)
                    .put("cssFontPx", cssFontPx)
                    .put("cssColor", ProbeCssColor)
                    .put("cssWidthAtTypeset", cssWidth)
                    .put("cssHeightAtTypeset", cssHeight)
                    .put("cssWidthAfterFonts", settledWidthCss)
                    .put("cssHeightAfterFonts", settledHeightCss)
                    .put("expectedWidthPx", expectedWidthPx)
                    .put("expectedHeightPx", expectedHeightPx)
                    .put("density", density)
                    .put("attached", web.isAttachedToWindow)
                    .put("fonts", state.optJSONObject("fonts") ?: JSONObject())
                    .put("fontFacesLoaded", state.optInt("fontFacesLoaded"))
                    .put("fontFacesPending", state.optInt("fontFacesPending"))
                    .put("frames", state.optInt("frames"))
                    .put("windowPixelCopy", pixelCopy.toJson())
                    .put("attachedViewDraw", attachedDraw.toJson())
                    .also { Log.i(Tag, "FORMULA $it") }
                formulaResults.put(record)

                // Acceptance: the window buffer itself must contain visibly inked pixels, and the
                // ink footprint must be the same size class as KaTeX's own bbox — otherwise it is
                // some other paint (status bar, background, a placeholder).
                assertTrue(
                    "PixelCopy captured no ink for formula $index: $record",
                    pixelCopy.nonWhitePixels >= 30,
                )
                assertTrue(
                    "PixelCopy ink width ${pixelCopy.inkWidthPx}px implausible vs KaTeX bbox " +
                        "${expectedWidthPx}px for formula $index: $record",
                    pixelCopy.inkWidthPx >= (expectedWidthPx * 0.4).toInt() &&
                        pixelCopy.inkWidthPx <= (expectedWidthPx * 1.8).toInt() + 8,
                )
                assertTrue(
                    "PixelCopy ink height ${pixelCopy.inkHeightPx}px implausible vs KaTeX bbox " +
                        "${expectedHeightPx}px for formula $index: $record",
                    pixelCopy.inkHeightPx >= (expectedHeightPx * 0.4).toInt() &&
                        pixelCopy.inkHeightPx <= (expectedHeightPx * 1.8).toInt() + 8,
                )
            }

            // Control for the production path: detached WebView + software draw, same process and
            // page. Recorded rather than asserted — it is the known failure this probe explains.
            control = runProductionControl(context)

            // Does the allowlist actually run for the URLs it is meant to police?
            val allowlistEnforcement = measureAllowlistEnforcement(web, loadedResources, blockedResources)
            Log.i(Tag, "ALLOWLIST $allowlistEnforcement")

            // Direct measurement of the CSS colour encoding used by production.
            val colorEncoding = measureProductionColorEncoding(web, scenario)
            Log.i(Tag, "COLOR-ENCODING $colorEncoding")

            // Sanity control for the capture itself: a solid black block drawn into the same
            // attached WebView must be visible in the window buffer. Without this, "no ink" could
            // mean either "KaTeX did not paint" or "PixelCopy cannot see this window".
            val captureSanity = measureCaptureSanity(web, scenario)
            Log.i(Tag, "CAPTURE-SANITY $captureSanity")
            assertTrue(
                "PixelCopy cannot see ink even for a solid black test block; window capture is " +
                    "broken in this configuration, so formula results are inconclusive: $captureSanity",
                captureSanity.getJSONObject("blockPixelCopy").getInt("nonWhitePixels") > 1000,
            )

            val summary = JSONObject()
                .put("attachedWindow", true)
                .put("productionRenderer", false)
                .put("apiLevel", Build.VERSION.SDK_INT)
                .put("webViewPackage", WebView.getCurrentWebViewPackage()?.packageName)
                .put("webViewVersion", WebView.getCurrentWebViewPackage()?.versionName)
                .put("document", MathDocumentUrl)
                .put("viewSizePx", "${web.width}x${web.height}")
                .put("attachedToWindow", web.isAttachedToWindow)
                .put("fontsStatus", evalString(web, "document.fonts.status"))
                .put("fontsSize", evalString(web, "String(document.fonts.size)"))
                .put("probeCssColor", ProbeCssColor)
                .put("allowlistEnforcement", allowlistEnforcement)
                .put("productionColorEncoding", colorEncoding)
                .put("captureSanity", captureSanity)
                .put("loadedResources", JSONArray(loadedResources.distinct()))
                .put("blockedResources", JSONArray(blockedResources.distinct()))
                .put("offscreenProductionControl", control)
                .put("formulas", formulaResults)
            Log.i(Tag, "SUMMARY $summary")
            writeEvidence(context, summary)

            // Asset provenance. `shouldInterceptRequest` is not invoked for `file:///android_asset/`
            // in WebView 158, so the page's own resource timeline is the primary source; the
            // allowlist function is checked directly as well.
            val resources = loadedResources.distinct() + pageResourceUrls(formulaResults)
            if (resources.isNotEmpty()) {
                resources.forEach { url ->
                    assertTrue("Non-APK resource referenced: $url", mathAssetRequestAllowed(url))
                }
            }
            assertTrue(
                "KaTeX never initialised from the APK assets: $summary",
                evalString(web, "window.katex && window.katex.version") == ExpectedKatexVersion,
            )
            assertTrue(
                "KaTeX stylesheet did not apply: no KaTeX font faces registered",
                (evalString(web, "String(document.fonts.size)")?.toIntOrNull() ?: 0) >= 10,
            )
            (0 until formulaResults.length()).forEach { i ->
                val family = formulaResults.getJSONObject(i).optString("appliedFontFamily")
                assertTrue(
                    "KaTeX did not apply its own font family to formula $i: '$family'",
                    family.contains("KaTeX"),
                )
            }
            assertEquals(
                "the asset allowlist must still reject non-APK URLs",
                listOf(false, false, false, true),
                listOf(
                    mathAssetRequestAllowed("https://example.com/x.js"),
                    mathAssetRequestAllowed("file:///data/data/x/index.html"),
                    mathAssetRequestAllowed("file:///android_asset/katex/../secret"),
                    mathAssetRequestAllowed(MathDocumentUrl),
                ),
            )
            assertEquals(ExpectedKatexVersion, evalString(web, "window.katex && window.katex.version"))
        } finally {
            scenario.close()
        }
    }

    /* ------------------------------------------------------------------ controls */

    /**
     * Measures the colour encoding production hands to CSS.
     *
     * `WebViewMathRenderer.typeset()` builds the style value as `String.format("#%08X", color)`, and
     * `Color.BLACK` is `0xFF000000`. CSS 4-digit/8-digit hex is `#RRGGBBAA`, so the resulting string
     * is red at alpha 0 — invisible text. The same formula re-rendered with `rgba(0,0,0,1)` is the
     * comparison arm, so the difference cannot be blamed on fonts or geometry.
     */
    private fun measureProductionColorEncoding(
        web: WebView,
        scenario: ActivityScenario<ComponentActivity>,
    ): JSONObject {
        fun inkFor(colorCss: String, index: Int): JSONObject {
            val script = """
                (function(){
                  var out = document.getElementById('out');
                  out.style.color = ${jsString(colorCss)};
                  out.style.fontSize = '40px';
                  katex.render(${jsString("x^2+\\frac{1}{2}")}, out,
                    {displayMode:false, throwOnError:true, strict:false});
                  var box = out.getBoundingClientRect();
                  return JSON.stringify({w: box.width, h: box.height,
                    computed: getComputedStyle(out).color});
                })()
            """.trimIndent()
            val json = evalString(web, script)?.let { runCatching { JSONObject(it) }.getOrNull() }
                ?: return JSONObject().put("error", "no page answer")
            awaitFrames(web, 3)
            val capture = captureWindow(scenario, web, index)
            return JSONObject()
                .put("cssColor", colorCss)
                .put("computedColor", json.optString("computed"))
                .put("bboxCss", "${json.optDouble("w")}x${json.optDouble("h")}")
                .put("nonWhitePixels", capture.nonWhitePixels)
                .put("inkWidthPx", capture.inkWidthPx)
                .put("inkHeightPx", capture.inkHeightPx)
        }
        // What production actually produces for Color.BLACK, and what it almost certainly meant.
        val productionColor = String.format("#%08X", Color.BLACK)
        val intendedColor = String.format("#%06X", 0xFFFFFF and Color.BLACK)
        val production = inkFor(productionColor, 97)
        val intended = inkFor(intendedColor, 98)
        return JSONObject()
            .put("productionColorString", productionColor)
            .put("intendedColorString", intendedColor)
            .put("css8DigitHexIsRgba", true)
            .put(
                "explanation",
                "$productionColor is parsed by CSS as #RRGGBBAA = R=FF,G=00,B=00,A=00, i.e. " +
                    "fully transparent red; Android ARGB would have meant opaque black.",
            )
            .put("productionColorCapture", production)
            .put("intendedColorCapture", intended)
    }

    /**
     * Checks whether [mathAssetRequestAllowed] is actually consulted for asset URLs.
     *
     * In this WebView, `shouldInterceptRequest` is not invoked for `file:///android_asset/`
     * subresources — both the allow and the block lists stay empty. That matters for the security
     * claim around the allowlist, so this measures the observable behaviour instead of assuming it:
     * a page-initiated fetch of a *non-allowlisted* URL must fail, and the asset URL that
     * production relies on must load.
     */
    private fun measureAllowlistEnforcement(
        web: WebView,
        loaded: List<String>,
        blocked: List<String>,
    ): JSONObject {
        // A page-initiated request for something the allowlist does not cover.
        eval(
            web,
            """
            (function(){
              window.__escape = 'no-answer';
              try {
                fetch('file:///android_asset/licenses/LICENSE.txt')
                  .then(function(r){ window.__escape = 'FETCHED status ' + r.status; })
                  .catch(function(e){ window.__escape = 'blocked: ' + e; });
              } catch (e) { window.__escape = 'threw: ' + e; }
              return 0;
            })()
            """.trimIndent(),
        )
        Thread.sleep(1_500)
        val escapeAttempt = evalString(web, "String(window.__escape)")

        // The allowlisted document is genuinely reachable (KaTeX works), so a failure above is a
        // real denial and not a blanket file-URL failure.
        val mainDocumentLoaded = evalString(web, "String(!!window.katex)")
        // WebSettings is a WebView method: it must be read on the main thread.
        val settings = AtomicReference(JSONObject())
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            settings.set(
                JSONObject()
                    .put("allowFileAccess", web.settings.allowFileAccess)
                    .put("allowFileAccessFromFileURLs", web.settings.allowFileAccessFromFileURLs)
                    .put("allowUniversalAccessFromFileURLs", web.settings.allowUniversalAccessFromFileURLs)
                    .put("blockNetworkLoads", web.settings.blockNetworkLoads)
                    .put("allowContentAccess", web.settings.allowContentAccess),
            )
        }
        return JSONObject()
            .put("shouldInterceptRequestCalls", loaded.size + blocked.size)
            .put("interceptAllowlisted", JSONArray(loaded))
            .put("interceptBlocked", JSONArray(blocked))
            .put(
                "finding",
                "shouldInterceptRequest is not called for file:///android_asset/ in this WebView, " +
                    "so mathAssetRequestAllowed() never runs on the asset path; the effective " +
                    "controls are allowFileAccess + allowFileAccessFromFileURLs=false.",
            )
            .put("nonAllowlistedFetchResult", escapeAttempt)
            .put("katexReachable", mainDocumentLoaded)
            .put("settings", settings.get())
    }

    /**
     * Positive control for the capture path: paint an opaque block into the same attached WebView
     * and confirm the window buffer sees it.
     *
     * Separates "KaTeX painted nothing" from "PixelCopy cannot observe this window".
     */
    private fun measureCaptureSanity(
        web: WebView,
        scenario: ActivityScenario<ComponentActivity>,
    ): JSONObject {
        // Replace the page body with a solid black rectangle, then wait for frames.
        eval(
            web,
            """
            (function(){
              document.body.innerHTML =
                '<div id="block" style="width:300px;height:120px;background:#000000"></div>';
              return 0;
            })()
            """.trimIndent(),
        )
        awaitFrames(web, 3)
        val windowCapture = captureWindow(scenario, web, 99)
        // And the same block through the attached-view software draw, for comparison.
        val drawCapture = captureAttachedDraw(web, 99)
        return JSONObject()
            .put("note", "solid 300x120 CSS px black div, expected ~787x315 device px of ink")
            .put("blockPixelCopy", windowCapture.toJson())
            .put("blockAttachedViewDraw", drawCapture.toJson())
    }

    /** Blocks until the page has delivered [count] animation frames, or the deadline passes. */
    private fun awaitFrames(web: WebView, count: Int) {
        startFrameCounter(web)
        val base = evalString(web, "String(window.__frames || 0)")?.toIntOrNull() ?: 0
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            val now = evalString(web, "String(window.__frames || 0)")?.toIntOrNull() ?: base
            if (now - base >= count) return
            Thread.sleep(25)
        }
    }

    /**
     * Copy the composited window buffer for exactly the WebView's on-screen rect.
     *
     * PixelCopy reads the surface the compositor produced, which is why it can see content that
     * `View.draw` on a detached (or software-layered) WebView cannot. It works from the owning app
     * with no extra permission; it needs a real, visible window.
     */
    private fun captureWindow(
        scenario: ActivityScenario<ComponentActivity>,
        web: WebView,
        index: Int,
    ): Capture {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val webLocation = IntArray(2)
        var windowSize = 0 to 0
        instrumentation.runOnMainSync {
            web.getLocationInWindow(webLocation)
            val decor = web.rootView
            windowSize = decor.width to decor.height
        }
        val (windowWidth, windowHeight) = windowSize
        assertTrue("window has no size: ${windowWidth}x$windowHeight", windowWidth > 0 && windowHeight > 0)
        val rect = Rect(
            webLocation[0].coerceAtLeast(0),
            webLocation[1].coerceAtLeast(0),
            (webLocation[0] + web.width).coerceAtMost(windowWidth),
            (webLocation[1] + web.height).coerceAtMost(windowHeight),
        )
        assertTrue("WebView rect is empty: $rect", rect.width() > 0 && rect.height() > 0)

        val bitmap = Bitmap.createBitmap(rect.width(), rect.height(), Bitmap.Config.ARGB_8888)
        val result = AtomicInteger(PixelCopy.ERROR_UNKNOWN)
        val done = CountDownLatch(1)
        scenario.onActivity { activity ->
            PixelCopy.request(
                activity.window,
                rect,
                bitmap,
                { code ->
                    result.set(code)
                    done.countDown()
                },
                Handler(Looper.getMainLooper()),
            )
        }
        assertTrue("PixelCopy never answered for formula $index", done.await(10, TimeUnit.SECONDS))
        assertEquals(
            "PixelCopy failed for formula $index: ${pixelCopyError(result.get())}",
            PixelCopy.SUCCESS,
            result.get(),
        )
        return classify("windowPixelCopy[$index]", bitmap)
    }

    /** `View.draw` on the attached view: same call the production renderer makes, attached. */
    private fun captureAttachedDraw(web: WebView, index: Int): Capture {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val width = AtomicInteger(0)
        val height = AtomicInteger(0)
        instrumentation.runOnMainSync {
            width.set(web.width)
            height.set(web.height)
        }
        assertTrue("attached WebView has no size", width.get() > 0 && height.get() > 0)
        val bitmap = Bitmap.createBitmap(width.get(), height.get(), Bitmap.Config.ARGB_8888)
        instrumentation.runOnMainSync { web.draw(Canvas(bitmap)) }
        return classify("attachedViewDraw[$index]", bitmap)
    }

    /**
     * Production renderer, unmodified, on two colours.
     *
     * `Color.BLACK` is what the app actually uses. `Color.BLUE` is `0xFF0000FF`, which CSS reads as
     * opaque red — so it is the same code path with the colour-encoding bug neutralised by luck.
     * Comparing the two decides whether the blank production bitmap is the detached/software draw
     * path or the invisible-colour bug: identical geometry, identical fonts, one variable.
     */
    private fun runProductionControl(context: Context): JSONObject {
        fun renderOnce(color: Int, label: String): JSONObject {
            val renderer = WebViewMathRenderer(context)
            val request = MathRequest(displayTex, true, 45f, false, color)
            return try {
                val deadline = System.currentTimeMillis() + 25_000
                var layout = renderer.render(request)
                while (layout.pending && System.currentTimeMillis() < deadline) {
                    Thread.sleep(20)
                    layout = renderer.render(request)
                }
                val bitmap = layout.bitmap
                val (nonOpaque, nonWhite, colors) = if (bitmap == null) {
                    Triple(0, 0, emptyList<String>())
                } else {
                    val pixels = IntArray(bitmap.width * bitmap.height)
                    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                    val opaque = pixels.count { Color.alpha(it) != 0 }
                    val inked = pixels.count { pixel ->
                        val darkest = 255 - maxOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel))
                        Color.alpha(pixel) > 32 && darkest > 48
                    }
                    val sample = pixels.filter { Color.alpha(it) != 0 }
                        .distinct().take(4).map { String.format("#%08X", it) }
                    Triple(opaque, inked, sample)
                }
                JSONObject()
                    .put("label", label)
                    .put("colorArgb", String.format("#%08X", color))
                    .put("cssColorSent", String.format("#%08X", color))
                    .put("pending", layout.pending)
                    .put("failed", layout.failed)
                    .put("failureStage", layout.failureStage ?: JSONObject.NULL)
                    .put("widthPx", layout.widthPx)
                    .put("heightPx", layout.heightPx)
                    .put("hasBitmap", bitmap != null)
                    .put("nonOpaquePixels", nonOpaque)
                    .put("nonWhitePixels", nonWhite)
                    .put("sampleColors", JSONArray(colors))
                    .put("pageReady", renderer.isPageReady)
                    .also { Log.i(Tag, "CONTROL $it") }
            } finally {
                renderer.dispose()
            }
        }
        return JSONObject()
            .put("path", "detached WebView + LAYER_TYPE_SOFTWARE + draw(Canvas(Bitmap))")
            .put("black", renderOnce(Color.BLACK, "Color.BLACK (what the app uses)"))
            .put("blue", renderOnce(Color.BLUE, "Color.BLUE (ARGB #FF0000FF -> CSS opaque red)"))
    }

    /* ------------------------------------------------------------------ pixels */

    private fun classify(source: String, bitmap: Bitmap): Capture {
        val values = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(values, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        var nonWhite = 0
        var nonOpaque = 0
        var minX = Int.MAX_VALUE
        var minY = Int.MAX_VALUE
        var maxX = -1
        var maxY = -1
        val colors = LinkedHashSet<String>()
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) {
                val pixel = values[y * bitmap.width + x]
                val alpha = Color.alpha(pixel)
                if (alpha != 0) nonOpaque++
                // "Ink" = a pixel clearly darker than the white page, so a white background or a
                // transparent offscreen buffer both count as empty.
                val darkest = 255 - maxOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel))
                if (alpha > 32 && darkest > 48) {
                    nonWhite++
                    if (x < minX) minX = x
                    if (y < minY) minY = y
                    if (x > maxX) maxX = x
                    if (y > maxY) maxY = y
                    if (colors.size < 8) colors += String.format("#%08X", pixel)
                }
            }
        }
        return Capture(
            source = source,
            width = bitmap.width,
            height = bitmap.height,
            nonWhitePixels = nonWhite,
            nonOpaquePixels = nonOpaque,
            colors = colors.toList(),
            inkWidthPx = if (maxX >= 0) maxX - minX + 1 else 0,
            inkHeightPx = if (maxY >= 0) maxY - minY + 1 else 0,
            inkOrigin = if (maxX >= 0) "$minX,$minY..$maxX,$maxY" else null,
        )
    }

    private fun pixelCopyError(code: Int): String = when (code) {
        PixelCopy.ERROR_DESTINATION_INVALID -> "destination invalid"
        PixelCopy.ERROR_SOURCE_INVALID -> "source invalid (no window surface)"
        PixelCopy.ERROR_TIMEOUT -> "timeout"
        PixelCopy.ERROR_SOURCE_NO_DATA -> "source produced no data (nothing composited)"
        else -> "code $code"
    }

    /* ------------------------------------------------------------------ page JS */
    /**
     * Installs a continuous `requestAnimationFrame` counter once per page.
     *
     * A WebView that is attached and composited runs rAF at display rate; a detached or
     * non-composited one runs it once or not at all. That makes the tick delta a direct check that
     * the compositor — not just the DOM — is producing frames for this page.
     */
    private fun startFrameCounter(web: WebView) {
        eval(
            web,
            """
            (function(){
              if (window.__frameLoop) return 0;
              window.__frames = 0;
              window.__frameLoop = true;
              (function loop(){
                requestAnimationFrame(function(){ window.__frames++; loop(); });
              })();
              return 0;
            })()
            """.trimIndent(),
        )
    }

    /**
     * Waits for `document.fonts.ready` **and** for a composited-frame delta after the typeset.
     *
     * Both conditions are polled independently: `fonts.ready` may resolve in the same turn the
     * typeset returns, before the first animation frame has been delivered, so reading a frame
     * count at that instant would race (that race is what the first run of this probe hit).
     */
    private fun awaitVisualState(web: WebView): JSONObject {
        eval(
            web,
            """
            (function(){
              window.__framesAtTypeset = window.__frames || 0;
              window.__fontsSettled = false;
              document.fonts.ready.then(function(){ window.__fontsSettled = true; });
              return 0;
            })()
            """.trimIndent(),
        )
        val deadline = System.currentTimeMillis() + 20_000
        var framesDelta = 0
        while (System.currentTimeMillis() < deadline) {
            val probe = evalString(
                web,
                """
                JSON.stringify({
                  settled: !!window.__fontsSettled,
                  frames: (window.__frames || 0) - (window.__framesAtTypeset || 0),
                  status: document.fonts.status,
                  size: document.fonts.size
                })
                """.trimIndent(),
            )
            if (probe != null) {
                val json = runCatching { JSONObject(probe) }.getOrNull()
                if (json != null) {
                    framesDelta = json.optInt("frames")
                    if (json.optBoolean("settled") && framesDelta >= 2) {
                        val counts = evalString(
                            web,
                            """
                            (function(){
                              var loaded = 0, pending = 0;
                              document.fonts.forEach(function(f){ if (f.status === 'loaded') loaded++; else pending++; });
                              return JSON.stringify({loaded: loaded, pending: pending});
                            })()
                            """.trimIndent(),
                        )
                        val countsJson = counts?.let { runCatching { JSONObject(it) }.getOrNull() }
                        return JSONObject()
                            .put("fontsSettled", true)
                            .put("frames", framesDelta)
                            .put("fontFacesLoaded", countsJson?.optInt("loaded") ?: -1)
                            .put("fontFacesPending", countsJson?.optInt("pending") ?: -1)
                            .put(
                                "fonts",
                                JSONObject()
                                    .put("status", json.optString("status"))
                                    .put("size", json.optInt("size")),
                            )
                    }
                }
            }
            Thread.sleep(25)
        }
        return JSONObject()
            .put("fontsSettled", false)
            .put("frames", framesDelta)
    }

    private fun eval(web: WebView, script: String, timeoutMs: Long = 10_000): String? {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val latch = CountDownLatch(1)
        val value = AtomicReference<String?>(null)
        instrumentation.runOnMainSync {
            web.evaluateJavascript(script) { result ->
                value.set(result)
                latch.countDown()
            }
        }
        return if (latch.await(timeoutMs, TimeUnit.MILLISECONDS)) value.get() else null
    }

    /** `evaluateJavascript` answers with a JSON-encoded value; unwrap one layer of quoting. */
    private fun decodeString(raw: String?): String? {
        if (raw == null) return null
        return runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull()
    }

    private fun evalString(web: WebView, script: String): String? = decodeString(eval(web, script))

    /** Resource URLs the KaTeX page itself reported, flattened from every formula record. */
    private fun pageResourceUrls(formulas: JSONArray): List<String> {
        val out = mutableListOf<String>()
        for (i in 0 until formulas.length()) {
            val arr = formulas.optJSONObject(i)?.optJSONArray("pageResources") ?: continue
            for (j in 0 until arr.length()) arr.optString(j).takeIf { it.isNotEmpty() }?.let { out += it }
        }
        return out
    }

    private fun writeEvidence(context: Context, payload: JSONObject) {
        val text = payload.toString(2)
        // Logcat is the authoritative channel (pulled by the run script); filesDir is a backup
        // that `run-as com.sam.pidash cat` can read, since instrumentation cannot push files out.
        runCatching {
            File(context.filesDir, "attached-capture-evidence.json").writeText(text)
        }.onFailure { Log.e(Tag, "filesDir evidence write failed: $it") }
        runCatching {
            File(context.getExternalFilesDir(null) ?: context.cacheDir, "attached-capture-evidence.json")
                .writeText(text)
        }.onFailure { Log.w(Tag, "external evidence write failed: $it") }
    }
}