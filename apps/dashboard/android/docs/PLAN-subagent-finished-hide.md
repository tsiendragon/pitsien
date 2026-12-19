# 会话结束后底部仍显示子 Agent / 工作流提示

## 现象
用户：「现在一个 session 结束了。但是输入框上方还是会有子 agent 工作流的提示。我希望如果子 agent 结束了，workflow 结束了 就不需要显示了，这样用户会以为还有任务在跑」。

## 调查结论（有实据）
1. 底部提示由 `ui/live/WorkStatusStrip.kt` 的 `workStatusStrip(work, stale)` 决定：仅当
   `!stale` 且 `liveWorkSummary(work).running > 0` 时显示。`visibleWork` 来自
   `LiveSessionScreen.kt:551` `remember(detail) { subagentWorkflow(detail) }`。
2. `data/remote/LiveFeatures.kt` 的 `subagentWorkflow(detail)`：
   - 若 detail 中有最新 `live_feature_snapshot`（feature=subagent-workflow），用它；
   - 否则回退 `fallbackSubagentWorkflow(detail)`，扫描 `message_end` / `toolExecution` 结果：
     - `subagent_start` 的 `details.status` 固定是 `"queued"`（接受后台任务时）；
     - `subagent_workflow` 同步返回有 completed，但后台 workflow 启动结果是 queued/running；
     - 真正的结束记录是 `custom_message`，`customType = "subagent-workbench-completion"`
       （`details = {workId, kind, status, sessionId/runId/workflowId}`），由
       subagent-workbench 扩展通过 `pi.sendMessage(..., display:false)` 写入 session；
   - 但 `status` 判断：`queued` 在 `LIVE_WORK_ACTIVE_STATUSES` / `LIVE_WORKFLOW_ACTIVE_STATUSES` 内，
     因此没有结束记录时永远被计为运行中。
3. 为什么长期会话拿不到完成记录：
   - 实时事件流由 `extensions/packages/pi-tsien-live-session/src/projector.ts` 投影。
     `projectedEntry()` 只转发 `type === "custom_message" && source.display === true` 的条目；
     `subagent-workbench-completion` 的 `display` 是 `false`，所以完成记录**完全不进实时
     event stream**（`/tmp/live-detail-*.json` 实测 `entries` 只有 `message_end` /
     `tool_execution_end` / `turn_*` / `agent_*` / `live_feature_snapshot`，没有 completion）。
     `projectBranchEntries`（写入 snapshot 的 entries 列表）也过滤掉了它。
   - `live_feature_snapshot` 事件只在 runtime 更新时发；长对话中 `LiveProtocol.append` 按 feature
     最近一条替换，但 `LivePiRepository` 的 `MAX_TRANSCRIPT_ENTRIES = 1000` 与后端 detail 只保留
     最近 120 条（`DEFAULT_SNAPSHOT_TAIL_ENTRIES`），很快被挤出窗口；之后 Android 的回退扫描
     只剩 `subagent_start(status=queued)` → 永远运行中。
   - 另外，即使 detail 里没有快照，Android 的回退扫描看不到 `subagent-workbench-completion`
     的完成记录（因为实时流没转发、snapshot 也不含 `display:false` 条目）。
   - 实例证据：本轮会话结束后，后端 `/api/live-sessions` 中 `Session 核实 agent 历史 thinking 的保留策略`
     status=idle，detail entries 最后 120 条含 `subagent_start` 结果 `{workId:"work_f0c...",status:"queued"}`
     和随后的 `subagent_rate`（记录 `status: "completed"`），但**没有** `subagent-workbench-completion`；
     `live_feature_snapshot` 已滚出窗口（或只剩早期快照）。同一现象也存在于本会话 5.121 发布前的子 agent。

## 修复要求（最小完备，不伪造状态）
### A. Android 回退/投影必须识别完成记录（即使事件流里没有 snapshot）
文件：`apps/dashboard/android/app/src/main/java/com/sam/pidash/data/remote/LiveFeatures.kt`（及必要测试）
1. 在 `fallbackSubagentWorkflow` 里已有 `custom_message` + `completionPayload` 处理；请确认
   `entry` 形状覆盖实时事件与 snapshot 外层：`{"type":"custom_message","data":{customType:...}}`
   （`completionPayload` 已处理嵌套 `data`）以及顶层 `{"type":"custom_message","customType":...}`；
   `workCompletions(detail)` 已读取 `entry.str("type") != "custom_message"` 后调 `workCompletion`
   ——验证实时事件里的嵌套形状与持久化形状都能让 completion 落到 `settled` 并更新 agent/workflow 状态。
   同时处理 `subagent_rate` 的 details（`record: {workId, status: "completed", kind}`）：
   它不是工作状态来源；但测试里可见该工具记录 `status:"completed"`，**不要**基于它更新运行
   状态（避免把评分当成状态机来源），仅可说明。
