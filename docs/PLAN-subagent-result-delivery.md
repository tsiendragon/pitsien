# 计划：子代理结果直接回注主 agent，不再让主 agent 轮询

## 问题（有证据）

主 agent 反复调用 `subagent_results`，其中大量是 `wait`：

| 会话 | subagent_results 调用 | 其中 wait |
| --- | --- | --- |
| 2026-11-29T07-28-58-729Z_01a22635 | 489 | 234 |
| 2026-12-02T05-34-54-803Z_01a2353f | 200 | — |

（统计方式：`grep -c '"subagent_results"' <session>.jsonl` + 解析 tool call 的 `mode` 字段。）

原因不是模型不听话，而是我们自己写的话把它引过去的：

1. `extensions/packages/pi-tsien-subagent-workbench/src/index.ts:1363`
   完成通知正文：`Result is ready; collect it with subagent_results.`
   —— 通知本身在命令主 agent 去查一次。
2. `src/index.ts:1632`、`:1791` 的提交回执：
   `Track or collect it with subagent_results.` 同样在教它去查。
3. `~/.pi/agent/rules/main.md`「委派后等待，不要轮询」段仍要求
   `subagent_results(mode:"wait", timeoutMs: 300000)`，与生成产物 `AGENTS.md`
   里的「默认不 wait、结束本轮」直接矛盾。子代理规则源与生成产物不同步。

## 目标

子代理跑完，结果（含产物路径、失败诊断）**随完成通知直接进主 agent 上下文**；
主 agent 只做判断与验收，不需要为拿结果再发起一次工具调用。
`subagent_results` 退化为按需补充查询（部分输出、历史 workId、评分前复核）。

## 改动（两个互不依赖的子任务）

### A. workbench：通知正文携带结果（`extensions/packages/pi-tsien-subagent-workbench`）

- `completionSummary()` 在 `job.output` 存在时把结果正文放进通知，
  按既有 `boundedToolOutput`/字符预算截断，保留产物路径与可复现命令。
- 去掉 `collect it with subagent_results` 措辞；只在**需要额外动作**时提工具
  （如失败恢复建议、部分输出用 `includePartial`）。
- `subagent_start` / `subagent_workflow` 的后台提交回执同样去掉
  `Track or collect it with subagent_results.`，改为「完成会自动唤起你并带回结果」。
- 验收：`extensions` 下 `npm run typecheck` 通过；
  `node --import tsx --test test/*.test.ts packages/*/test/*.test.ts` 通过；
  新增/更新的单测覆盖「完成通知包含 output」「回执不含 collect 措辞」。

### B. 规则源：main.md 与实际行为对齐（`~/.pi/agent/rules/main.md`）

- 「委派后等待，不要轮询」改为「委派后结束本轮，结果随完成通知回来」。
- 期待结果时不再示范 `timeoutMs: 300000`。
- 保留：wait 只在下一步动作必须依赖该结果时用；wait 返回 pending 就结束本轮。
- 验收：`python3 ~/.pi/agent/rules/build.py` 后，`~/.pi/agent/AGENTS.md` 中
  不再出现 `timeoutMs: 300000` 与「委派后等待，不要轮询」，且与
  `~/.pi/agent/rules/main.md` 语义一致（grep 校验）。

### C. context-slim：保留节流作为兜底（`extensions/packages/pi-tsien-context-slim`）

- 不改逻辑。A/B 生效后，90 秒同 workId 节流只用于挡住异常回退行为。
- 可选增强（本轮不做，记入 carry-over）：`wait` 首次调用也直接回
  「结果会自己回来，先结束本轮」。

## 依赖与顺序

- A 与 B 互不依赖，可并行；C 不动。
- A 改完需要 `/reload` 或重启 pi 才生效（extensions 从源码加载，无需构建）。
- B 改完需要重跑 build.py 才影响下一轮系统提示。

## 产物路径

- `extensions/packages/pi-tsien-subagent-workbench/src/index.ts`
- `extensions/packages/pi-tsien-subagent-workbench/test/completion-delivery.test.ts`（新增）
- `~/.pi/agent/rules/main.md` → `~/.pi/agent/AGENTS.md`（生成）