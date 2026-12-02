# 设计：让 `subagent_results(mode:"wait")` 不再霸占主会话

状态：已实施（W1/W2/W3 完成，待人工 tmux 验证）。范围只含 `packages/pi-tsien-subagent-workbench`、`packages/pi-tsien-context-slim`、
`~/.pi/agent/AGENTS.md` 的指引文本，以及本包测试。不改 `packages/coding-agent` 与 `packages/agent`。

## 0. 实施结果

| 工作单元 | 产物 | 验收 |
| --- | --- | --- |
| W1 workbench | `src/job-registry.ts`、`src/workbench-controller.ts`、`src/index.ts`、`src/recovery.ts`、`test/wait-interrupt.test.ts` | `tsc --noEmit` 清洁；新增 7 用例全过；workbench 集成 25 files / 264 tests 全绿 |
| W2 context-slim | `src/index.ts`（抽出 `evaluatePollThrottle`）、`test/context-slim-poll-throttle.test.ts` | 7 用例全过 |
| W3 指引 | `~/.pi/agent/AGENTS.md`、`extensions/CHANGELOG.md` | 主 agent 亲自写 |

已验证的接线前提：`ctx.hasPendingMessages()` 接的是 `agent-session.ts:3623` 的
`pendingMessageCount`，即 steer + followUp 队列的实时长度，所以 yield 在真实会话里不是死路。

仍未做：§7 验收标准第 3 条的 tmux 手动验证（需要重启 pi 才能加载新扩展代码）。

## 1. 现象与实测

主 agent 反复调用 `subagent_results`，用户无法与主会话交互。

实测会话：`~/.pi/agent/sessions/<cwd-slug>/2026-12-02T05-34-54-803Z_01a2353f-ab52-75aa-959c-64c41eaa027d.jsonl`

| 指标 | 值 |
| --- | --- |
| `subagent_results` 调用 | 85 次，参数几乎全是 `{mode:"wait", waitFor:"all", timeoutMs:300000}` |
| 其中吃满超时上限 | 54 次（63%） |
| 累计阻塞 | 20,204s；会话总跨度 34,352s，占比 **58.8%** |
| 连续 wait 最长串 | 7 次 |

## 2. 根因（四条，前两条是 bug）

### R1 wait 完全忽略 abort signal

`src/index.ts:2091` 的 execute 签名是 `async execute(_toolCallId, params, _signal, onUpdate, ctx)`，
signal 被丢弃；`src/job-registry.ts:234` 的 `wait()` 只有一个 `setTimeout(timeoutMs)`，没有 abort 分支。

链路：用户按 Esc → `session.abort()` → `agent.abort()` → 工具 signal 置位 → **wait 不听** →
`executePreparedToolCall` 里的 `await tool.execute(...)` 一直挂着 → `session.waitForIdle()` 也一直挂着。
结果是**连中断都中断不了**，最长 5 分钟。这是"无法交互"的直接原因。

### R2 用户打字（steer）不会打断 wait

TUI 在 streaming 时提交是 `session.prompt(text, { streamingBehavior: "steer" })`
（`packages/coding-agent/src/modes/interactive/interactive-mode.ts:3684`），**不触发 abort**，
消息进 steer 队列，只有等当前 tool 批次跑完、进入下一个 turn 边界才会被取走
（`packages/agent/src/agent-loop.ts` 内层循环的 `getSteeringMessages`）。

所以即使修好 R1，用户输入仍要等最多 300s。这是用户感知里"没反应"的主因，**不是 abort 能覆盖的**。

### R3 默认超时取的是上限

`src/index.ts:2110`：`params.timeoutMs ?? RESULT_WAIT_MAX_MS`，而 `RESULT_WAIT_MAX_MS = 300_000`。
模型只要省略 `timeoutMs`（本次会话 85 次里绝大多数显式写 300000），就是一次 5 分钟阻塞。

### R4 完成通知在 streaming 期间永远送不到，模型只能靠 wait

`src/index.ts:1428 deliverPendingCompletions()` 的策略是：

```ts
!handledByGoal && activeContext.isIdle()
  ? { triggerTurn: true, deliverAs: "followUp" }   // 空闲：立刻唤起
  : { triggerTurn: false, deliverAs: "nextTurn" },  // 忙：塞进 _pendingNextTurnMessages
```

而 `_pendingNextTurnMessages` 只在**开始新一次 run** 时注入（`agent-session.ts:2047` 位于 `_prepareRun`）。
后台子代理在 agent 忙的时候完成，通知就被 park 住，直到用户下一次开口才被看见。
于是"等结果"这件事除了 wait 没有第二条路径——模型的行为是被这个缺口训练出来的。

