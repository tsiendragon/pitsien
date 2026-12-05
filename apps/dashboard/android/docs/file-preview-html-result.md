# Android 文件预览升级（HTML Mock 应用内预览）— 实施结果

## 改动文件

- 新增 `app/src/main/java/com/sam/pidash/ui/live/FilePreviewDialog.kt`
  - `FilePreviewDialog(path, content?, onOpenPath, onOpenUrl, onDismiss)`：全屏只读预览，
    路径（可选中）+ 48dp「关闭」；`content == null` = 读取中，空白内容 = 「（空文件）」。
  - HTML/HTM 增加 `SegmentedTabs` 预览/源码切换（`FilePreviewMode.Preview|Source`）；
    其他格式保持单窗格，无切换。
  - Markdown 仍走 `MarkdownBody`（`FileLinkPath.isMarkdown`），纯文本仍为等宽原文。
  - `HtmlPreviewHost`/`HtmlPreviewPane`：`AndroidView` + `remember(document, fontScale)` 单一 WebView，
    `DisposableEffect` 里 `dispose()`（`stopLoading` / 清 client / `removeView` / `destroy`）。
  - 安全配置 `configureHtmlPreviewSettings`：`javaScriptEnabled=false`、
    `allowFileAccess=false`、`allowContentAccess=false`、`domStorageEnabled=false`、
    `javaScriptCanOpenWindowsAutomatically=false`、`setSupportMultipleWindows(false)`、
    `blockNetworkLoads=true`；**不注册任何 `addJavascriptInterface`**；`textZoom` 跟随字体缩放（80–200 封顶）。
  - `loadDataWithBaseURL(null, …)`：文档无 base URL，相对链接无从解析。
  - `shouldInterceptRequest` → `inlineWebResourceAllowed`：只放行 `data:`/`about:`，
    其余（http(s)、file、content、blob、相对路径）返回 403 空响应。
  - `shouldOverrideUrlLoading`（两签名）→ `webNavigationFor`：`externalUrlAllowed` 通过则交给现有
    `onOpenUrl`（`LiveSessionScreen.openExternalUrl`），其他 scheme/相对链接拒绝并给出提示；
    永远返回 true，预览不会自行导航。
  - 主文档加载完成清除 loading；仅**主框架**错误显示错误文案（`documentFailureMessage`），
    子资源失败（被拦截的外部 CSS/图片）不改变页面状态。
  - 预览态底部明示能力边界：只渲染单个 HTML，内联样式/内联 SVG 可见，脚本与外部 CSS/JS/图片不加载，
    多文件站点/需构建页面请用 WebUI。
- 最小修改 `app/src/main/java/com/sam/pidash/ui/live/LiveSessionScreen.kt`：
  仅把原内联文本预览 Dialog 替换为 `FilePreviewDialog(...)` 调用（-164/+77 行中大部分是他人未提交的在途改动）；
  PDF 仍走 `PdfPreviewDialog`，`LivePreviewState`/`openPathPreview`/`readFile` 未改。
- 新增测试
  - `app/src/test/java/com/sam/pidash/ui/live/FilePreviewDialogTest.kt`（13 项，纯函数）：
    扩展名路由（html/htm/大小写/query/后缀干扰）、预览/源码选项与标签、
    http(s) 放行 / javascript·file·content·intent·data·about·相对·空串拒绝、畸形 URL、
    子资源白名单与拦截、路由回调只触发一次且永不导航、主框架 vs 子资源错误文案。
  - `app/src/test/java/com/sam/pidash/ui/live/FilePreviewDialogWebViewTest.kt`（11 项，Robolectric）：
    真实 WebView 上的安全开关（JS/文件/内容/DOM storage/多窗口/网络）、textZoom 钳制、
    无 JS bridge、`baseUrl == null` 的 loadDataWithBaseURL、dispose 后 `wasDestroyCalled=true`、
    HTML 默认预览 + 源码切换可见性、Markdown/纯文本无切换、加载态与空态。
    不连接任何服务器（内容直接注入）。

未改 voice/repository/offline/ComposerPill 等他人文件，未改版本号，未提交、未发布，未跑 npm test。

## 命令与结果

```
export JAVA_HOME=$JAVA_HOME ANDROID_HOME=$ANDROID_HOME
./gradlew --offline :app:testDebugUnitTest        # BUILD SUCCESSFUL, 706 tests / 0 failures (全量)
./gradlew --offline :app:testDebugUnitTest --tests 'com.sam.pidash.ui.live.FilePreviewDialog*'
  -> FilePreviewDialogTest 13/13, FilePreviewDialogWebViewTest 11/11
./gradlew --offline :app:assembleDebug            # BUILD SUCCESSFUL, app-debug.apk 17.3 MB
```

## 未验证 / 边界

- 真机 WebView 渲染效果（内联 CSS/SVG 实际显示、字体缩放、深色模式下白底页面观感）、
  TalkBack 对 WebView/切换控件的朗读、真实 Mock 页面加载耗时：均需真机验收。
- 首版明确不保证：外部 CSS/JS/字体/图片、多文件站点、React/Vite 构建产物（需单文件 HTML）。
- 未加截图基线（Roborazzi record 未跑）；未改动 UI 契约文档。