export interface UsageTotals {
  inputTokens: number
  outputTokens: number
  cacheReadTokens: number
  cacheWriteTokens: number
  totalTokens: number
  costUsd: number
  inputCostUsd: number
  outputCostUsd: number
  cacheReadCostUsd: number
  cacheWriteCostUsd: number
}

export interface UsageDailyPoint extends UsageTotals {
  date: string
  models: UsageModelSummary[]
}

export interface UsageModelSummary extends UsageTotals {
  key: string
  efforts?: UsageModelSummary[]
  /** Actual weighted cost per million recorded tokens for this period. */
  effectiveUsdPerMillionTokens: number
}

export interface UsageSessionSummary extends UsageTotals {
  key: string
  label: string
  sessionId?: string
  sessionFile?: string
  cwd?: string
}

export interface UsageReport {
  month: string
  timezone: string
  currency: 'USD'
  total: UsageTotals
  daily: UsageDailyPoint[]
  models: UsageModelSummary[]
  sessions: UsageSessionSummary[]
  recordCount: number
}

export interface UsageLimitWindow {
  period: 'five-hour' | 'weekly'
  usedPercent: number
  resetsAt: number | null
  durationMinutes: number | null
}

export interface UsageLimitProviderReport {
  provider: 'codex' | 'claude-code'
  status: 'available' | 'unavailable' | 'error'
  windows: UsageLimitWindow[]
  message?: string
}

export interface UsageLimitsReport {
  checkedAt: number
  providers: UsageLimitProviderReport[]
}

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
