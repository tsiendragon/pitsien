# Android 富可视化正文：实施计划

目标（用户已确认全部支持）：
1. 工具/文件图标化
2. Markdown 图片 + 附件
3. Mermaid 流程图（离屏 WebView + 离线资源 + 回退）
4. Diff 卡片（edit/patch 工具结果）
5. Markdown 任务清单 `- [x]`

## 原则
- 渲染/解析不阻塞主线程；重活带缓存，避免 LazyColumn 滚动掉帧。
- 任何渲染失败回退源码块，不丢内容。
- WebView 继续禁用网络加载（沿用 `WebViewMathRenderer` 的补丁设置），离线资源打包在 assets。
- 图标优先用 Compose `material-icons-extended`（先确认依赖可用）或本地矢量 drawable。
- 每项都有可运行断言测试（Robolectric/纯 Kotlin）。

## 任务分解与文件边界

### T1 工具与文件图标（独立）
- 新增 `ui/common/ToolIcons.kt`（工具名→ImageVector 映射 + 文件扩展名→图标/色）
- 修改 `ui/live/NativeTranscriptCards.kt` 的 `NativeStepCard` / `NativeStepGroup`/`NativeStepCard` 行首图标
- 修改 `ui/live/ConversationTimeline.kt` 的 `ConversationToolSummary` 代表图标
- 测试：`test/java/com/sam/pidash/ToolIconTest.kt`

### T2 Markdown 图片 + 附件（先做，改解析模型）
- `ui/markdown/MarkdownParser.kt` 新增 `MdBlock.Image(alt, url)` 与 inline `MdInline.Image`
- `ui/markdown/MarkdownBody.kt` 渲染：本地路径经回调/文件读取；远程图默认占位点击加载；点开全屏（复用 `ImageViewerDialog`）
- `TranscriptPreview.kt`：图片块计入省略/不切半
- 测试：`test/java/com/sam/pidash/MarkdownImageTest.kt`

### T3 Mermaid 流程图（依赖 T2 的解析改动；可复刻 MathRenderer 架构）
- 新增 `ui/markdown/MermaidRenderer.kt`、`MermaidView.kt`、`WebViewMermaidRenderer.kt`
- assets 打包离线 `mermaid.min.js`（通过本地 npm 缓存的 `mermaid` 包或已安装资源；严禁联网）
- `MarkdownParser.kt` 识别 `mermaid` 围栏（不改 T2 的 Image 类型，仅消费 Code 块）
- `MarkdownBody.kt` 的 `MdBlock.Code` 分支：language == "mermaid" 走 `MermaidView`，失败/加载中回退代码块
- 测试：`test/java/com/sam/pidash/ui/markdown/MermaidRendererTest.kt`

### T4 Diff 卡片
- 新增 `ui/live/DiffView.kt`：统一 diff 行解析（+/-/上下文按颜色样式）与 `+N -M` 摘要
- 在 `NativeTranscriptCards.kt` 的 `NativeStepCard` 展开输出、`ActivityDetail`/`StepListSheet` 中，识别 `toolName` 为 edit/patch 的输出并渲染 DiffView（否则原 Markdown）
- `ConversationTimeline.kt` 工具摘要行可显示 `+N -M`（如易做）
- 测试：`test/java/com/sam/pidash/DiffViewTest.kt`

### T5 Markdown 任务清单
- `ui/markdown/MarkdownParser.kt` 的 `MdBlock.Bullets.Item` 增加 `checked: Boolean?`
- `MarkdownBody.kt` 渲染复选框行（`Role.Checkbox` 语义，非交互或只读）
- 测试：`test/java/com/sam/pidash/MarkdownTaskListTest.kt`

## 依赖顺序
- T1、T2、T4、T5 可并行启动（T5 与 T2 都改 `MarkdownParser.kt`，有冲突风险 → T5 等 T2 完成后再启动，或由同一个子代理顺序做 T2→T5）。
- T3 依赖 T2 修改完成后的 `MarkdownParser.kt`（实际 T3 只消费 `Code` 块，但避免同文件并发写冲突，T3 在 T2 后启动）。

## 集成验收（主 agent）
- 全量 `:app:testDebugUnitTest` 0 failures / 0 skipped
- `:app:assembleDebug` 成功
- 复核 diff 没有触碰无关会话文件；更新 `releases/` 待发布说明（待用户要求发布时）。

## 已知事实（勘察）
- 现有 renderer：纯 Compose，`MdBlock`  sealed interface 含 Heading/Paragraph/Code/Bullets/Quote/Table/Rule/MathBlock。
- KaTeX 离线资产已在 `app/src/main/assets/katex`；公式用离屏 `WebViewMathRenderer` + 缓存。
- 依赖：Compose BOM、Material3、OkHttp、kotlinx.serialization；测试 Robolectric + Roborazzi。
- 构建需 `JAVA_HOME=/home/tsien/devtools/jdk-17 ANDROID_HOME=/home/tsien/Android/Sdk`，`--offline`。
