# Live Session 同步带宽优化

## 问题

App / 浏览器打开时下行峰值实测 **5.028 MB/s**（1 秒滑动窗，`/tmp/ws-peak.json`），
弱网下下载不完整导致断连，重连又重下，形成自激循环，用户表现为「连不上」。

正常使用时（p50）只有 3.5 KB/s，所以这不是稳态问题，是**首次连接**问题。

## 实测数据

采样：620 秒，`/api/live-sessions/ws`，本机。

| 指标 | 值 |
| --- | --- |
| 峰值（1s 滑窗） | 5.028 MiB/s |
| 峰值（整数秒桶） | 5.005 MiB/s |
| 全程平均 | 17.2 KiB/s |
| p50 | 3.5 KB/s |
| p99 | 198 KB/s |

峰值那一秒的构成：**99.4% 是 `live_session_snapshot`**。5 个会话的快照挤在同一秒下发：
1.78 MB + 1.73 MB + 1.16 MB + 0.56 MB（838 / 636 / 539 / 207 条 entries）。

## 根因

1. **建连即全量**：`acceptWebSocket()` 对 `registry.list()` 里**每一个**会话都发一份完整 detail，
   而用户只看其中一个。
2. **冗余字段**：同一份内容被存 3–4 遍。单快照 1.78 MB 的构成：
   `agent_end` 486 KB（`messages` 整个数组）、`turn_end` 451 KB（`message` + `toolResults`）、
   `message_end` 440 KB、`tool_execution_end` 307 KB。
3. **流式发累积全文**：`message_update` 每 token 携带整段回复，单条长回复累计 O(L²)。
4. **合并造成序号空洞**：原合并逻辑在 sequence 已分配后丢帧，dashboard 端要求
   `sequence === prev + 1`（`registry.ts:305`），空洞触发 `sendResync` → 重发全量快照。

第 4 条是「弱网不可用」的直接原因：**卡顿本身会制造 1–2 MB 的重传**。

## 参照产品

Telegram / Slack / Discord / Cursor Cloud Agents / Hermes 的做法一致：

- 列表接口只给摘要，不含正文（Slack `conversations.list` 不含消息）
- 单个会话才拉正文，且按轮次/游标分页（Discord `before/after/around` + limit 1–100）
- 流式一律发 delta（Claude `content_block_delta`；Cursor SSE `assistant{text}` 为增量）
- 重连带游标，补不了就明确要求重拉快照（Hermes `(epoch, seq)` → `snapshot_required`；
  Cursor `Last-Event-ID`，超窗返回 `410 stream_expired` 回落 REST）

WorkBuddy 只公开了 UI 层懒加载（侧边栏分组、默认只显示部分、「查看更多」展开），
未公开同步协议。

## 分级：用户打开 App 想看到什么

| 级别 | 内容 | 依据 |
| --- | --- | --- |
| 第一屏（一个 RTT 内） | 会话列表：标题、状态、最近活动、是否等我审批 | Telegram `getDialogs`、Slack `conversations.list` |
| 第二帧（~100ms） | 当前打开那一个会话的最近若干轮 | Cursor：流不回放历史 run |
| 按需（点击/滚动） | 更早轮次、工具完整输出、subagent 详情 | Discord `before` 分页 |
| 完全不必传 | 非当前会话的正文 | 全部样本一致 |

## 改动计划

### 已完成

