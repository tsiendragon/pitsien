package com.sam.pidash.ui.markdown

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.webkit.WebResourceRequest
import android.webkit.WebResourceError
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlin.math.max


/** Where KaTeX lives inside the APK. Nothing outside this prefix may ever be loaded. */
internal const val MathAssetPrefix = "file:///android_asset/katex/"

/**
 * The one URL check the math WebView makes.
 *
 * The page is self-contained, so the only thing it may load is the KaTeX bundle and its fonts,
 * all shipped in the APK. Everything else — http(s), `data:`, any other `file:` path — is
 * refused, which is what keeps a formula from becoming a way out of the app.
 */
internal fun mathAssetRequestAllowed(url: String?): Boolean {
    val clean = url?.trim() ?: return false
    if (!clean.startsWith(MathAssetPrefix)) return false
    // `file:///android_asset/katex/../secret` must not resolve to anything but katex/.
    return !clean.removePrefix(MathAssetPrefix).contains("..")
}

/** The self-contained math document is an APK asset, so the main request is allowlisted too. */
internal const val MathDocumentUrl = MathAssetPrefix + "index.html"

/**
 * Typesetting call run inside the page. Returns JSON `{ok:true,w,h}` in CSS pixels or `{ok:false}`.
 *
 * `throwOnError` is deliberate: a broken formula must be reported back so the app can show the
 * raw tex, instead of KaTeX painting its own red error text into a bitmap the app then caches.
 */
internal fun mathTypesetScript(tex: String, display: Boolean, color: String, fontSizeCssPx: Float): String {
    return """
        (function(){
          var resources = performance.getEntriesByType('resource').map(function(r) {
            return {name:r.name, duration:r.duration, bytes:r.transferSize};
          });
          var out = document.getElementById('out');
          var fonts = {status:document.fonts.status, size:document.fonts.size};
          if (!window.katex) {
            return JSON.stringify({ok:false, reason:'no-katex', resources:resources, fonts:fonts,
              html:document.documentElement.outerHTML});
          }
          out.style.color = ${jsString(color)};
          out.style.fontSize = ${jsString("${fontSizeCssPx}px")};
          try {
            katex.render(${jsString(tex)}, out, {displayMode: $display, throwOnError: true, strict: false});
          } catch (e) {
            out.textContent = '';
            return JSON.stringify({ok:false, reason: String((e && e.message) || e),
              resources:resources, fonts:fonts});
          }
          var r = out.getBoundingClientRect();
          window.mathFontsReady = false;
          document.fonts.ready.then(function(){ window.mathFontsReady = true; });
          fonts = {status:document.fonts.status, size:document.fonts.size};
          return JSON.stringify({ok:true, w: r.width, h: r.height,
            resources:resources, fonts:fonts, katexVersion:katex.version});
        })()
    """.trimIndent()
}

private const val SettledBoxScript = """
    (function(){
      if (!window.mathFontsReady || document.fonts.status !== 'loaded') return JSON.stringify({ready:false});
      var out = document.getElementById('out');
      var r = out.getBoundingClientRect();
      var baseline = null;
      if (!out.querySelector('.katex-display')) {
        // An empty inline-block has its bottom edge on the surrounding CSS baseline.
        var marker = document.createElement('span');
        marker.style.cssText = 'display:inline-block;width:0;height:0;vertical-align:baseline';
        out.after(marker);
        baseline = marker.getBoundingClientRect().bottom;
        marker.remove();
      }
      return JSON.stringify({ready:true,w:r.width,h:r.height,top:r.top,baseline:baseline,fonts:{status:document.fonts.status,
        size:document.fonts.size,loaded:Array.from(document.fonts).filter(f => f.status === 'loaded').length},
        documentUrl:location.href, scriptUrl:document.scripts[0].src, styleUrl:document.styleSheets[0].href});
    })()
"""

/** A JS string literal, escaped. Formula text reaches JS as data only, never as source. */
internal fun jsString(value: String): String = buildString {
    append('"')
    value.forEach { ch ->
        when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            '\u2028' -> append("\\u2028")
            '\u2029' -> append("\\u2029")
            '<' -> append("\\u003c")
            '>' -> append("\\u003e")
            '&' -> append("\\u0026")
            else -> if (ch.code < 0x20) append("\\u%04x".format(ch.code)) else append(ch)
        }
    }
    append('"')
}

