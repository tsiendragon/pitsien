# 会话工具详情 Mock 计划

目标：基于 Claude Code 截图，验证「正文结论 → 工具摘要 → 底部弹层列表 → 命令详情」三级阅读体验，不改生产会话，不连接服务器。

## 双重审查后的基线决定

**采用交互结构，不照搬 Mock 数据或弹层实现。** 两份审查分别见 `session-detail-mock-review-b.md` 与 `/tmp/session-detail-mock-review-a.md`。

### 正式实现可做

- 正文只保留回复与轻量工具摘要，点击后查看步骤列表，再进入单项详情。
- 步骤行使用真实 `LiveTimelineItem.toolName`、`toolArgumentPreview` 和 `done/running/error/unknown` 状态。
- 摘要数量从现有 `TraceBlock.states` 等真实投影派生；不硬编码步骤数。
- 详情沿用生产 `StepDetailDialog` 内容，不新增第四套漂移的详情实现；说明/命令从 `toolArgs` 读取，输出用 `item.text`。
- 支持 `toolArgsOmitted/toolOutputOmitted/imagesOmitted`：未加载、加载中、加载失败，以及已有「加载完整记录」入口。
- 列表使用有容量上限的 `LazyColumn`，长列表可滚动，返回列表保留滚动位置；系统返回与内容返回都逐层返回。
- 失败用可读文字表达，输出正文维持正常前景色；失败行可单独强调。触控目标至少 48dp，补大字体与 TalkBack 语义。
- 输出展示遵循生产 65536 字符上限；复制保留完整原文。

### 暂不做（当前协议没有真实数据）

- 前台命令的每步耗时和退出码：不显示。后台命令已有真实 `elapsedSeconds/exitCode`，继续在后台命令面板展示。
- 子代理消息正文、消息条数与耗时：当前只有 label/status/workflowId；保持现有只读工作流清单，完整消息另待接口能力。
- 「重新运行」：没有重跑接口，正式页面删除该操作；只提供真实复制。
- 固定仓库/分支、固定总耗时、固定「运行中」等演示状态：生产一律从 summary 派生并允许缺失降级。

### 接入方式

1. 先将 Mock 的列表滚动、返回层级、失败可读性、大字体和长输出问题修正，保证原型自身不误导。
2. 正式接入只抽交互和视觉，不把 `MockCommandStep` 带进生产；优先复用现有完整视图与详情组件。
3. 保留生产 Dialog 或单独验证 BottomSheet 的真实会话/IME/系统返回行为，不为了相似截图强制换载体。
4. Mock 移至 debug/test sourceSet，避免进入 release APK；不接 `AppNav`。
5. 验收包含 20+ 步滚动、返回位置、compact omitted、大字体、48dp、长输出和真实三态；真机手势单独验收。

## Mock 当前范围与验收

- 独立 Compose 页面与专用 Roborazzi 测试，全部虚构示例，无网络、无命令执行。
- 正文、命令列表、命令详情、子代理消息四张主截图位于 `app/src/test/screenshots/`，另有长列表、长日志和大字体截图。
- 已修正双审指出的 Mock 阻断：列表可滚动且返回保留位置、逐层返回、日志正常前景色、文字失败标签、48dp 主要操作、用户提问可展开、复制反馈独立、长输出展示截断但复制全文。
- `SessionDetailMockScreenshotTest` 共 **8 项通过**，record 与 verify 均成功；结果在 `app/build/test-results/testDebugUnitTest/TEST-com.sam.pidash.SessionDetailMockScreenshotTest.xml`。
- 本结论批准的是**修正后的交互基线**，不是把虚构字段或 Mock 源码直接复制进生产。
- 真机手势/动画与 TalkBack 实际播报尚未验收；正式接入仍需按上述真实数据约束实施和复核。
