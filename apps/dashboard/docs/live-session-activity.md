# Live 会话「最近活动」指标

状态：实现中（分支 `feat/live-session-activity`，仅 Web 端）

## 为什么需要

会话列表只能看到状态（`工作中` / `等待输入`）和 `lastActivityAt` 的相对时间。
`lastActivityAt` 只记录 bridge 事件到达时间，且心跳**故意不刷新**它（`registry.ts`），
所以它只能回答「静默多久」，回答不了「正常推进 / 在等子代理 / 卡住了」。

## 指标定义

对每个 live session 取最近一次被观测到的活动：

| 字段 | 含义 |
| --- | --- |
| `at` | 该活动发生（或最后心跳）的时间，epoch ms |
| `kind` | `message` / `tool` / `subagent` / `background` / `idle` |
| `label` | 单行描述：`bash · python3 verify.py`、`子代理运行中 ×2` |
| `waitingOn` | 该会话当前等待的未结束子代理数量 |
| `busy` | 最新来源是否仍在推进（落盘的 transcript 活动一律为 `false`） |

它不是「会话总耗时」，也不是「当前模型请求耗时」，只是最近一次可观测活动的快照。

## 数据来源与优先级

1. **transcript 尾部反向有界扫描**：窗口从 64KB 起、上限 4MB，按 `size+mtime` 记忆化，
   取最近一条 assistant 消息或 tool 结果。`background_command_*` 记为 `kind=background`
   （只反映「发起过后台命令」，执行状态以扩展桥接快照为准）。
2. **子代理**：`~/.pi/agent/subagent-jobs.jsonl`。ledger 行（含 `sessionId` + `workId` +
   `status`）用于归属与 `waitingOn` 计数；心跳行（`event=heartbeat`，含 `busy`）判断是否
   仍在推进，心跳超过 60 秒未更新即过期，不计入 `busy` 或 `waitingOn`。
3. **合并**：取 `at` 最大者；子代理心跳比 transcript 新且 `busy` 时以子代理为准。

`kind=idle` 保留以备将来表示「已知空闲」，当前不生成。

## 「疑似卡住」判定（客户端）

- `busy == true` 且距今超过 **10 分钟** → 追加 `· 可能卡住`
- `busy == false` 且超过 **30 分钟**，但会话 `status` 仍是 `running` → 追加 `· 可能卡住`
- 会话 idle 且 `waitingOn > 0` 时豁免：等待子代理是正常推进

阈值是启发式，文案用「可能」，不当成故障断言。判定放前端：后端只给事实快照，
阈值调整不需要重新发布接口。

## API 契约

`GET /api/live-sessions/activity`（鉴权与 `/api/live-sessions` 一致）

```json
{
  "at": 1795887155410,
  "sessions": {
    "01a220bd-...": {
      "at": 1795887155410,
      "kind": "subagent",
      "label": "子代理运行中 ×2",
      "waitingOn": 2,
      "busy": true
    }
  }
}
```

- 无活动的会话直接省略，不补零值。
- 尾部扫描有界 + `size+mtime` 记忆化；ledger 同样带 mtime 记忆化，禁止每次请求整文件重解析。
- ledger 缺失/损坏行静默跳过，接口不能因此失败，更不能影响 `/api/live-sessions`。

## 展示形态

会话行新增一行次要文本：

```
最近活动：bash · python3 verify.py · 3 分钟前
最近活动：子代理运行中 ×2（等 2 个子代理） · 45 秒前
最近活动：暂无
```

无记录时显示 `暂无`，**不**退化成 `0 分钟前`，避免把「没有数据」当成「刚刚活动过」。

## 约束

- 只读：不写任何 session 文件，不改 transcript。
- 失败静默：拿不到数据时列表照常显示，不弹错误。
- 不改 `lastActivityAt` 的既有语义。

## 与缓存命中率徽标的关系

列表行已有的 `⚡xx%` 徽标读 usage ledger（`backend/cache-stats.ts`），口径是「最近一次
计费请求」的 `cacheRead/(input+cacheRead+cacheWrite)`。本次不引入第二套缓存读数：
旧实现里从 transcript 反扫 cache usage 的方案不再需要（ledger 已覆盖足够多会话）。
若将来要降低新会话的延迟，让 `cache-stats.ts` 在 ledger 未命中时回退反扫即可。

## 范围

本次只做 Web 端。Android（`android/.../LiveActivityDisplay.kt`）暂不做，避免两处判定漂移；
若要补，直接复用本文口径。