/**
 * The security-relevant settings of the math WebView.
 *
 * JavaScript is the one thing that must be on — KaTeX *is* JavaScript — so every other door is
 * shut instead: no new windows, no file/content access, no DOM storage, no database, no
 * geolocation, no network (`blockNetworkLoads`, doubled by [mathAssetRequestAllowed] in the
 * client). Kept as a function so a Robolectric test can assert the flags on a real WebView.
 */
@SuppressLint("SetJavaScriptEnabled")
internal fun configureMathSettings(settings: WebSettings) {
    settings.apply {
        // The request already includes Android font scaling; a second WebView text zoom
        // enlarges the glyphs independently of the requested size and can clip tall fractions.
        textZoom = 100
        javaScriptEnabled = true
        javaScriptCanOpenWindowsAutomatically = false
        // The KaTeX script, stylesheet and fonts are file:///android_asset resources. Disabling
        // file access prevents all three subresource loads; the URL allowlist below still denies
        // every file outside assets/katex and every network/content URL.
        allowFileAccess = true
        allowFileAccessFromFileURLs = false
        allowUniversalAccessFromFileURLs = false
        allowContentAccess = false
        domStorageEnabled = false
        databaseEnabled = false
        setGeolocationEnabled(false)
        setSupportMultipleWindows(false)
        mediaPlaybackRequiresUserGesture = true
        blockNetworkLoads = true
        blockNetworkImage = true
        loadsImagesAutomatically = false
        cacheMode = WebSettings.LOAD_NO_CACHE
        builtInZoomControls = false
        displayZoomControls = false
        useWideViewPort = false
        loadWithOverviewMode = false
    }
}

/**
 * A WebView that typesets KaTeX from the APK and draws the result into a bitmap.
 *
 * The shape of this class follows from two facts about WebView.
 *
 * *It is a UI-thread object.* Creation, JavaScript, `measure`/`layout`/`draw` all happen on the
 * main thread, which is why [render] never does the work itself: it posts a job and answers
 * [MathLayout.pending], and the Compose layer asks again on the next frame. Blocking the main
 * thread on a page load would deadlock against the very callbacks that complete it.
 *
 * *One page serves every formula.* The KaTeX bundle and its fonts are loaded once; each formula
 * is a `katex.render` call in that page followed by a rasterisation of the measured box. Scroll
 * never touches the WebView, because [CachingMathRenderer] in front of it answers repeats.
 *
 * Everything the page may load is local ([mathAssetRequestAllowed]), and there is no
 * `addJavascriptInterface`: the app talks to the page, the page cannot call back into it.
 */
class WebViewMathRenderer(context: Context) : MathRenderer {

    private val context = context
    private val main = Handler(Looper.getMainLooper())

    private val results = ConcurrentHashMap<String, MathLayout>()
    private val diagnostics = ConcurrentHashMap<String, JSONObject>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    /** Null until the page exists; only touched on the main thread. */
    @Volatile
    private var webView: WebView? = null

    @Volatile
    private var pageReady = false

    @Volatile
    private var destroyed = false

    private val queued = ArrayDeque<MathRequest>()

    // The Activity inserts this once at the root, behind navigation. Only the parent is tiny:
    // Chromium needs a real viewport to lay out and paint, even for an explicit bitmap draw.
    internal val host: FrameLayout by lazy {
        FrameLayout(context).apply {
            clipChildren = true
            alpha = 0f
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            val metrics = resources.displayMetrics
            addView(createPage(), FrameLayout.LayoutParams(metrics.widthPixels, metrics.heightPixels))
        }
    }

    private var active: MathRequest? = null

    override fun render(request: MathRequest): MathLayout {
        val key = request.cacheKey
        results[key]?.let { return it }
        if (destroyed) return failedLayout(request)
        // Asking twice for the same formula must not typeset it twice.
        if (inFlight.add(key)) main.post {
            if (!destroyed) {
                queued.addLast(request)
                drain()
            }
        }
        return pendingLayout(request)
    }

