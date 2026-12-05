# Live 会话连续对话布局实施计划

目标：默认「活动」视图从逐轮活动卡改为参考 Claude Code App 的连续对话流；保留 PiDash 已验证的步骤下钻和消息能力。

## 页面结构

1. 顶栏保持当前返回、标题、仓库/项目副行、活动/完整切换与菜单；状态继续来自真实 summary，不伪造。
2. 默认活动视图改为按记录顺序排列：用户消息为轻量右/左侧气泡（以现有 compactUser 为准）；助手正文为无卡片 Markdown；连续工具调用为一条灰色摘要入口。
3. 工具摘要显示真实 N 步、失败/进行中/未确认计数和首个相关工具摘要；点击复用 `StepListSheet` 与 `StepDetailDialog`。
4. 思考不计入正文，仅按已有思考徽标/完整记录查看；引用/批注追问仍显示在对话顺序中，不隐藏。
5. 长回复沿用现有预览/展开；消息菜单保留复制、引用、批注和可用的真实分叉。运行状态仍由 composer 上方的现有状态行表达。
6. 「完整」视图、「本轮记录」入口暂保留现有详细展示，作为排查模式的回退。

## 实现与边界

- 新增独立 `ConversationTimeline` 展示组件和纯 Kotlin 分组（如现有分组可复用则不重复）；只消费 `projectLiveTimeline` 的真实 `LiveTimelineItem`，不使用 Mock 数据。
- `LiveSessionScreen` 活动分支改为该组件；现有审批、附件、输入、后台、目标等不动。
- 复用 `NativeMessageCard(compactUser/compactAssistant)`、`toolArgumentPreview`、`StepListSheet`，不复制详情实现。
- 不实现子代理正文弹层、前台耗时/退出码或重跑，协议仍无来源。
- 不改后端、不处理其他会话的 voice/repository/offline 文件。

## 验收

- 新组件测试：用户/助手/连续工具顺序，多个工具组不串轮次，长回复展开，消息操作可用。
- 工具摘要 → 步骤列表 → 详情 → 返回保留位置；compact 加载/错误、大字体、暗色、宽屏截图。
- LiveSessionScreen 相关投影/滚动测试；Android 单元测试与 assembleDebug。
- 真机验收：对话阅读、滚动跟随、键盘/IME、返回/手势、TalkBack 实播。
- 发布需独立新版本，只有用户再次明确要求才提交/tag/上传。
