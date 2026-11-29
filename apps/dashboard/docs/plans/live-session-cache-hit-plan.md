# Live 会话标题显示缓存命中率 — 实施契约

目标：Live Pi 侧边栏每一行标题旁直接看到缓存命中率，一眼判断这个会话的 prompt cache 是否在正常工作。

用户原话要的东西，都做进同一处（2026-11-28 修订：展示层不再用全站数字，只保留两个会话级百分比，节约空间）：

1. **最新会话缓存命中率** = 该会话账本里最后一条带 usage 的记录（最近一轮请求）的命中率。
2. **本会话历史平均命中率** = 该会话全部记录的累计命中率。

展示只给比例数字（形如 `97.0%`），不显示 token 数与轮数。全站历史平均仍在接口里返回（保留给未来的汇总视图），但**侧边栏 UI 不显示它**。

## 口径（与既有的 Token Cost 页面一致，不要另立算法）

数据源：dashboard 用量账本 `PI_DASH_USAGE_DIR`（默认 `<agent dir>/token-usage`）下的 `YYYY-MM.jsonl`，每行一条记录，字段为 `inputTokens / cacheReadTokens / cacheWriteTokens / sessionId / at / ...`。

```
promptTokens = inputTokens + cacheReadTokens + cacheWriteTokens
hitPercent   = promptTokens > 0 ? cacheReadTokens / promptTokens * 100 : null
```

`promptTokens === 0` 时命中率是 `null`（"无数据"），不能当 0% 显示。

## 后端契约

新增文件 `backend/cache-stats.ts`，导出：

```ts
export interface CacheHitRatio {
  cacheReadTokens: number
  promptTokens: number
  /** null = 该范围内没有可用记录 */
  hitPercent: number | null
  /** 计入的账本记录条数 */
  turns: number
}

export interface SessionCacheHit {
  sessionId: string
  /** 最近一轮；从未有过记录时为 null */
  latest: CacheHitRatio | null
  /** 该会话累计 */
  cumulative: CacheHitRatio
  /** 最近一条记录的时间戳（epoch ms），无记录为 0 */
  lastAt: number
}

export interface CacheHitStats {
  /** 全站全部月份累计 */
  global: CacheHitRatio
  /** 本月累计（YYYY-MM，按 dashboard 时区） */
  month: string
  monthHit: CacheHitRatio
  /** key = pi sessionId */
  sessions: Record<string, SessionCacheHit>
  generatedAt: number
  /**
   * true = 历史文件还没扫完，global/monthHit 只是已读到的部分。
   * 前端在 partial 时显示"统计中…"，不要显示一个假的低值。
   */
  partial: boolean
  /** 已经纳入统计的账本文件（相对 storageDirectory 的文件名） */
  scannedFiles: string[]
}
```

实现要求（性能是硬约束，别用 `UsageLedger.getReport`，那个把全部记录留在内存里，四个月峰值 1.2GB）：

- 流式逐行读 jsonl（`createReadStream` + `readline`），只累加计数和一个按 `sessionId` 聚合的小 Map；**不要把记录本身留在内存里**。
- 按文件维护已读字节游标：账本是 append-only，后续刷新只从上次的字节偏移继续读，增量更新每个会话的 `cumulative` 和 `latest`。文件变小（被轮转/重写）时该文件从头重扫。
- 服务实例懒启动：首次需要时在后台扫，`getStats()` 立刻返回当前快照（未扫完就是 `partial: true`）。不要阻塞 dashboard 启动，也不要在请求路径上同步扫 300MB。
- 刷新节流：距上次刷新不足 20 秒就直接返回缓存快照；超过则触发一次增量 tail（只有新追加的字节，很便宜）。
- 单文件尾部可能有半行（正在写），读到的最后一个换行之后的残片要留到下一次拼接，不能当坏行丢掉，也不能解析失败就整体报错。
- 解析失败的坏行直接跳过（账本里实测有 24 行坏记录），不要抛。

路由：在 `backend/routes/usage.ts` 中新增 `GET /api/usage/cache-hit`，返回 `CacheHitStats`。不需要改 `backend/server.ts`，用 `options.ledger.storageDirectory` 和 `options.ledger.timezone` 构造单例服务。
查询参数可选 `month=YYYY-MM` 覆盖默认本月；非法月份返回 400 `invalid_usage_query`（与 `/api/usage` 保持一致）。

新增接口类型（前后端共用，加在 `shared/src/usage.ts` 末尾，名字就用上面四个）。

## 前端契约

- `frontend/src/features/live-sessions/api.ts`：`liveSessionApi.cacheHit()` → `GET /api/usage/cache-hit`，返回上面的 `CacheHitStats`。
- 新增 `frontend/src/features/live-sessions/useLiveSessionCacheHit.ts`：取一次 + 每 30 秒刷新（页面可见时），失败静默降级（返回 `undefined`，行内不显示徽标，不影响会话列表）。
- `frontend/src/features/live-sessions/LiveSessionsList.tsx`：
  - 行标题（`line 1 — title` 那段）标题文字**紧跟其后**放一个小徽标，例如 `⚡97%`：
    - 主数字 = 该会话 `latest.hitPercent`；
    - 没有 `latest` 或为 null 时不显示徽标（不要画 `--`）；
    - 徽标 `title` 提示只用两行，只给百分比：`最近一轮 97.0%`、`本会话累计 96.2%`。**不要出现全站平均，也不要带 prompt tokens 数与轮数。**
    - 配色沿用现有语义色：`>= 90` 用 `text-ok`，`70–90` 用 `text-warn`，`< 70` 用 `text-danger`，底色 `bg-bg-hover` 之类的中性底，不要新造颜色。
    - 尺寸与现有的 `text-2xs` 徽标一致（参考同行「子 Agent · 工作中」「待应答 N」的写法），`shrink-0`，**徽标必须常驻**，不能加 `md:group-hover:hidden` / `md:group-focus-within:hidden`（加了会让 title 提示一悬停就消失，读不到）。
  - 侧边栏标题 `会话 <count>` 后面**不加**任何命中率徽标（用户明确要求不要全站数字）。
  - 移动端不要新增横向溢出：徽标 `shrink-0`，长标题本来就 `truncate`。

## 测试与验收

- `backend/__tests__/cache-stats.test.js`：临时目录造三月账本（含一个半行、一个坏行、一个 `promptTokens=0` 的记录、同一会话多轮），断言 `global`/`monthHit`/`sessions[x].latest`/`cumulative`；再断言第二次 `getStats()` 只读新增字节且数值仍在增长。
- `frontend/src/test/liveSessionCacheHit.test.tsx`（**新文件**）：mock `fetch` 返回固定 `CacheHitStats`，断言 ①行内出现 `97%` 徽标且 `title` 只有两个百分比、不含全站平均、不含 token 数不轮数；②`latest.hitPercent === null` 的行没有徽标；③表头不渲染全站命中率徽标；④`partial: true` 时 `global` 仍返回但 UI 无变化（全站数字不上屏）。
- 不得修改 `frontend/src/test/liveSessionsSidebar.test.tsx`（有用户未提交的改动）。
- 通过：`npm run typecheck:backend`、`cd frontend && npx tsc -b --noEmit`、`npx vitest run --config vitest.backend.config.js backend/__tests__/cache-stats.test.js`、`cd frontend && npx vitest run src/test/liveSessionCacheHit.test.tsx`，以及既有 `backend/__tests__/usage-ledger.test.js` 不回归。

## 不在本次范围

- Android / iOS 客户端的命中率展示。
- 命中率告警、历史曲线、按模型拆分（Token Cost 页已有）。