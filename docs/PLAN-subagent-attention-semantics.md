# 子代理「需处理」语义修正与历史裁剪

## 问题

Workbench / Live 会话面板显示 `368 子 Agent · 135 项待处理`。用户看到大量红色
`需处理`，但绝大多数是历史失败，且**没有一件需要用户做任何事**。

三处误导：

1. **「需处理」措辞错误**：判定条件是
   `workbench-controller.ts:4005`
   ```ts
   needsAttention:
     conversation.status === "failed" ||
     conversation.status === "interrupted" ||
     conversation.availability !== "ready" ||
     conversation.stalled
   ```
   这些只是「失败/中断/不可用/卡住」，不等于「需要人处理」。多数失败是配置或
   任务粒度问题（`maxTurns` 耗尽、outputSchema 不匹配、无可用模型），重派一次
   或调配置即可，用户无需逐个处理。

2. **不分原因**：面板只给一个布尔红点，用户无法判断「这是要我做事，还是只是记录
   一条失败」。

3. **历史无限累积**：368 个子 Agent 里绝大部分是几天前的历史，用户不会去翻，
   但计数一直挂在顶部，长期看起来像「有 135 件事欠着」。

## 台账实测（`~/.pi/agent/subagent-jobs.jsonl`，465 个唯一 workId，116 失败）

| 次数 | 失败原因 | 需要用户做什么 |
| --- | --- | --- |
| 44 | `maxTurns` 预算耗尽 | 否（重派/拆小任务/调 maxTurns，属配置决策） |
| 20 | `outputSchema` 不匹配 | 否（任务描述写清 JSON 形状即可） |
| 19 | 无可用模型 | 否（配置问题，改了配置就好） |
| 16 | 墙钟超时 | 否（重派或加 timeoutMs） |
| 9 | `spawn pi ENOENT` | 否（环境问题，已随安装修复） |
| 3 | `inheritModel` 被禁用 | 否 |
| 3 | 固定模型失败且禁止回退 | 否 |

**结论：116 个失败里没有一个需要用户逐条处理。** 所以「需处理」这个标签本身就是错的。

## 方案

### 1. 把 `needsAttention` 拆成「需人工介入」与「有失败记录」

新增一个**明确的**判定：只有这几种才算真正需要人：

- `availability !== "ready"` 且会话仍被引用（数据不一致，面板显示会错）
- `stalled === true`（任务卡住，需要人决定取消还是等）

其余（`failed` / `interrupted`）降级为「已结束 · 失败原因」，不计入「需处理」。

实现位置：`extensions/packages/pi-tsien-subagent-workbench/src/workbench-controller.ts`
的 `toRecord`（约 4000-4015 行），以及 `src/runtime.ts` 的聚合（约 430-440 行）。
`needsAttention` 字段语义收窄；`failed`/`interrupted` 仍保留在 `status` 里，由
前端按状态渲染红色但与「需处理」区分开。

### 2. 前端：区分「需处理」与「失败」，并给出原因

`apps/dashboard/frontend/src/features/live-sessions/LiveSessionFeatures.tsx`

- `SUBAGENT_FILTERS` 的 `todo` 项从 `needsHandling`（attention|unknown）改为
  只匹配真正需要人的项；`failed` 筛选保留。
- 状态文案：`需要处理` → 仅在真正需要人时出现；失败项显示 `失败 · <原因摘要>`。
- 失败原因摘要从 `item.record.error` 取，映射成一句人话（例如
  `maxTurns 耗尽：任务被拆得太碎或太大`、`输出格式不符：任务需写明 JSON 形状`）。

### 3. 历史裁剪：窗口长度做成 App 设置项

**不用写死常量，放到 Settings 页面。** 沿用仓库现有的设置写法（参照
`apps/dashboard/frontend/src/pages/chat/ChatSettings.tsx:16-25`）：
localStorage 存值 + 默认值 + `CustomEvent` 广播，打开的视图立刻跟随。

- 新增设置项「子代理历史显示范围」，取值：`1h`（默认）/ `6h` / `24h` / `7d` / `全部`。
- 切换后广播事件，Live 会话面板立即重新过滤，无需刷新。
- 过滤规则（在 `features/live-sessions/subagentSessions.ts` 或面板侧的
  `subagentItems` 组装处）：
  - 已完成/已停止且 `updatedAt` 早于窗口的项，不进列表、不计入任何计数。
  - **未结束的项（`active` / 真需人工介入）无论多久都保留**——那是真正需要看到的。
  - 被滤掉的条数写进折叠组标题：「更早的 N 项已隐藏」，可展开查看。
- 面板顶部计数（如 `135 项待处理`）必须按同一规则过滤后再算，否则数字仍然失真。
- 先确认 `apps/dashboard/backend/live-sessions/` 是否全量下发子代理列表：若已全量，
  前端过滤即可；若量大且无分页，再把窗口下推到查询。

## 任务划分（产物路径不重叠）

| 任务 | 范围 | 文件 |
| --- | --- | --- |
| C1 扩展 | `needsAttention` 语义收窄 + 原因字段 | `src/workbench-controller.ts`、`src/runtime.ts`、`src/subagent-service.ts` + 对应测试 |
| C2 前端 | 筛选/文案/原因映射 + 设置项驱动的历史窗口 | `features/live-sessions/*`、`pages/SettingsPage.tsx`、新增设置模块 + 测试 |

