package com.sam.pidash.ui.markdown

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.WebResourceRequest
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
import kotlin.math.roundToInt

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

/**
 * The document the math WebView loads: KaTeX from the APK, one inline-block target, nothing else.
 *
 * Kept as a function so the "assets only, no storage, no bridge" contract is inspectable in a
 * test instead of living in a comment.
 */
internal fun mathDocument(): String = """
    <!doctype html>
    <html><head><meta charset="utf-8">
    <link rel="stylesheet" href="${MathAssetPrefix}katex.min.css">
    <script src="${MathAssetPrefix}katex.min.js"></script>
    <style>
      html,body{margin:0;padding:0;border:0;background:transparent;overflow:hidden}
      #out{display:inline-block;line-height:1.2}
      #out .katex{white-space:nowrap}
    </style></head>
    <body><span id="out"></span></body></html>
""".trimIndent()

/**
 * Typesetting call run inside the page. Returns JSON `{ok:true,w,h}` in CSS pixels or `{ok:false}`.
 *
 * `throwOnError` is deliberate: a broken formula must be reported back so the app can show the
 * raw tex, instead of KaTeX painting its own red error text into a bitmap the app then caches.
 */
internal fun mathTypesetScript(tex: String, display: Boolean, color: String, fontSizeCssPx: Float): String {
    return """
        (function(){
          var out = document.getElementById('out');
          if (!window.katex) { return JSON.stringify({ok:false, reason:'no-katex'}); }
          out.style.color = ${jsString(color)};
          out.style.fontSize = ${jsString("${fontSizeCssPx}px")};
          try {
            katex.render(${jsString(tex)}, out, {displayMode: $display, throwOnError: true, strict: false});
          } catch (e) {
            out.textContent = '';
            return JSON.stringify({ok:false, reason: String((e && e.message) || e)});
          }
          var r = out.getBoundingClientRect();
          return JSON.stringify({ok:true, w: r.width, h: r.height});
        })()
    """.trimIndent()
}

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
        javaScriptEnabled = true
        javaScriptCanOpenWindowsAutomatically = false
        allowFileAccess = false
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

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    private val results = ConcurrentHashMap<String, MathLayout>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    /** Null until the page exists; only touched on the main thread. */
    @Volatile
    private var webView: WebView? = null

    @Volatile
    private var pageReady = false

    @Volatile
    private var destroyed = false

    private val queued = ArrayDeque<MathRequest>()

    init {
        // Rendering may be asked for from a background thread (a preview pipeline); the WebView
        // still has to be born on the main one.
        main.post { if (!destroyed) createPage() }
    }

    override fun render(request: MathRequest): MathLayout {
        val key = request.cacheKey
        results[key]?.let { return it }
        if (destroyed) return failedLayout(request)
        // Asking twice for the same formula must not typeset it twice.
        if (inFlight.add(key)) main.post { typeset(request) }
        return pendingLayout(request)
    }

    /** Diagnostics: true once the KaTeX page finished loading. */
    val isPageReady: Boolean get() = pageReady

    fun dispose() {
        if (destroyed) return
        destroyed = true
        main.post {
            webView?.let {
                runCatching { it.stopLoading() }
                runCatching { it.webViewClient = WebViewClient() }
                runCatching { it.destroy() }
            }
            webView = null
            pageReady = false
            results.clear()
            queued.clear()
            inFlight.clear()
        }
    }

    /* ------------------------------------------------------------------ main thread */

    private fun createPage() {
        if (destroyed) return
        val view = WebView(appContext)
        view.setBackgroundColor(Color.TRANSPARENT)
        configureMathSettings(view.settings)
        view.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (mathAssetRequestAllowed(request.url?.toString())) null else blocked()

            // The page never navigates: formulas are text, not links.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

            override fun onPageFinished(view: WebView, url: String) {
                if (destroyed) return
                pageReady = true
                // Formulas asked for while the page was still loading now get their answer.
                val waiting = queued.toList()
                queued.clear()
                waiting.forEach { typeset(it) }
            }
        }
        webView = view
        // The base URL is the KaTeX directory itself, so a relative `fonts/…` request in the
        // stylesheet resolves inside the APK and nowhere else.
        view.loadDataWithBaseURL(MathAssetPrefix, mathDocument(), "text/html", "utf-8", null)
    }

    private fun typeset(request: MathRequest) {
        val view = webView
        if (destroyed || view == null) {
            inFlight.remove(request.cacheKey)
            return
        }
        if (!pageReady) {
            // Load not finished: keep the job; the caller keeps seeing `pending` meanwhile.
            if (request !in queued) queued.addLast(request)
            return
        }
        val density = appContext.resources.displayMetrics.density
        // The page is laid out in CSS pixels; the caller asks for device pixels so the formula
        // matches the surrounding text at any density and any font scale.
        val cssSize = (request.fontSizePx / density).coerceAtLeast(1f)
        val color = String.format("#%08X", request.color)
        val script = mathTypesetScript(request.tex, request.display, color, cssSize)
        runCatching {
            view.evaluateJavascript(script) { raw ->
                main.post {
                    inFlight.remove(request.cacheKey)
                    if (!destroyed) results[request.cacheKey] = toLayout(request, raw, density)
                }
            }
        }.onFailure { inFlight.remove(request.cacheKey) }
    }

    /**
     * `evaluateJavascript` hands back the *JS* result: a JSON string whose content is the JSON we
     * asked for. It is decoded with a real JSON reader rather than by trimming quotes, because a
     * formula's tex may contain quotes and backslashes of its own.
     */
    private fun toLayout(request: MathRequest, raw: String?, density: Float): MathLayout {
        val payload = raw ?: return failedLayout(request)
        val inner = runCatching {
            (JSONTokener(payload).nextValue() as? String)?.let { JSONObject(it) }
        }.getOrNull() ?: return failedLayout(request)
        if (!inner.optBoolean("ok", false)) return failedLayout(request)
        val width = inner.optDouble("w", -1.0).takeIf { it > 0.0 }?.toFloat() ?: return failedLayout(request)
        val height = inner.optDouble("h", -1.0).takeIf { it > 0.0 }?.toFloat() ?: return failedLayout(request)
        val widthPx = (width * density).roundToInt().coerceAtLeast(1)
        val heightPx = (height * density).roundToInt().coerceAtLeast(1)
        val bitmap = rasterise(widthPx, heightPx) ?: return failedLayout(request)
        return MathLayout(request, widthPx, heightPx, bitmap)
    }

    /**
     * Rasterise the page at exactly [widthPx] × [heightPx] device pixels.
     *
     * The page was measured in CSS pixels, which are device pixels / density, so laying the
     * WebView out at the device size and drawing it 1:1 reproduces the measurement at full
     * resolution instead of blowing up a low-res screenshot.
     */
    private fun rasterise(widthPx: Int, heightPx: Int): Bitmap? {
        val view = webView ?: return null
        return runCatching {
            val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
            view.measure(
                View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, widthPx, heightPx)
            view.draw(Canvas(bitmap))
            bitmap
        }.getOrNull()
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
internal fun failedLayout(request: MathRequest): MathLayout = MathLayout(
    request = request,
    widthPx = estimateWidth(request),
    heightPx = estimateHeight(request),
    failed = true,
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