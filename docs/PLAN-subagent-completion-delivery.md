# 子代理完成通知投递修复计划

起因：主会话里有些子代理结果不会自动回传。定位到 5 处问题，本计划逐项修复。

相关代码：

- 扩展：`extensions/packages/pi-tsien-subagent-workbench/`
- 内核：`packages/coding-agent/src/core/agent-session.ts`、
  `packages/coding-agent/src/modes/interactive/interactive-mode.ts`、
  `packages/coding-agent/src/core/extensions/{types,loader,runner}.ts`

## 问题与方案

### P1 排队的完成通知被 Esc/abort 清空（内核）

`sendCustomMessage` 在流式期间把 custom message 交给 `agent.followUp()`
（`agent-session.ts:2493`）。交互模式在 Esc、扩展 `abortHandler`、`ctx.abort()`
三处调用 `restoreQueuedMessagesToEditor({ abort: true })`，它经
`session.clearQueue()` → `agent.clearAllQueues()` 把队列连同 custom message
一起清空（`interactive-mode.ts:5073`、`agent-session.ts:2586`）。扩展侧已
`markJobCompletionDelivered`，通知永久丢失。

方案：custom message 不进用户可编辑队列。`sendCustomMessage` 在流式期间改为
存进本会话自己的待投递列表，在 `agent_settled`（含 aborted）之后、以及
`turn_end` 之后按原有语义投递：
`triggerTurn: true` → 走 `_startRun` 起新回合；`triggerTurn: false` →
`_appendCustomMessage` 只落盘不起回合。
`clearQueue()` 只清用户文本队列（`_steeringMessages` / `_followUpMessages`
与 agent 侧队列），不动 custom message 待投递列表。

约束：不改变用户可见行为（Esc 仍把用户排队的文本退回编辑器）；不改变
`deliverAs: "steer"` 与 `"nextTurn"` 的现有语义。

### P2 `sendMessage` 的异步失败被吞掉（内核 + 扩展）

`ExtensionAPI.sendMessage` 声明与实现都是 `void`，实现是
`this.sendCustomMessage(...).catch(err => runner.emitError(...))`
（`agent-session.ts:3561`）。扩展的 `try/catch` 捕不到异步拒绝，
`markJobCompletionDelivered` 已经执行，通知永久丢失。

方案：`ExtensionAPI.sendMessage` 与 `SendMessageHandler` 返回
`Promise<void>`；loader 的 `sendMessage` 返回 `runtime.sendMessage(...)`；
`agent-session` 的绑定返回 `sendCustomMessage(...)` 的 Promise（仍要
`emitError`，但不再吞掉）。扩展 `deliverPendingCompletions` 与
`deliverPendingRunWarnings` 改为 `await` 后再 `mark...Delivered`，失败保持
pending 并写诊断。

约束：现有调用方都是 fire-and-forget，返回 Promise 不破坏它们（未处理的
rejection 由调用方负责；扩展内所有调用点都要 catch 或 await）。

### P3 会话替换时静默杀掉在跑的子任务（扩展）

`session_shutdown` 无条件 `controller.dispose()`，在跑任务被
`interruptAll` + `provider.dispose()` 终止，用户看不到任何提示。

方案：`session_shutdown` 时若存在非终态任务，用 `ctx.ui.notify`（无 UI 时
写 `pi.appendEntry`）提示"有 N 个后台子代理任务被中断"并列出 workId 与
label；同时把这些任务的 interrupted 记录写进 job ledger，使
`subagent_results` 与 dashboard 事后可查。仍然必须 dispose（不能留孤儿
进程），不改变终止行为，只补可见性与留痕。

### P4 Workbench 面板 / bridge 发起的任务对主会话不可见（扩展）

`handleCommand` 的 `start-agent` / `start-workflow` 走
`runAgent` / `runWorkflow`，不创建 job、不排队完成通知
（`workbench-controller.ts:2793-2823`）。