2. 如果回退扫描只有 `subagent_start(status=queued)` 且**当前 session 已 idle / 没有任何运行中的
   agent turn**，不能把该 queued 当成仍在运行。建议：从 `detail.summary.status` 或 session 状态
   判断（`LiveSessionScreen` 的 `sessionRunning`/`summary.status`），或为
   `subagentWorkflow(detail)` 增加显式 `sessionRunning`/`settled` 信息：
   - 当会话 `idle`（非 running）且缺失快照/完成记录时，`LiveSubagentRecord.isActive` 不应把
     长期 queued 的 agent 视为运行中；同理 workflow `queued/running` 没有活跃 turn 时不当运行中。
   - 但要保留「后台子 agent 仍在跑、主会话 idle」的真实场景：主会话 idle 时后台任务可能仍在运行，
     所以**仅靠主会话 idle 不能一刀切**。优先依赖完成记录（`custom_message` / `subagent_results` /
     `subagent_workflow` 结果 status），以及 `live_feature_snapshot`（若还在）。因此修复顺序：
     a) 让完成记录真正到达 Android（见 B）；b) 回退时 `subagent_start` 的 queued 只是启动受理，
        不应作为持续运行证据（若之后没有 snapshot/结果，Android 应在已知完成/失败时收敛）；
     c) 会话结束(agent_settled/idle)时，可以隐藏基于陈旧「运行中」且无任何新证据的
        WorkStatusStrip；但必须在 `summary.status == "running"` 或最后一轮仍在跑时继续显示。
3. `WorkStatusStrip` 显示规则可加防守：`workStatusStrip` 接收 `sessionRunning`（或 `live` +
   summary status），若 `summary.status` 已 idle 且最后的 work 是启动受理（queued）而没有任何
   真实运行中证据（completed/failed 或较新的 snapshot），不显示；不要把后台真运行误杀。
   具体判定请结合 `LiveWorkSummary` 数据，写测试覆盖：
   - 会话 idle + 只有 `subagent_start(status=queued)` 且无 completion/snapshot → 不显示；
   - 会话 idle + 有 completion 记录(completed/failed) → 不显示；
   - 会话 running + snapshot running → 显示（既有）；
   - 会话 idle + snapshot 仍写 running（后台 job 仍运行）→ 保持显示（如果真实）。
4. **B. 实时投影器转发完成记录**（位于 `extensions/packages/pi-tsien-live-session/src/projector.ts`）：
   - `projectedEntry()` 目前只放行 `display === true` 的 `custom_message`。为
     `subagent-workbench-completion`（以及同类后台完成通知 `background-command-completion`？至少
     subagent 完成通知）允许 `display === false` 的投影：输出 `type:"custom_message"` 带
     `customType/content/details`（details 含 workId/kind/status/sessionId/runId/workflowId）。
   - 同时检查 `index.ts` 的 `isVisibleMessage` / `message_start`/`message_end`：订阅
     `custom_message` 的实时事件是走 `message_end`（`role:"custom"`）还是 `pi.sendMessage`
     不触发 message_end？如果 pi 对 `display:false custom_message` 不触发可见 message 事件，
     需要在扩展事件（如 `message_end` / session entries 轮询）中转发为 `custom_message` 事件，
     确保 live event stream 里有完成记录。需实际核查 pi 事件类型与测试（`extensions/test` 的
     live-session 测试）并实现最小通路。
   - 不要改变 UI 展示：`display:false` 的 completion 只供状态/完成卡数据用，不进入可见聊天文本。
   - 需要补 TypeScript 侧测试：`projectBranchEntries` / `SnapshotProjector` / live-session
     事件发布对 `subagent-workbench-completion`（display:false）的转发/保留，且验证
     `goal-context` 等其它 display:false 仍被隐藏。
