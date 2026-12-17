package com.sam.pidash.ui.live

import android.annotation.SuppressLint
import android.content.Context
import android.view.ViewGroup
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sam.pidash.data.remote.externalUrlAllowed
import com.sam.pidash.domain.model.FileLinkPath
import com.sam.pidash.ui.common.SegmentedTabs
import com.sam.pidash.ui.markdown.MarkdownBody
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Spacing
import java.io.ByteArrayInputStream

/**
 * Full-screen read-only file preview shared by every text format the app can show.
 *
 * PDF (rendered pages) and Markdown/plain text keep their previous rendering. HTML/HTM gains an
 * in-app WebView pane plus a source pane, because a Mock page is mostly useless as escaped source.
 * The HTML pane is deliberately a viewer, not a browser: scripts, file access, content access,
 * DOM storage and every network request are off, no JavaScript bridge is registered, and links
 * leave through the app's existing external-URL check. Only one self-contained HTML document is
 * supported — inline `<style>` and inline SVG render, external CSS/JS/images do not.
 */
@Composable
internal fun FilePreviewDialog(
    path: String,
    content: String?,
    onOpenPath: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onDownload: () -> Unit,
    onDismiss: () -> Unit,
) {
    val html = isHtmlPreviewPath(path)
    var mode by remember(path) { mutableStateOf(defaultPreviewMode(path)) }
    var linkNotice by remember(path) { mutableStateOf<String?>(null) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SelectionContainer { Text(path, Modifier.weight(1f), style = PiType.action, maxLines = 2) }
                    TextButton(onClick = onDownload) { Text("下载") }
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
                if (html) {
                    SegmentedTabs(
                        options = previewModesFor(path).map { it.id to it.label },
                        selected = mode.id,
                        onSelect = { id -> mode = previewModesFor(path).first { it.id == id } },
                    )
                }
                linkNotice?.let { message ->
                    Text(
                        message,
                        style = PiType.footnote,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.xs, vertical = 2.dp),
                    )
                }
                HorizontalDivider()
                when {
                    content == null -> LoadingPane(Modifier.weight(1f))
                    content.isBlank() -> EmptyPreviewPane(Modifier.weight(1f))
                    html && mode == FilePreviewMode.Preview -> HtmlPreviewPane(
                        document = content,
                        modifier = Modifier.weight(1f),
                        onOpenUrl = onOpenUrl,
                        onNotice = { linkNotice = it },
                    )
                    else -> SourcePane(path, content, onOpenPath, onOpenUrl, Modifier.weight(1f))
                }
                if (html && mode == FilePreviewMode.Preview && !content.isNullOrBlank()) {
                    Text(
                        "只渲染这一个 HTML 文件：内联样式与内联 SVG 可见；脚本、外部 CSS/JS/图片不会加载，相对链接也不会打开。" +
                            "多文件站点或需要构建的页面请使用 WebUI。",
                        style = PiType.caption,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.xs, vertical = Spacing.xs),
                    )
                }
            }
        }
    }
}

/** Preview/source switch of the HTML pane; every other format has one pane only. */
internal enum class FilePreviewMode(val id: String, val label: String) {
    Preview("preview", "预览"),
    Source("source", "源码"),
}

/** `.html`/`.htm` (case-insensitive, ignoring a `?query`/`#fragment` suffix) get the WebView pane. */
internal fun isHtmlPreviewPath(path: String): Boolean {
    val extension = path.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase()
    return extension == "html" || extension == "htm"
}

internal fun previewModesFor(path: String): List<FilePreviewMode> =
    if (isHtmlPreviewPath(path)) listOf(FilePreviewMode.Preview, FilePreviewMode.Source)
    else listOf(FilePreviewMode.Source)

internal fun defaultPreviewMode(path: String): FilePreviewMode =
    if (isHtmlPreviewPath(path)) FilePreviewMode.Preview else FilePreviewMode.Source