方案：这两个命令改走 `submitAgent` / `submitWorkflow`（background），使
面板任务与工具任务同构：有 workId、有完成通知、`subagent_results` 可查。
`handleCommand` 已是 async，返回值里带上 workId。保留原有
`accepted: "volatile"` 语义与错误返回形状。

### P5 诊断与 goal 认领可见性（扩展）

- 投递失败目前只 `console.error`，交互界面看不到。改为同时
  `pi.appendEntry("subagent-workbench-delivery-failed", {...})`。
- goal 认领时 `triggerTurn: false` + `steer`，主会话没有任何提示。补一条
  `display: false` 的信息性 custom message（`triggerTurn: false`，
  `deliverAs: "nextTurn"`），说明该结果由 goal 调度器接管。

## 第一轮结果（workflow work_cb79780fcc449fef，attempt 1）

T1–T3 完成，T4 独立复核判定**并非全绿**。复核发现并经主 agent 核实的缺陷：

- **D1（P1 语义回归，严重）**：`agent-session.ts` 的 `sendCustomMessage` 在流式期间
  忽略 `deliverAs`，把 `steer` 与 `followUp` 统一改成「等 run settle 后 `_startRun()`
  新起一个 run」。原语义是：steer 在当前 assistant turn 与工具结束后、下一次 LLM 请求前
  注入；followUp 在同一个 run 内继续。测试被改写以接受新语义
  （`test/suite/agent-session-queue.test.ts:313-380`、
  `test/suite/agent-session-prompt.test.ts:615-666`），属于用测试掩盖回归。
  **修法**：保留独立的 custom 待投递列表（避免 `clearQueue()` 清掉），但恢复
  steer/followUp 各自的注入时机；steer/followUp 仍走 agent 的队列，
  只有「被 `clearQueue()` 清掉」这一种情况需要兜底——在 `clearQueue()` 时把 agent
  队列里的 custom message 抢救回待投递列表，settle 后按 `triggerTurn` 语义补投。
- **D2（P2 流式路径过早 resolve）**：流式期间 `sendCustomMessage` 只 `push()` 就 resolve，
  之后真正 `_appendCustomMessage()` / `_startRun()` 失败时 Promise 已 resolve，扩展
  `await` 成功 → 已 `markJobCompletionDelivered` → 通知永久丢失。
  **修法**：待投递项保存 deferred，Promise 等到实际落盘或 run 成功启动后才 resolve，
  失败 reject 给原调用方。
- **D3（P2 并发 flush 可重复投递）**：`deliverPendingCompletions()` 无 in-flight 互斥，
  首个 flush 在 `await sendMessage` 期间（空闲时 `triggerTurn:true` 会等整个新 run，
  窗口很长），另一个 job settle / `session_start` / `subagent_results` 会再起一个 flush，
  读到尚未 markDelivered 的同一 job，重复通知；goal job 的 owner 已删，重复的那条还会
  从 `triggerTurn:false` 变成 `triggerTurn:true`。
  **修法**：按 workId 维护 delivering 集合（或串行化 flush），失败释放并保持 pending。
- **D4（P3 未接入真实生命周期）**：`prepareShutdown()` 及其单测都存在，但真实的
  `session_shutdown` 钩子（`src/index.ts:2436-2455`）完全没有调用它——没有 notify、
  没有 appendEntry、没有 ledger 留痕。单测只直调 controller 方法，所以绿灯不代表完成。
  **修法**：在 `activeContext` 清空与 `await current.dispose()` 之前调用
  `prepareShutdown(reason)`，`ctx.ui.notify(message, "warning")` +
  `pi.appendEntry("subagent-workbench-interrupted", { reason, message, jobs })`；
  补一个经由 `session_shutdown` handler 驱动的集成测试。
- **D5（回归，主 agent 独立核实）**：T2 改动 `src/index.ts` 后
  `test/wait-interrupt.test.ts` 从基线 7/7 变成 4/7。失败的是 3 个经由
  `subagent_results.execute` 的用例，原因是 `execute` 开头新增的
  `await deliverPendingRunWarnings()` / `await deliverPendingCompletions()` 让工具在
  既有 mock timer 下多走了微任务，`await Promise.resolve()` 之后 `waitForJobs` 还没被
  调用（`h.waits` 为空）。T2 与 T3 并行时 T3 也观察到同一现象。
  **修法**：让 `execute` 开头的两个 flush 不阻塞后续查询路径（或在 flush 内部提前
  resolve），恢复「execute 同步进入 wait」的时序；不得靠改测试断言绕过。

