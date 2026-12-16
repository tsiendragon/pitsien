package com.sam.pidash.ui.markdown

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import java.io.ByteArrayInputStream
import kotlin.coroutines.resume
import kotlin.math.ceil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener

internal const val MermaidAssetPrefix = "file:///android_asset/mermaid/"
internal const val MermaidDocumentUrl = MermaidAssetPrefix + "index.html"

/** The entire dependency set is two files. Exact matches also reject encoded traversal. */
internal fun mermaidAssetRequestAllowed(url: String?): Boolean =
    url == MermaidDocumentUrl || url == MermaidAssetPrefix + "mermaid.min.js"

/** Main-thread host. The empty frame attaches at startup; the first diagram loads the bundle. */
internal class WebViewMermaidRenderer(private val context: Context) {
    val renderer = CachingMermaidRenderer(::render)
    val host = FrameLayout(context).apply {
        clipChildren = true
        alpha = 0f
        isClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
    }
    private var webView: WebView? = null
    private var ready = CompletableDeferred<Boolean>()

    fun dispose() {
        renderer.dispose()
        closePage()
    }

    private fun closePage() {
        val view = webView ?: return
        webView = null
        ready.complete(false)
        host.removeView(view)
        view.destroy()
    }

    private fun createPage(): WebView {
        val view = WebView(context)
        webView = view
        ready = CompletableDeferred()
        view.isFocusable = false
        view.isClickable = false
        view.setBackgroundColor(Color.TRANSPARENT)
        view.settings.offscreenPreRaster = true
        configureMathSettings(view.settings)
        view.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (mermaidAssetRequestAllowed(request.url.toString())) null else WebResourceResponse(
                    "text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)),
                )

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.url.toString() != MermaidDocumentUrl

            override fun onPageFinished(view: WebView, url: String) {
                if (view === webView && url == MermaidDocumentUrl) ready.complete(true)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (view === webView && mermaidAssetRequestAllowed(request.url.toString())) ready.complete(false)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (view === webView) closePage()
                return true
            }
        }
        val metrics = host.resources.displayMetrics
        host.addView(view, FrameLayout.LayoutParams(metrics.widthPixels, metrics.heightPixels))
        view.loadUrl(MermaidDocumentUrl)
        return view
    }

    private suspend fun render(request: MermaidRequest): MermaidLayout {
        // A timed-out promise could still mutate the DOM. Discard that page before the queue
        // advances. Ordinary Mermaid syntax errors (ok:false) leave the page reusable.
        var settled = false
        try {
            return withTimeoutOrNull(8_000) {
                val view = webView ?: createPage()
                check(ready.await())
                while (!view.isAttachedToWindow && view === webView) delay(16)
                check(view === webView)
                val fontPx = request.fontSizePx / request.density
                val script = "startDiagram(${jsString(request.source)},${request.dark},$fontPx,${request.density})"
                var box = view.evaluate(script)
                while (box.optBoolean("pending")) {
                    delay(32)
                    box = view.evaluate("diagramStatus()")
                }
                if (!box.getBoolean("ok")) {
                    settled = true
                    return@withTimeoutOrNull MermaidLayout.Failed
                }
                val width = ceil(box.getDouble("w") * request.density).toInt()
                val height = ceil(box.getDouble("h") * request.density).toInt()
                // Do not trust a script result to determine an unbounded bitmap allocation.
                require(width in 1..4096 && height in 1..4096 && width * height <= 3_010_000)
                val bitmap = capture(view, width, height)
                val painted = withContext(Dispatchers.Default) { bitmap.hasContent() }
                settled = true
                if (painted) MermaidLayout.Ready(bitmap) else MermaidLayout.Failed
            } ?: MermaidLayout.Failed
        } finally {
            if (!settled) closePage()
        }
    }

    // As in WebViewMathRenderer, Android initiates every call and decodes a JSON string.
    private suspend fun WebView.evaluate(script: String): JSONObject {
        check(this === webView)
        val raw = suspendCancellableCoroutine<String?> { continuation ->
            evaluateJavascript(script) { continuation.resume(it) }
        }
        check(this === webView)
        return JSONObject(JSONTokener(raw).nextValue() as String)
    }

    private suspend fun capture(view: WebView, width: Int, height: Int): Bitmap {
        // Only the parent is tiny. Give Chromium a viewport containing the complete SVG.
        val params = view.layoutParams
        params.width = maxOf(host.resources.displayMetrics.widthPixels, width)
        params.height = maxOf(host.resources.displayMetrics.heightPixels, height)
        view.layoutParams = params
        view.measure(
            View.MeasureSpec.makeMeasureSpec(params.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(params.height, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, params.width, params.height)
        suspendCancellableCoroutine<Unit> { continuation ->
            view.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) { continuation.resume(Unit) }
            })
        }
        check(view === webView && view.isAttachedToWindow)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        return bitmap
    }
}

/** A WebView can return a successful draw of only its background. Keep the source instead. */
internal fun Bitmap.hasContent(): Boolean {
    val background = getPixel(0, 0)
    val row = IntArray(width)
    for (y in 0 until height) {
        getPixels(row, 0, width, 0, y, width, 1)
        if (row.any { it != background }) return true
    }
    return false
}
