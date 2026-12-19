# PiDash Android 5.122 (build 156)

会话已经结束时，输入框上方不再残留子 Agent / 工作流「运行中」提示。修复同时覆盖 Android 客户端与实时投影扩展。

## 修复

- **完成记录进入实时状态流**：`pi-tsien-live-session` 现在转发 `subagent-workbench-completion`
  与 `background-command-completion` 两种 `display: false` 状态记录（以 `custom_message` 事件），
  快照额外保留最近 5 条完成记录；`goal-context` 等其它隐藏记录仍被过滤，不进入聊天文本。
- **旧 queued 不再永久显示为运行中**：Android 识别嵌套、顶层以及 `message_end.data.message.role=custom`
  三种完成记录形状，按 `workId` 收敛此前 `subagent_start` / `subagent_workflow` 的 `queued`
  状态；`subagent_rate` 评分记录不作为状态来源，也不伪造完成状态。
- **空闲会话隐藏陈旧提示**：会话 `idle` 且没有明确 `running` 证据（最新快照或工具结果明确仍在运行）
  时，输入框上方的状态条不再显示；后台任务确实仍在运行（快照或结果明确 `running`）时保持显示。
- **时间线只保留完成卡**：实时与快照中的完成记录只在时间线生成完成卡，不当作普通聊天气泡。

## 验证

- Android 全量单元测试 1168 项（130 个测试类），0 失败、0 错误、0 跳过；`assembleDebug` 通过；
  截图基线未变。
- 扩展测试 74 项通过，TypeScript 类型检查与仓库根 `npm run check` 通过。
- 尚未在真机上验收。

## 说明

- 已经在运行的扩展进程需重新加载后才会发送新的完成记录；早于本次修复的历史会话若既无快照也
  无完成记录，只会隐藏孤立的 `queued` 提示，不会把任务标成「完成」。

APK 见附件，SHA-256 在 SHA256SUMS 中。