依赖：C2 依赖 C1 的字段语义，但两文件不重叠；C2 可先按约定字段名开发。

## 验收

- C1：`cd extensions && npm run typecheck`；`node --import tsx --test packages/pi-tsien-subagent-workbench/test/*.test.ts` 全绿（基线 30/30）；
  `node node_modules/vitest/dist/cli.js run --config vitest.integrated.config.ts test/integrated/workbench/*.test.ts` 全绿（基线 16+9+46）。
- C2：`cd apps/p2 && npm run check`；前端测试
  `node node_modules/vitest/dist/cli.js run <相关测试文件>`。
- 端到端：面板不再显示「135 项待处理」；失败项显示原因；1 小时前的已完成项被折叠。

## 硬约束

- 不许删除历史数据文件（`subagent-jobs.jsonl`）；只在**显示层**裁剪。
- 不许把 `failed` 从 `status` 里抹掉——用户仍要能看到它失败了。
- 不准用 `any`、不可削弱既有测试断言。
- 不 commit 除非用户要求。

## 已定

- 1 小时窗口做成 **Settings 页面的设置项**，默认 1 小时，可选 6h / 24h / 7d / 全部。
## 实施结果（已完成并验证）

四项改动全部落地，生成者与验证者分离，主 agent 独立复验。

### 代码改动

| 层 | 文件 | 内容 |
| --- | --- | --- |
| 扩展 | `src/job-failure.ts`（新增） | `classifyJobFailure(error?) → { code, summary }`，8 个 code：`turn_budget` / `timeout` / `output_schema` / `no_model` / `runtime_missing` / `inherit_disabled` / `pinned_failed` / `other` |
| 扩展 | `src/workbench-controller.ts:4005-4006` | `needsAttention` 收窄为 `availability !== "ready" \|\| stalled === true` |
| 扩展 | `src/workbench-controller.ts:3997-4002` | `publish()` 在有 `error` 时写入 `failureCode` |
| 扩展 | `src/runtime.ts:108-114, 275-296` | 类型加 `failureCode?`；`settledFailure()` 防 patch 合并继承旧 code |
| 扩展 | `src/index.ts:163,172` | 投影层补 `failureCode` 解构与返回（原本白名单漏掉，字段被静默丢弃） |
| 前端 | `features/live-sessions/subagentHistoryWindow.ts`（新增） | localStorage `mc-subagent-history-window`，默认 `1h`，可选 `6h/24h/7d/all`，save 后广播 `CustomEvent` |
| 前端 | `features/live-sessions/subagentFailure.ts`（新增） | 优先读 `failureCode` → `failureSummary` → `error` 关键词 → `查看错误详情` |
| 前端 | `features/live-sessions/subagentSessions.ts:93-130` | `needsSubagentHandling()` + `filterSubagentHistory()` |
| 前端 | `features/live-sessions/LiveSessionFeatures.tsx` | `todo` 筛选用 `needsSubagentHandling`；计数全部基于 `visibleSubagentItems`；「更早的 N 项已隐藏」折叠组 |
| 前端 | `pages/SettingsPage.tsx` | 设置项「子代理历史显示范围」 |

### 复核中拦下的三个真实问题

1. **`failureCode` 端到端断裂**：`projectLiveConversationSummary`（`index.ts:140`）是白名单解构，
   `failureCode` 不在名单里会被静默丢弃。返回类型是 `Omit<LiveConversationSummary, "messages"|"timeline">`，
   但因为该字段可选，**编译器不报错**——typecheck 全绿而数据已丢。已补。
2. **`extension.test.ts` 假失败**：子代理 shell 带 `PI_SUBAGENT_WORKBENCH_CHILD=1` 导致只过 2/16。
   主 agent 在无该变量环境复验为 16/16。`PI_TRACE_CONTEXT` 另会让 retry 断言失败，同样与改动无关。
3. **过期测试 fixture**：`liveSessionSubagentRail.test.tsx` 两个用例用 `bucket: 'attention'` 但无 `record`，
   表达的是旧语义。按新语义重写 fixture（加 `record: { stalled: true }` / `{ availability: 'unavailable' }`），
   断言**更严格**（新增反向断言），未放宽。

### 验证（主 agent 独立执行，环境已剔除污染变量）

| 项 | 结果 |
| --- | --- |
| `extensions npm run typecheck` | 通过 |
| 扩展单元测试 | **49/49** |
| `extension.test.ts` / `partial-output.test.ts` / `workbench-controller.test.ts` | **16/16 · 9/9 · 46/46（71/71）** |
| 前端 `src/test/` 全量 | **156 文件 / 1526 用例全过** |
| `apps/p2 npm run check` | 通过 |

### 环境备注

前端测试必须用 `apps/dashboard/frontend/node_modules/.bin/vitest`；从仓库根用根
`node_modules/vitest` 会因缺 `jsdom` 失败，不是代码问题。

### 未做

- `maxTurns: 80` 未调整（当前最大失败源，44/116）。用户尚未决定。
- 未构建部署；未 commit。