internal sealed interface WebNavigation {
    /** Handed to the app's existing http(s)-only launcher. */
    data class External(val url: String) : WebNavigation
    /** `javascript:`, `file:`, `content:`, `intent:`, `data:`, relative and malformed links. */
    data object Blocked : WebNavigation
}

/** The preview never navigates by itself; only plain web links escape, through the caller. */
internal fun webNavigationFor(url: String): WebNavigation =
    if (externalUrlAllowed(url)) WebNavigation.External(url) else WebNavigation.Blocked

/**
 * `shouldInterceptRequest` gate: inline documents are served from the page itself (`data:`),
 * everything else — http(s), file, content, blob — is refused before it touches disk or network.
 * `about:` is the document's own placeholder URL and never means a fetch of its own.
 */
internal fun inlineWebResourceAllowed(url: String): Boolean {
    val lower = url.trim().lowercase()
    return lower.startsWith("data:") || lower.startsWith("about:")
}

/**
 * Applies the read-only viewer settings. Kept as a function so a Robolectric test can assert the
 * security-relevant flags instead of trusting a comment.
 */
@SuppressLint("SetJavaScriptEnabled")
internal fun configureHtmlPreviewSettings(webView: WebView, fontScale: Float = 1f) {
    webView.settings.apply {
        javaScriptEnabled = false
        javaScriptCanOpenWindowsAutomatically = false
        allowFileAccess = false
        allowContentAccess = false
        domStorageEnabled = false
        setSupportMultipleWindows(false)
        // Belt and braces with shouldInterceptRequest: nothing may leave the preview either way.
        blockNetworkLoads = true
        loadsImagesAutomatically = true // inline `data:` images only; external ones are intercepted
        builtInZoomControls = false
        displayZoomControls = false
        useWideViewPort = true
        // A mock page explains itself at its own size; only the user's font scale is honoured.
        textZoom = (100 * fontScale.coerceIn(0.8f, 2f)).toInt()
    }
}

internal class HtmlPreviewCallbacks(
    val onOpenUrl: (String) -> Unit,
    val onNotice: (String) -> Unit,
    val onFinished: () -> Unit = {},
    val onFailed: (String) -> Unit = {},
)

/** Installs the client; no JavaScript bridge is ever added, and navigation never leaves the dialog. */
internal fun installHtmlPreviewClient(webView: WebView, callbacks: HtmlPreviewCallbacks) {
    webView.webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            routeWebNavigation(request.url.toString(), callbacks)

        override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
            routeWebNavigation(url, callbacks)

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
            if (inlineWebResourceAllowed(request.url.toString())) null else blockedWebResourceResponse()

        override fun onPageFinished(view: WebView, url: String) {
            callbacks.onFinished()
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            // Subresource failures are expected (external CSS/images are blocked); only the
            // document itself failing means the preview could not render.
            documentFailureMessage(request.isForMainFrame, error.description?.toString())?.let(callbacks.onFailed)
        }

        override fun onReceivedError(view: WebView, errorCode: Int, description: String?, failingUrl: String?) {
            if (failingUrl != null && failingUrl != view.url) return
            documentFailureMessage(true, description)?.let(callbacks.onFailed)
        }
    }
}

/**
 * A main-frame error means the preview itself could not render; a subresource error (an external
 * stylesheet or image the preview refuses anyway) must not turn the page into an error screen.
 */
internal fun documentFailureMessage(forMainFrame: Boolean, description: String?): String? {
    if (!forMainFrame) return null
    val detail = description?.trim()?.takeIf { it.isNotEmpty() } ?: return "无法渲染此 HTML"
    return "无法渲染此 HTML：$detail"
}

internal fun routeWebNavigation(url: String, callbacks: HtmlPreviewCallbacks): Boolean {
    when (val navigation = webNavigationFor(url)) {
        is WebNavigation.External -> {
            callbacks.onOpenUrl(navigation.url)
            callbacks.onNotice("已交给浏览器打开：${navigation.url.take(120)}")
        }
        WebNavigation.Blocked -> callbacks.onNotice("仅支持 http(s) 链接；javascript:、file:、相对链接等都不会打开。")
    }
    // The preview never navigates away from the fetched document.
    return true
}

