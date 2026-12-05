# 会话工具详情生产接入计划

基线：`session-detail-mock-plan.md`。只采用三级阅读结构，不复制 Mock 数据或虚构字段。

## 本次范围

1. 新增 `ui/live/StepListSheet.kt`：真实 `LiveTimelineItem` 步骤列表，工具名/参数预览/真实状态；无耗时、退出码或重跑。
2. 默认活动卡 `NativeActivityCard` 的「执行步骤」点击后打开步骤弹层，不再把长步骤直接内联展开。
3. 单项点击复用 `StepDetailDialog`；弹层内提供未加载/加载中/加载失败和「加载完整记录」。
4. 步骤弹层支持长列表滚动、稳定 key、状态语义、48dp 操作和大字体；详情关闭后回到列表。
5. 保留「本轮记录」全屏 Dialog、完整记录页内联展开和现有复制功能，避免第四套详情实现。

## 验收

- 新增 `StepListSheetTest`：成功/失败/进行中/未确认、compact omitted、加载入口、20+ 步滚动、详情往返、语义与大字体。
- 调整 `ActivityCardStyleTest` 等已有测试到新交互，复制/详情路径仍通过。
- 只运行 Android 相关测试与截图，不运行全仓 `npm test`。
- 不修改已有他人仓库/离线缓存改动；不提交、不发版。
- 真机手势、IME 与 TalkBack 实际播报单独标注，不用 JVM 测试冒充。