## 3. 设计目标

- G1 任何等待都必须可被打断：Esc（abort）立即结束。
- G2 用户开口（steer/followUp 排队）必须立即让出，把 turn 还给用户。
- G3 默认不等；等也短；超时后必须"结束本轮"而不是再等一次。
- G4 wait 不得被 throttle 豁免（现在 `isWait` 直接放行）。
- G5 wait 永远不取消 job，job 生命周期与主会话解耦。

## 4. 设计

### 4.1 `job-registry.ts`：wait 变成带结果标签的可中断等待

```ts
export type WorkbenchWaitOutcome = "settled" | "timeout" | "aborted" | "yielded";

export interface WorkbenchWaitOptions {
  readonly signal?: AbortSignal;
  /** 等待中反复求值；返回非 undefined 即提前结束，值即 yieldReason。 */
  readonly yieldReason?: () => string | undefined;
}

export interface WorkbenchWaitResult {
  readonly outcome: WorkbenchWaitOutcome;
  readonly yieldReason?: string;
  readonly snapshots: readonly WorkbenchJobSnapshot[];
}

async wait(
  workIds: readonly string[],
  waitFor: "any" | "all",
  timeoutMs: number,
  options: WorkbenchWaitOptions = {},
): Promise<WorkbenchWaitResult>
```

等待体由单一定时器改为三源竞速，共用同一个 `done(outcome)`（幂等）：

| 结束源 | 触发 | outcome |
| --- | --- | --- |
| job 落定 | `subscribe` 回调里 `ready()` | `settled` |
| 超时 | `setTimeout(timeoutMs)` | `timeout` |
| 中断 | `signal` 的 `abort` 事件 | `aborted` |
| 让位 | 每 `WAIT_YIELD_POLL_MS`（500ms，`unref`）求值一次 `yieldReason()` | `yielded` |

实现要点：

- `done` 清理三样：定时器、`unsubscribe`、abort 监听、yield 定时器，然后 resolve 一次。
- 入口先判 `ready()` → `settled`，`timeoutMs <= 0` → `timeout`，`signal?.aborted` → `aborted`。
- 注册 abort 监听后**再查一次** `signal.aborted`，覆盖"检查与注册之间被 abort"的竞态（一行，写清楚原因）。
- 只有传了 `signal` / `yieldReason` 才挂对应监听，不传时行为与现在完全一致。
- yield 轮询只是读 `ctx.hasPendingMessages()`，是一次数组长度检查，不分配。

### 4.2 `workbench-controller.ts`：转发并带回标签

```ts
export interface WorkbenchJobWait {
  readonly outcome: WorkbenchWaitOutcome;
  readonly yieldReason?: string;
  readonly query: WorkbenchJobQuery;
}

async waitForJobs(
  workIds: readonly string[],
  waitFor: "any" | "all",
  timeoutMs: number,
  options: WorkbenchWaitOptions = {},
): Promise<WorkbenchJobWait>
```

`waitForJobs` 的唯一调用点是 `subagent_results`，改动不外溢。

### 4.3 `index.ts`：默认短、传信号、四种结局各自的话术

常量：

```ts
/** 省略 timeoutMs 时的等待时长。完成通知会唤醒主 agent，长等没有收益。 */
const RESULT_WAIT_DEFAULT_MS = 30_000;
/** 显式请求时的上限，保留给真正的前置依赖。 */
const RESULT_WAIT_MAX_MS = 300_000;
/** yield 轮询间隔。只读队列长度，成本可忽略。 */
const WAIT_YIELD_POLL_MS = 500;
```

（`src/index.ts:93` 那段"过短会迫使主 agent 反复 wait"的注释要改写成新理由：
默认短 + 完成通知 + 超时话术三者配套，才不是让模型空转。）

工具 execute：

```ts
async execute(_toolCallId, params, signal, onUpdate, ctx) {
  ...
  const wait = await current.waitForJobs(
    workIds, params.waitFor ?? "all",
    params.timeoutMs ?? RESULT_WAIT_DEFAULT_MS,
    { signal, yieldReason: () => (ctx.hasPendingMessages() ? "user_message_queued" : undefined) },
  );
```

四种结局的返回文本（都走一段专门函数，不再拼 `formatJobQuery` 的通用输出）：