private fun blockedWebResourceResponse(): WebResourceResponse = WebResourceResponse(
    "text/plain",
    "utf-8",
    403,
    "Blocked",
    emptyMap(),
    ByteArrayInputStream(ByteArray(0)),
)

/**
 * Owns exactly one WebView and its document; the composition that built it must call [dispose].
 * `loadDataWithBaseURL(null, …)` keeps the document on an opaque base URL so no relative or
 * absolute request can be resolved against the backend origin.
 */
internal class HtmlPreviewHost(
    context: Context,
    document: String,
    fontScale: Float,
    callbacks: HtmlPreviewCallbacks,
) {
    val view: WebView = WebView(context)

    init {
        // HTML authors assume a light canvas; a dark dialog behind black text is unreadable.
        view.setBackgroundColor(android.graphics.Color.WHITE)
        configureHtmlPreviewSettings(view, fontScale)
        installHtmlPreviewClient(view, callbacks)
        view.loadDataWithBaseURL(null, document, "text/html", "utf-8", null)
    }

    fun dispose() {
        runCatching { view.stopLoading() }
        runCatching { view.webViewClient = WebViewClient() }
        (view.parent as? ViewGroup)?.removeView(view)
        runCatching { view.destroy() }
    }
}

@Composable
private fun HtmlPreviewPane(
    document: String,
    modifier: Modifier = Modifier,
    onOpenUrl: (String) -> Unit,
    onNotice: (String) -> Unit,
) {
    val context = LocalContext.current
    val fontScale = LocalDensity.current.fontScale
    val latestOpenUrl by rememberUpdatedState(onOpenUrl)
    val latestNotice by rememberUpdatedState(onNotice)
    // Reset together with the host: a new document (or font scale) starts its own load.
    var loading by remember(document, fontScale) { mutableStateOf(true) }
    var error by remember(document, fontScale) { mutableStateOf<String?>(null) }
    val host = remember(document, fontScale) {
        HtmlPreviewHost(
            context = context,
            document = document,
            fontScale = fontScale,
            callbacks = HtmlPreviewCallbacks(
                onOpenUrl = { latestOpenUrl(it) },
                onNotice = { latestNotice(it) },
                onFinished = { loading = false },
                onFailed = { reason ->
                    loading = false
                    error = reason
                },
            ),
        )
    }
    // A WebView is a heavyweight native view: destroy it when the pane or the path goes away.
    DisposableEffect(host) { onDispose { host.dispose() } }
    Column(modifier.fillMaxWidth()) {
        if (loading) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = Spacing.sm))
        }
        error?.let { message ->
            Text(
                message,
                style = PiType.footnote,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.sm, vertical = 4.dp),
            )
        }
        AndroidView(factory = { host.view }, modifier = Modifier.fillMaxWidth().weight(1f))
    }
}

@Composable
private fun LoadingPane(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(Modifier.padding(Spacing.sm), strokeWidth = 2.dp)
            Text("读取中…", style = PiType.footnote)
        }
    }
}

@Composable
private fun EmptyPreviewPane(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Text("（空文件）", style = PiType.footnote, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Markdown keeps its renderer; everything else is shown verbatim, without markdown guessing. */
@Composable
private fun SourcePane(
    path: String,
    content: String,
    onOpenPath: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberScrollState()
    SelectionContainer {
        if (FileLinkPath.isMarkdown(path)) {
            Column(modifier.fillMaxWidth().verticalScroll(scroll)) {
                MarkdownBody(content, onOpenPath = onOpenPath, onOpenUrl = onOpenUrl)
            }
        } else {
            Box(modifier.fillMaxWidth().verticalScroll(scroll)) {
                Text(
                    content,
                    style = PiType.subhead.copy(
                        fontFamily = PiType.codeFamily,
                        fontFeatureSettings = PiType.codeFeatureSettings,
                    ),
                )
            }
        }
    }
}
