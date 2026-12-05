# Android 5.94 (build 125)

## App 内改动

- 会话页只剩一条连续对话：移除「活动 / 完整」切换、分段标签、活动卡列表和活动详情弹层。
  用户气泡、无卡片回复、每次工具运行的灰色摘要行按真实到达顺序排列，点摘要行下钻到步骤与
  完整参数/输出。工具摘要压成单行：状态 glyph、`N 步`、真实 description（无则保守的
  工具/参数简介）与必要的失败/运行状态。
- 对话末尾追加一个条目：Agent 自己的状态行、真实后台命令卡（无记录时不占位，非实时快照
  明示「上次同步」）与 proof-job 入口。子 Agent/工作流是固定在正文上方的一行，点开是只读
  摘要弹层，阶段、任务计数、completion 记录与可获得的正文都来自真实 Workbench 状态；
  接口未提供输出正文时明确写出「接口未提供输出正文」，不编造内容。
- 长回复不再原地撑高：预览下方的「展开全文（N 行）」打开大弹层，展示完整 Markdown，可滚动、
  复制、跟随链接、引用和批注；流式更新时弹层保持打开，向上补历史不重置已打开的层。
- 文件预览统一入口：HTML/HTM、Markdown、PDF、文本共用 `FilePreviewDialog`；HTML 默认关闭
  JS、file/content/DOM storage 访问和 JS bridge，外部 http(s) 链接交浏览器，其他 scheme
  拒绝，WebView 释放已测。步骤详情里明确的文件路径与 http(s) 链接可直接进入预览，普通日志
  不产生伪链接。
- 保留 5.93 的会话可靠性与 5.92 的语音保字行为：行 key 稳定、打开的分组跟随流式更新、
  订阅按页面引用计数、已识别文字在停止/失败/断线后不丢。

## 不包含 / 部署边界

- 子 Agent 弹层正文只来自 Workbench 实际提供的 completion 记录；接口未给出输出正文时只显示
  「接口未提供输出正文」，不补写、不推断。
- HTML 预览只覆盖单文件 HTML：外部 CSS/JS/字体/图片、多文件站点与 React/Vite 等需构建的产物
  不支持（构建后需为单文件 HTML），预览内 JS 默认关闭。
- 未做真机安装、设备端渲染与加载耗时、TalkBack 实际播报验收；本版本仍是使用既有固定 Debug
  证书签名的预发布 APK。

## 验证

- `./gradlew :app:testDebugUnitTest --offline`：772 个单元测试通过，0 失败、0 错误、0 跳过。
- `./gradlew :app:assembleDebug --offline`（JDK 17、本机 Android SDK）。
- 截图由 `-Proborazzi.test.record=true` 重新录制，`verifyRoborazziDebug` 对
  `ConversationTimelineTest`、`WorkSummarySheetTest`、`StepListSheetTest` 复核通过。
- `python3 apps/dashboard/android/publish.py` 默认 dry-run，核验提交状态、版本、包名、固定证书、
  测试证据、产物时间与 SHA-256。
- 测试数量与产物摘要见同版本 `build-info.json`；`phoneEndToEndVerified` 为 `false`。