    /** Diagnostics: true once the KaTeX page finished loading. */
    val isPageReady: Boolean get() = pageReady

    /** The last KaTeX payload for a formula, including version, fonts and requested assets. */
    internal fun diagnostics(request: MathRequest): JSONObject? = diagnostics[request.cacheKey]

    fun dispose() {
        if (destroyed) return
        destroyed = true
        main.post {
            webView?.let {
                runCatching { it.stopLoading() }
                runCatching { it.webViewClient = WebViewClient() }
                (it.parent as? ViewGroup)?.removeView(it)
                runCatching { it.destroy() }
            }
            webView = null
            pageReady = false
            results.clear()
            diagnostics.clear()
            queued.clear()
            inFlight.clear()
        }
    }

    /* ------------------------------------------------------------------ main thread */

    private fun createPage(): WebView {
        val view = WebView(context)
        view.isFocusable = false
        view.isClickable = false
        view.settings.offscreenPreRaster = true
        view.setBackgroundColor(Color.TRANSPARENT)
        configureMathSettings(view.settings)
        view.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (mathAssetRequestAllowed(request.url?.toString())) null else blocked()

            // The page never navigates: formulas are text, not links.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.url?.toString() != MathDocumentUrl

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError,
            ) {
                android.util.Log.e("MathRenderer", "asset error ${request.url}: ${error.errorCode} ${error.description}")
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (destroyed || url != MathDocumentUrl) return
                pageReady = true
                drain()
            }
        }
        webView = view
        // A real file document, rather than loadDataWithBaseURL's synthetic data: navigation,
        // means the main document and all relative script/CSS/font requests share the allowlist.
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { main.post { drain() } }
            override fun onViewDetachedFromWindow(v: View) {
                // Retry the whole transaction on reattachment, not a partially painted DOM.
                active?.let { queued.addFirst(it.copy()) }
                active = null
            }
        })
        view.loadUrl(MathDocumentUrl)
        return view
    }

    // All callbacks run on main. A single owner keeps formula B from replacing A's DOM while
    // its fonts are loading or its visual-state callback is waiting for a frame.
    private fun drain() {
        val view = webView ?: return
        if (destroyed || !pageReady || !view.isAttachedToWindow || active != null) return
        val request = queued.removeFirstOrNull() ?: return
        active = request
        val density = view.resources.displayMetrics.density
        val cssSize = (request.fontSizePx / density).coerceAtLeast(1f)
        val c = request.color
        val color = "rgba(${Color.red(c)},${Color.green(c)},${Color.blue(c)},${Color.alpha(c) / 255f})"
        evaluate(view, request, mathTypesetScript(request.tex, request.display, color, cssSize)) { initial ->
            if (!initial.optBoolean("ok")) finish(failedLayout(request, "katex", initial.toString()))
            else measureAfterFonts(view, request, density, initial)
        }
    }

    private fun measureAfterFonts(view: WebView, request: MathRequest, density: Float, initial: JSONObject) {
        // The typeset script forced layout (and thereby font discovery). evaluateJavascript
        // cannot await a Promise; read a synchronous result once document.fonts.ready settles.
        evaluate(view, request, SettledBoxScript) { box ->
            if (!box.optBoolean("ready")) {
                main.postDelayed({
                    if (!destroyed && active === request) measureAfterFonts(view, request, density, initial)
                }, 16)
            } else {
                val width = ceil(box.getDouble("w") * density).toInt()
                val height = ceil(box.getDouble("h") * density).toInt()
                if (width <= 0 || height <= 0) {
                    finish(failedLayout(request, "bbox", box.toString()))
                    return@evaluate
                }
                initial.put("settledBox", box).put("fonts", box.getJSONObject("fonts"))
                diagnostics[request.cacheKey] = initial
                // Keep the page at least viewport-sized, expanding for wide display formulas.
                if (width > view.width || height > view.height) {
                    val params = view.layoutParams
                    params.width = maxOf(params.width, width)
                    params.height = maxOf(params.height, height)
                    view.layoutParams = params
                    view.measure(View.MeasureSpec.makeMeasureSpec(params.width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(params.height, View.MeasureSpec.EXACTLY))
                    view.layout(0, 0, params.width, params.height)
                }
                view.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        if (destroyed || active !== request || !view.isAttachedToWindow) return
                        finish(runCatching {
                            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                            view.draw(Canvas(bitmap))
                            MathLayout(request, width, height, bitmap, inlineBaselinePx =
                                if (request.display) null else (box.getDouble("baseline") * density).toFloat())
                        }.getOrElse { failedLayout(request, "rasterise", it.toString()) })
                    }
                })
            }
        }
    }

    private fun evaluate(view: WebView, request: MathRequest, script: String, consume: (JSONObject) -> Unit) {
        runCatching {
            view.evaluateJavascript(script) { raw ->
                // View.post is attach-dependent. Keep the Handler handoff even for an attached
                // host: a window can be detached between evaluation and delivery.
                main.post {
                    if (destroyed || active !== request) return@post
                    runCatching { consume(JSONObject(JSONTokener(raw).nextValue() as String)) }
                        .onFailure { finish(failedLayout(request, "javascriptResult", it.toString())) }
                }
            }
        }.onFailure { finish(failedLayout(request, "evaluateJavascript", it.toString())) }
    }

    private fun finish(layout: MathLayout) {
        results[layout.key] = layout
        inFlight.remove(layout.key)
        active = null
        drain()
    }

    private fun blocked(): WebResourceResponse = WebResourceResponse(
        "text/plain",
        "utf-8",
        403,
        "Blocked",
        emptyMap(),
        ByteArrayInputStream(ByteArray(0)),
    )
}