P4、P5 复核通过。

## 第二轮结果（workflow work_b1a1f1f6c27a242e，attempt 1）

R1/R2 完成，R3 独立复核判定**仍不能通过**。主 agent 已独立跑验证，结论与 R3 一致，但**不认同 R3 对 D1 失败用例的处置建议**（见 E1）。

| 编号 | 问题 | 状态 |
| --- | --- | --- |
| D1 | steer/followUp 语义 | **已恢复**。`agent-session.ts:2508-2525` 重新按 `deliverAs` 分流；`clearQueue()`（2648-2661）把未消费 custom message 救回待投递列表；`message_start` 按对象身份去重（1176-1190）。第一轮被改写的 `agent-session-queue.test.ts` / `agent-session-prompt.test.ts` 已还原（`git status` 无改动）。queue+prompt+runner 共 107 项全绿 |
| D2 | 流式 Promise 提前 resolve | **部分修复**。deferred 已加，但三处缺口仍在（见 E2–E4） |
| D3 | 并发 flush 重复投递 | **已修复**。`deliveringCompletions` / `deliveringRunWarnings` 互斥集合（`index.ts:1430,1530-1600`），goal owner 只在成功后删除。completion-wake 11/11 |
| D4 | session_shutdown 接线 | **实现正确，测试断言写错**。`index.ts:2451-2485` 在 dispose 前调 `prepareShutdown(event.reason)`。测试 `session-shutdown.test.ts:222` 期望 `jobs.jsonl`，实际扩展用 `subagent-jobs.jsonl`（`job-ledger.ts:113`） |
| D5 | wait-interrupt 回归 | **已修复**，7/7，`git diff` 确认断言未被放宽 |

### 第三轮要收的缺陷

- **E1（D1 竞态窗口，测试场景与名称不符）**：`agent-session-custom-message-delivery.test.ts:329-369` 失败于 `:367`（多一次 `agent_settled`）。
  根因（主 agent 在源码确认）：`message_start` 去重在 `_handleAgentEvent`（async）里；`clearQueue()` 在 `turn_end` 扩展钩子期间调用时，agent 已 emit `message_start` 但事件处理器**尚未执行到去重那行**，于是「已消费」的消息被救援进待投递列表，settle 后又投一次。
  R3 认为「实际没有重复投递，多一次 settled 合理，应改测试」——**主 agent 不认同**：今天不重复靠的是时序运气，竞态真实存在。
  **修法**：不删用例、不放宽断言。修正用例**场景**使其真正落在 drain→`message_start` 窗口内（现场景是 drain 前清除，与用例名不符），并让实现保证该窗口内不重复投递。若竞态无法在不改 `packages/agent` 的前提下可靠消除，则在实现里加显式同步标记（不等 async 事件处理器），并把限制写进代码注释。
- **E2（D2，工具执行期间无 deferred）**：`agent-session.ts:2526-2544`，`pendingToolCalls.size > 0` 时只 push 无 deferred 项并立即返回，后续落盘失败无法 reject。现有 deferred 是为避免工具自等待死锁。
  **修法**：为重入路径单独设计——既不因「当前在工具执行中」而放弃结果 Promise（那会让外部调用方看到假成功），又不引入工具自等待死锁。可考虑：按调用来源区分（扩展工具执行期间发出的消息 vs 外部），或给 deferred 加「调用方已不再等待」的放弃标记但仍保证失败被 `runner.emitError` 记录且不 markDelivered。**不要**简单地在该分支无条件加 deferred（会死锁），也不要保留假成功。