- `settled`：与现在 `collect` 的渲染一致（`includeOutput` 语义不变）。
- `timeout`：列出仍在跑的 workId + 每个的 activity 后缀，并**明确禁止再 wait**：
  > 仍在运行：<workId…>。不要在同一轮里再次 wait：子代理完成时会自己唤起你。
  > 现在结束本轮，或先做不依赖该结果的事。
- `yielded`（`yieldReason === "user_message_queued"`）：
  > 检测到用户已排队的消息，已让出等待。后台任务继续运行（未取消）。优先处理用户消息，
  > 需要时稍后再用 `subagent_results` 的 `status`/`collect` 查看。
- `aborted`：
  > 等待被中断（用户取消）。后台任务继续运行（未取消）。

`aborted` 不抛异常：abort 之后 `streamAssistantResponse` 会立刻以 `stopReason: "aborted"` 结束本次 run
（`packages/agent/src/agent-loop.ts`），结果文本多半不会到达模型，但它保证了
`tool.execute` 立即返回，从而 `waitForIdle()` 立即返回。

### 4.4 `recovery.ts` 与工具 description

`SUBAGENT_RESULTS_GUIDELINES` 增加两条，并调整原有"必须等结果时用 300000"的表述：

- 默认**不 wait**：`subagent_start`/`subagent_workflow` 后台提交，完成时主 agent 会被自动唤起；
  wait 只在"下一步动作必须依赖该结果"时使用。
- wait 用 `timeoutMs <= 60000`；返回 pending 就结束本轮，不要立即再 wait。
- wait 会在用户发消息或取消时提前返回，这是设计行为，不是失败。

`subagent_results` 的 description 补一句：
"Ends early when the user sends a message or cancels the turn; a wait that returns pending must not be retried in the same turn."

### 4.5 完成通知改走 turn 边界（修 R4）

`deliverPendingCompletions` 的 streaming 分支由 `nextTurn` 改为 `steer`：

```ts
!handledByGoal && activeContext.isIdle()
  ? { triggerTurn: true, deliverAs: "followUp" }
  : { triggerTurn: false, deliverAs: "steer" },
```

理由：`nextTurn` 只在**新 run 开始**时注入，agent 忙时等于把通知丢掉；`steer` 在下一个 turn 边界
（当前 tool 批次之后）投递，正是"后台任务完成"应该到达的时机，也是 `deliverPendingRunWarnings`
里 soft-deadline 已经在用的方式（同一包内保持一致）。

取舍：agent 忙时会被一条通知推动一次额外 turn。这是有意的——不做这件事，唯一的替代就是让主
agent 自己轮询。仍需观察的点：一次批量启动 N 个子代理会产生 N 条 steer，是否要合并为一条汇总
（见 §7 未决项）。

`deliverPendingRunWarnings` 不动。

### 4.6 `pi-tsien-context-slim`：throttle 覆盖 wait

`src/index.ts:255` 现在只拦 `!isWait` 的重复查询。改为：

- 每个 workId 记录**最后一次放行的 subagent_results 调用时间**（wait 与 status/collect 共用一张表）。
- 同一 workId 在 `PI_SLIM_POLL_INTERVAL`（默认 90s）内的第二次调用 → block，文案改为：

  > 你在 N 秒内重复查询子代理 <id>。轮询不产生进展，每次都是一次全价模型请求。
  > 子代理完成会自动唤起你；现在结束本轮即可。确需调整时设 `PI_SLIM_POLL_INTERVAL=0`。

- 不再对 `mode: "wait"` 豁免。配合 4.3 的 30s 默认值，模型"wait 超时 → 立刻再 wait"这条路径在
  第二次就被拦住。
- 被 block 的调用**不刷新**时间窗（沿用现有那行注释的既有决定）。

## 5. 不做什么

- 不删除 `mode: "wait"`：真正的前置依赖（例如必须拿到 A 才能写 B）仍然需要它。
- 不自动取消/暂停 job：G5。
- 不改 `packages/coding-agent` 的 steer/abort 语义。
- 不给 wait 加"轮询 job 进度并打印"的能力：那会鼓励继续等。

## 6. 实施分解

拆成三个互不依赖的工作单元，产物路径不相交；主 agent 汇总、写指引、做最终验收。

### W1 — workbench：可中断的 wait（本包，代码+测试）

文件：`src/job-registry.ts`、`src/workbench-controller.ts`、`src/index.ts`、`src/recovery.ts`、
新增测试 `test/wait-interrupt.test.ts`（node:test，遵循 `packages/*/test/*.test.ts` 约定）。