/**
 * What the caller shows while a render is in flight: a box of roughly the right size.
 *
 * The estimate only has to reserve a plausible gap for one or two frames — the real size
 * replaces it as soon as the page answers — so it is intentionally crude rather than a second
 * (and worse) typesetter. A pending layout is never cached.
 */
internal fun pendingLayout(request: MathRequest): MathLayout = MathLayout(
    request = request,
    widthPx = estimateWidth(request),
    heightPx = estimateHeight(request),
    pending = true,
)

/** The box a formula falls back to when KaTeX rejects it: the raw tex is drawn there instead. */
internal fun failedLayout(
    request: MathRequest,
    stage: String = "unavailable",
    reason: String = "no typesetting result",
): MathLayout = MathLayout(
    request = request,
    widthPx = estimateWidth(request),
    heightPx = estimateHeight(request),
    failed = true,
    failureStage = stage,
    failureReason = reason,
)

/**
 * Width of the fallback box, measured from what the reader will actually see.
 *
 * The raw tex is longer than its own meaning (`\epsilon_{ij}` is 13 characters for one symbol),
 * so counting the source would reserve a box several times the width of the fallback text and
 * push the surrounding prose sideways. Command names therefore count as one visible character
 * and their braces vanish; monospace at 0.6 em is then a close estimate of the drawn line.
 */
internal fun estimateWidth(request: MathRequest): Int {
    val visible = visibleTexLength(request.tex)
    return ceil(max(request.fontSizePx * 0.6f, visible * request.fontSizePx * 0.6f)).toInt().coerceAtLeast(1)
}

/** Characters a reader sees in the raw tex: commands collapse to one, braces and `$` vanish. */
internal fun visibleTexLength(tex: String): Int {
    var count = 0
    var i = 0
    while (i < tex.length) {
        val ch = tex[i]
        when {
            ch == '\\' -> {
                // `\command` is one visible symbol; a control symbol (`\,`) also counts once.
                i++
                while (i < tex.length && tex[i].isLetter()) i++
                if (i < tex.length && !tex[i].isLetter()) i = maxOf(i + 1, i)
                count++
                continue
            }
            ch == '{' || ch == '}' || ch == '$' -> i++
            else -> {
                count++
                i++
            }
        }
    }
    return count.coerceAtLeast(1)
}

private fun estimateHeight(request: MathRequest): Int =
    ceil(request.fontSizePx * if (request.display) 2.6f else 1.7f).toInt().coerceAtLeast(1)