5. 同时检查 Android 端 `LiveProtocol.kt` 对 `custom_message` 事件的处理（`append` / `projectLiveTimeline`）：
   已在 `projectLiveTimeline` 里处理 `custom_message` → `workCompletion` → completion 卡；确认
   实时事件进入 entries 后能被 `subagentWorkflow` 读取到（`workCompletions(detail)` 遍历 `detail.entries`
   找 `type == "custom_message"`）。若 `reduceLiveEvent`/`append` 会丢弃它，修复。
6. 增加 Android 回归测试（`LiveFeaturesTest` / `LiveFeaturesCompletionTest` / `WorkStatusStripTest` /
   `LiveSessionScreen` 相关）：
   - 实时 `{"type":"custom_message","data":{"customType":"subagent-workbench-completion",...}}`
     + 之前 `subagent_start(status=queued)` → `work.isExecuting == false`、strip 不显示。
   - 长会话（无 snapshot 窗口）只有 `subagent_start` 与 completion → 不显示运行条。
   - 仅 `subagent_start(status=queued)` 且会话 idle（无完成记录）→ 不显示（按上面 UI 规则）。
   - snapshot running + session running → 仍显示。

## 实施与验证结果

根因复核成立。Pi 的 `_appendCustomMessage()` 会发出 `message_start/message_end`
（`packages/coding-agent/src/core/agent-session.ts:2587`），但 live-session 的
`isVisibleMessage` 拒绝 `display:false`；快照投影也仅允许 `display:true` 的
`custom_message`。因此 Android 回退扫描只能看到启动受理 `queued`。

已实施：

- `extensions/packages/pi-tsien-live-session/src/projector.ts`：仅放行
  `subagent-workbench-completion` 与 `background-command-completion` 两种隐藏状态记录；
  快照在普通窗口之外保留最近 5 条，其它隐藏消息（包括 `goal-context`）继续过滤。
- `extensions/packages/pi-tsien-live-session/src/index.ts`：在 `message_end` 将上述记录
  发布为现有 `custom_message` 事件，保留 `display:false`，不新增聊天气泡或协议事件。
- Android `LiveFeatures.kt`：识别嵌套、顶层及 `message_end.data.message.role=custom`
  的完成记录，按 workId 覆盖先前 queued 状态；`subagent_rate` 不参与状态机。
  `hasRunningEvidence` 区分明确 running 与仅启动受理。
- Android `WorkStatusStrip.kt` / `LiveSessionScreen.kt`：会话 idle 且无明确 running 证据时，
  不显示陈旧 queued；published snapshot 或工具结果明确 running 时仍显示。
- Android `LiveProtocol.kt`：保留并解析新实时 completion；时间线只生成完成卡，
  不将 role=custom 当普通消息。Web 前端已有 `display:false` 过滤，不会显示聊天气泡。

验证：

- `cd extensions && node --import tsx --test packages/pi-tsien-live-session/test/*.test.ts test/live-session.test.ts test/live-session-turn-end.test.ts`：74/74。
- `cd extensions && npm run typecheck`：通过。
- `cd apps/dashboard/android && ./gradlew :app:testDebugUnitTest --offline --rerun-tasks`：
  130 个 suite、1167 个测试、0 失败、0 错误、0 跳过（含现有截图测试）。
- `./gradlew :app:assembleDebug --offline`：通过。
- 仓库根 `npm run check`：通过；完整输出 `/tmp/pi-bash-d7fcfdedbb2727b7.log`。
- 截图未重录，现有基线验证通过；未提交、未改版本号、未发布。

遗留：当前运行中的扩展进程仍加载旧代码，需要按扩展管理流程 reload/重启后才会发送
新增 completion。旧会话没有保存完成记录时只能隐藏孤立 queued，不能伪造其最终状态。

## 约束
- 不提交 git、不改版本号、不发布。
- 不碰其它未提交改动（仓库当前有 `extensions/CHANGELOG.md`、`pi-tsien-context-slim`、`context-slim-reasoning.test.ts`、`apps/dashboard/android/docs/plan-tappable-links.md` 等其它会话改动）。
- 保持现有 WorkStatusStrip 48dp、testTag、semantics、截图基线只按实际变化重录（先目检）。
- 不伪造「完成」：只有真实 completion/snapshot 状态可写入；没有证据时最多隐藏 strip，不改 agent 状态。
- 结果落盘：`docs/PLAN-subagent-finished-hide.md` 或返回报告，列改动文件、根因验证、测试计数、截图变化、遗留。