改动清单见 §4.1–§4.5。要点：

- `job-registry.wait` 四源竞速 `settled | timeout | aborted | yielded`，`done()` 幂等。
- `WAIT_YIELD_POLL_MS = 500` 放在 `job-registry.ts`，只有传 `yieldReason` 才起轮询。
- `waitForJobs` 返回 `WorkbenchJobWait`；`subagent_results` 是唯一调用点。
- `RESULT_WAIT_DEFAULT_MS = 30_000` 放 `index.ts`，与 `RESULT_WAIT_MAX_MS` 并列，并把 93 行注释改写成新理由。
- 四种结局的文本各自成型：`timeout` 必须包含禁止同轮再 wait 的句子。
- `recovery.ts` 的 `SUBAGENT_RESULTS_GUIDELINES` 按 §4.4 改写与增补。
- `deliverPendingCompletions` 忙时改 `deliverAs: "steer"`。

W1 的独立验收（子代理交付前必须自己跑）：

```bash
cd <repo>/extensions
npx tsc --noEmit
node --import tsx --test packages/pi-tsien-subagent-workbench/test/wait-interrupt.test.ts
node "$(git rev-parse --show-toplevel)/node_modules/vitest/dist/cli.js" --run \
  --config vitest.integrated.config.ts test/integrated/workbench/
```

### W2 — context-slim：throttle 覆盖 wait（代码+测试）

文件：`packages/pi-tsien-context-slim/src/index.ts`，新增 `test/context-slim-poll-throttle.test.ts`
（node:test + fake `ExtensionAPI`，参考 `test/tool-result-pipeline.test.ts` 的 fakePi 写法）。

改动清单见 §4.6。附带要求：把轮询节流抽成可测的导出函数（例如 `evaluatePollThrottle`），
不要为了测试去伪造整个工具调用链。

W2 的独立验收：

```bash
# secret-guard:allow 文档中的验收命令示例，路径是本仓库自身的绝对路径
cd <repo>/extensions
node --import tsx --test test/context-slim-poll-throttle.test.ts
```

### W3 — 指引与文档（主 agent 亲自写）

`~/.pi/agent/AGENTS.md` 的「等待子代理的正确姿势」、§`减少模型请求轮数`、
`extensions/CHANGELOG.md` 的 `Unreleased` 条目。不派给子代理。

依赖关系：W1 与 W2 无依赖，可并行；W3 在 W1 定稿后写，因为要引用真实的常量名与结局语义。

## 7. 验收标准

1. `cd extensions && npx tsc --noEmit`（或 `npm run typecheck`）无错误。
2. `npx vitest run --config vitest.integrated.config.ts test/integrated/workbench/` 全绿，且新增用例覆盖：
   - `jobs.wait` 在 `signal` abort 后 100ms 内返回 `outcome: "aborted"`，job 仍在运行（未被 settle）。
   - `jobs.wait` 在 `yieldReason` 由 undefined 变非 undefined 后 1s 内返回 `outcome: "yielded"`。
   - `subagent_results` 省略 `timeoutMs` 时，实际等待上限为 `RESULT_WAIT_DEFAULT_MS`（用 fake timer 断言）。
   - timeout 返回文本包含 `不要在一个轮次内再次 wait` 之类禁止语，且不含已落定 job 的完整输出。
   - `aborted`/`yielded` 的返回 `isError !== true`。
3. 手动验证（tmux，按 `.pi/skills/interactive-testing.md`）：
   - 启动一个慢子代理 → 主 agent wait → 打字回车 → **≤1s** 内主 agent 回应这条消息。
   - 同上，wait 期间按 Esc → 立刻回到可输入状态，不需要等 30s。
   - wait 超时后，主 agent 下一轮不再出现连发 wait；第二次 wait 被 context-slim 拦下。

## 8. 未决项

1. 批量完成是否合并为一条 steer（避免 N 条通知各推一轮）。倾向先按现状上线，观察实际噪音再定。
2. `yieldReason` 目前只看队列。是否也要在"用户打开对话框/切走窗口"时让位，取决于 dashboard 是否能透出
   这类信号，本设计不做假设。
3. `PI_SUBAGENT_WAIT_DEFAULT_MS` 是否需要暴露成环境变量以便按环境调参；当前硬编码 30s，先用默认值。
4. 观察点：完成通知改 steer 后，同一轮里子代理批量完成会连续插入多条通知。若实测噪音明显，
   在 `deliverPendingCompletions` 里按 tick 合并成一条汇总（同批次 job 一起报）。