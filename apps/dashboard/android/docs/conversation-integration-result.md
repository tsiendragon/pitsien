# 连续对话、工作摘要与文件预览整合结果

日期：2026-12-05。本文只记录工作区验收，不表示已提交或发布。

## 已实现

- 会话正文只有连续对话：移除“活动 / 完整”切换、旧活动卡和完整记录列表；工具摘要继续下钻到步骤和完整参数/输出。
- 顶部不再常驻“主 Agent / 后台状态未知”：主 Agent 进度与真实后台命令状态进入对话末尾；无后台记录不占空间，stale 明示“上次同步”。
- 工具摘要是一行：状态 glyph、`N 步` 辅助信息、真实 description 或保守的工具/参数简介，以及必要的失败/运行状态。点击打开步骤列表。
- 长回复：预览下方有“展开全文（N 行）”，大弹层展示完整 `MarkdownBody`，支持滚动、复制、链接、引用和批注；流式更新保持弹层打开。
- 子 Agent / 工作流：对话摘要与只读弹层来自真实 Workbench 状态；阶段、任务计数、完成记录与可获得的正文如实显示，无正文时明确说明接口未提供。
- 文件预览：HTML/HTM、Markdown、PDF、文本复用统一入口；HTML 默认 JS/file/content/DOM storage/bridge 关闭，外部 http(s) 链接交浏览器，其他 scheme 拒绝；WebView dispose 已测试。
- 工具步骤详情中的明确文件路径与 http(s) 链接可进入预览；普通日志不产生伪链接。

## 验证

环境：`JAVA_HOME=$JAVA_HOME`，`ANDROID_HOME=$ANDROID_HOME`。

```
apps/dashboard/android/gradlew -p apps/dashboard/android --offline \
  :app:testDebugUnitTest :app:assembleDebug
```

- 最新全量 `:app:testDebugUnitTest`：95 个 suite，772 tests / 0 failures / 0 errors / 0 skipped。
- `assembleDebug`：BUILD SUCCESSFUL。
- 长回复链接测试通过 Compose `GetTextLayoutResult` 定位真实链接字形；同时验证普通文字不触发链接。没有为测试添加生产接口。
- 截图：`app/src/test/screenshots/conversation-timeline*.png`、`conversation-message-*.png`、`work-summary-sheet*.png`、`conversation-tail-*.png`。
- 文件预览独立安全复核：`/tmp/pi-review/file-preview-review.md`，无阻塞问题。
- 步骤文件链接结果：`/tmp/pi-step-links-result.md`。

## 边界与真机待验

- 子代理完成通知的 `display:false` 不保证进入 Live entries；只有真实 content/result 可获得时才显示正文，不能承诺通用完整输出。
- ModalBottomSheet 独立窗口不会继承测试中外层 `LocalDensity` 的 fontScale；子代理弹层的 200% 截图不能作为真实系统大字体验收。长回复/工具行已有对应 Robolectric 覆盖，但仍需真机复核。
- HTML 首版是受控单文件预览，不保证外部 CSS/JS/图片和完整 React/Vite 工程直接运行。
- 真机需验收：连续滚动、长回复全文与返回、工具下钻、后台动态、子代理弹层、WebView 实际渲染与链接、PDF、IME、TalkBack、系统字体、旋转/后台恢复。

## 产物

- `app/build/outputs/apk/debug/app-debug.apk`
- 最终整合构建 SHA-256：`8c1a80be4160485382e5974d8a8333db3e5e583f51038b6350edf2d76d941b6f`。
- 子代理结果区使用“结果记录”，失败项使用错误 glyph 和“失败”文字，不再显示对勾。

未提交、未改版本、未发布。
