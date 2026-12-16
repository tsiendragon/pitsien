# Android 会话页视觉精致化计划（对标 ChatGPT 手机端）

用户反馈：我们的会话页仍显粗糙，ChatGPT 页面更精致。从用户视角提升美观精致度。

## 差距诊断（对照 ChatGPT 截图 + 我们当前渲染基线）

| 方面 | ChatGPT | 我们当前 | 改法 |
| --- | --- | --- | --- |
| 正文行距/字距 | 15-16sp，行高约 1.5，段距分明 | body 15/22，段间距只有 8dp，标题与段之间同样 8dp | body 行高 15/24，块间距按块类型给（标题上 16、段间 12、列表 4）；标题 scale 提高且上留白更大 |
| 表格 | 只画水平细线、无灰底表头、无竖线、行高宽松 | 灰底表头 + 所有列竖分隔线 + 紧行 | 去掉表头灰底与所有竖线；表头文字 semiBold + 底部 1dp 分隔线；行间 hairline；单元格垂直 padding 10dp |
| 思考状态 | 一行灰色小字“思考了 5m 30s ›” | 单行独立 🤔 emoji 大字（甚至 48dp 行高） | 用 11-12sp 小号 “思考 N 次” 或 “思考” + 小图标，颜色 onSurfaceVariant；emoji 保留在无需被替换的数据层，但 UI 统一用一个轻量的行内 chip（保留 contentDescription “思考 N 次”） |
| 工具步骤行 | 低对比细行，无大块底 | 48dp 灰底圆角块 + 灰底图标 | 保持 48dp 触控但视觉减重：去掉整行灰底（或降到 Tint 0.04 太难定义则用透明 + 仅左侧细线/小图标）；摘要行用更轻的 tint 与更紧凑的 text |
| 用户气泡 | 浅灰蓝、圆角、无菜单嵌在气泡内 | 浅蓝 primaryContainer 气泡内嵌 ⋮ | 已移 ⋮ 到下面；气泡 padding 调整对称、圆角略收；文字颜色层级 |
| 代码块 | 无外框感、轻背景、等宽 13 | 灰底 0.45、圆角 14、头部灰字 | 代码背景降到 Tints.Tint(0.10) 并加 1dp hairline outline；内边距 12；头部“kotlin · 3 行 / 复制”用 caption |
| 输入栏 | 白底胶囊、轻阴影/细边 | surfaceVariant 灰底 | 改 surface + outline hairline，focus 时边框变 primary；占位文字 onSurfaceVariant |
| 段落/引用/分隔 | 引用左侧仅 2dp 细线、文字降级 | 引用有 primary 边线、背景无 | 保持，但右/上留白增加 |

## 原则
- 全部通过 theme token（Tints/Spacing/PiType/Radii）实现，不引入颜色字面量（DesignTokenGuardTest 会拦截 theme 包外的 Color(0x...)）。
- 不改信息结构、不改测试断言的语义标签（contentDescription 等）、不删功能。
- 保留 48dp 触控目标。
- 改完后重录受影响截图基线并人工检查新图。

## 分工
### A（Markdown 正文/表格/代码）
文件：`ui/markdown/MarkdownBody.kt`、`ui/theme/Tokens.kt`（如调 PiType.body 行高）、`ui/markdown/MathView.kt`（如需对齐留白）、`TranscriptPreview.kt`（仅若预览块边界受影响），测试：`ui/markdown/MarkdownTableTest.kt`（如断言了表头背景/竖线需要改）、新增 `ui/markdown/MarkdownVisualStyleTest.kt`。

### B（会话时间线/工具行/思考/输入栏）
文件：`ui/live/NativeTranscriptCards.kt`、`ui/live/ConversationTimeline.kt`、`ui/live/ComposerPill.kt`、`ui/live/NativeActivityCard.kt`（若思考显示）、`ui/live/StepListSheet.kt`（若工具行样式复用），测试新增 `ConversationVisualStyleTest.kt` 并按需更新 `ToolIconTest`/`ActivityCardStyleTest`（若断言 🤔 文本）。

## 验收
- `:app:testDebugUnitTest` 相关套件全绿（0 failures / 0 skipped）。
- 重录受影响 roborazzi 截图，检查前后差异合理。
- 不改 release 文件、不提交，等主 agent 汇总后决定是否发新版。