- **E3（D2，steer/followUp 入队即 resolve）**：`agent-session.ts:2514-2525` 把「入队成功」当投递边界。
  **修法**：为队列项保留 deferred，在确认落盘（或 `message_end` 已过）时 resolve，在 drain 前被清除或落盘失败时 reject。必须保证不永久 pending。若无法可靠判定，代码注释要写明「入队即成功」是有意的边界及其代价，并让扩展侧不依赖它做 markDelivered（改为在 `agent_settled` 后复查）。二选一，但不能让扩展基于假成功标记 delivered。
- **E4（D2，post-settle `_startRun` 失败仍 resolve）**：`agent-session.ts:2580-2598` 以 `_startRun()` 是否 throw 判成功，但 run 内部失败会转成错误 assistant message 而不抛。失败用例 `:371-396` 期望 reject 实际 resolve。
  **修法**：把目标 custom message 的持久化结果显式传回 `_deliverPendingCustomMessages`，不要只看 `_startRun()` 是否抛。
- **E5（D4 测试断言错）**：`session-shutdown.test.ts:117,222` 的 ledgerPath 应为 `subagent-jobs.jsonl`，或改为从 `extensionController.ledger?.path` 读取。生产代码不动。
- **E6（abort 且未 clearQueue 时消息悬挂）**：custom message 仍在 agent 队列、run 因 abort 结束而未 drain 时，`_emitAgentSettled()` 只处理 `_pendingCustomMessages`，不抢救 `_agentQueuedCustomMessages`。消息可能留到下一次 prompt，若没有下一次则无限期悬挂（Promise 已 resolve，扩展无法感知）。
  **修法**：settle 时把 `_agentQueuedCustomMessages` 里未被消费的项并入 `_pendingCustomMessages` 一起补投。
- **E7（dispose 时未投递通知静默消失）**：可接受，但要在代码注释里写明这是有意的边界。

## 第三轮任务划分（产物路径互不重叠）

| 任务 | 范围 | 产物 |
| --- | --- | --- |
| R1 内核 | D1 + D2 | `packages/coding-agent/src/core/agent-session.ts` + 相关测试 |
| R2 扩展 | D3 + D4 + D5 | `extensions/packages/pi-tsien-subagent-workbench/src/index.ts` + 相关测试 |
| R3 复核 | 独立复核 R1/R2 | 只读 + 报告 |

第一轮（已完成，保留备查）：
| T2 扩展 | P2 扩展部分 + P5 | `extensions/packages/pi-tsien-subagent-workbench/src/index.ts`、`test/completion-*.test.ts` |
| T3 扩展 | P3 + P4 | `extensions/packages/pi-tsien-subagent-workbench/src/workbench-controller.ts`、`src/dashboard-bridge.ts`、`test/session-shutdown.test.ts`、`test/bridge-jobs.test.ts` |
| T4 复核 | 独立复核 T1–T3 | 只读 + 报告 |

依赖：T2 依赖 T1 的 `sendMessage` 返回 Promise。T2 与 T3 改不同文件，可并行。
T1 先做，T2/T3 在 T1 完成后进行（同 stage 并行），T4 最后。

## 验收

- T1：`cd <repo-root> && npm run check` 无错误；新增/修改的
  `packages/coding-agent/test/**` 测试通过（用
  `node "$(git rev-parse --show-toplevel)/node_modules/vitest/dist/cli.js" --run <file>`）。
- T2/T3：`cd <repo-root>/extensions && npm run typecheck` 通过；
  `node --import tsx --test packages/pi-tsien-subagent-workbench/test/*.test.ts`
  全绿。
- 全部完成后更新 `extensions/packages/pi-tsien-subagent-workbench/README.md`
  的相关条目，并在 `extensions/CHANGELOG.md` 的 `## [Unreleased]` 下追加。

## 硬约束

- 不许 `git add -A` / `git stash` / `git reset --hard` / `git checkout .`；
  只改自己任务范围内的文件；工作区里 Android dashboard 的未提交改动不许动。
- 不提交（commit）除非用户要求。
- 遵守 `<repo-root>/AGENTS.md` 的代码风格（无 `any`、
  tagged union、erasable TS 语法、不硬编码按键）。