| # | 改动 | 位置 |
| --- | --- | --- |
| 1 | 流式事件按 key 节流 1 秒，**flush 时才分配 sequence**，消除序号空洞 | `pi-tsien-live-session/src/index.ts` |
| 2 | 无稳定 ID 时不参与合并、立即发送（避免不同消息互相覆盖） | 同上 |
| 3 | `agent_end` 不发 `messages` 全文；`turn_end` 不发 `message`/`toolResults`/`entries` | `src/payload.ts` |
| 4 | 建连只对订阅的会话发 snapshot；`subscribe_session` / `unsubscribe_session`；事件按订阅过滤；未订阅客户端退化为全量广播 | `backend/routes/live-sessions.ts` |
| 5 | 前端握手声明当前会话（从 URL 读取），切换会话时重新订阅、不重连 | `frontend/.../useLiveSessions.ts` |
| 6 | 快照只带最近 120 条 entries（`DEFAULT_SNAPSHOT_TAIL_ENTRIES`），带 `entriesTruncated` / `totalEntries`；新增 `GET /:id/entries?before=&limit=` 分页端点 | `backend/live-sessions/registry.ts`、`routes/live-sessions.ts` |
| 7 | 快照变短时前端保留已加载的更早前缀（`snapshotStartIndex` 对齐），避免用户历史被抹掉 | `frontend/src/store/liveSessionsSlice.ts` |
| 8 | 旧客户端（无 `session` 参数）恢复「建连发全部快照」的兼容语义 | `routes/live-sessions.ts` |

### 效果

| 阶段 | 建连字节数 |
| --- | --- |
| 改动前 | 4.98 MB（4 个会话全量） |
| 只订阅当前会话 | 1.70 MB |
| + payload 裁剪 | 0.81 MB |
| + 120 条窗口 | **0.24 MB** |

降幅 95%，对应峰值 5.03 MB/s → 约 0.25 MB/s。

| 9 | 旁栏状态在订阅过滤下停更→新增 `summary_changed` 轻量广播（绕过订阅过滤） | `registry.ts:329`、`routes/live-sessions.ts:830` |
| 10 | 向上滚动自动加载更早条目（保持滚动位置、不破坏自动贴底） | `frontend/.../useEarlierEntries.ts` |
| 11 | WebSocket 消息压缩（`perMessageDeflate`，threshold 1024，level 1，保留上下文复用） | `backend/ws-compression.ts` |
| 12 | `message_update` 改发 delta：去 `partial` 副本 → 去 `message` 全文，三端同步改 | 扩展 `payload.ts`、Web `streamMessage.ts`、Android `LiveProtocol.kt` |
| 13 | 服务端 registry 也累计 delta（`foldMessageUpdate` + `replayableEntry`），修复生成中刷新丢失正文 | `registry.ts:138-168` |

### 流式字节降幅（一条 10000 字回复、20 次更新）

| 阶段 | 字节 |
| --- | --- |
| 原始（全文 + `partial` 副本） | 210,000 字符 |
| 剥离 `partial` | 105,000（-50%） |
| 纯 delta | 10,500（**-95%**） |
| 再叠加压缩 | 约 2,625 |

### 待定

| # | 改动 | 说明 |
| --- | --- | --- |
| 14 | `live_feature_snapshot` 每 250ms 重发全量（占总量 16.8%） | 同类问题（应发增量），改动面小，尚未做 |
| 15 | 增量续传（reconnect cursor） | 断线后仍整份重拉；Hermes 用 `(epoch, seq)` 游标 |

### 契约三态（订阅模式）

| `subscription` | 建连快照 | 增量事件 |
| --- | --- | --- |
| `null`（旧客户端，如 Android） | 全部会话 | 全部 |
| `"<id>"`（新前端） | 仅该会话 | 仅该会话 |
| `listOnly`（显式退订） | 无 | 无，仅列表 |

## 验收标准

- 带 `?session=X` 建连：首帧字节数从 5.2 MB 降到 < 100 KB
- 不带参数建连：只收摘要列表，不发 snapshot
- 未升级的客户端（无订阅）：行为不变，仍收全部
- 现有测试全通过

## 不做的事

- 不裁剪 `thinking` 文本：`LiveSessionPage.tsx:852-860` 用 `thinking.trim()` 决定是否渲染，
  清空会让思考内容从 UI 消失，属可见数据。
- 不裁剪 `tool_execution_end.result`：`LiveSessionPage.tsx:964` 把它渲染成用户可展开的工具输出。