/**
 * Live 会话缓存命中率：流式增量读取用量账本 (<dir>/YYYY-MM.jsonl)。
 * 口径：promptTokens = input + cacheRead + cacheWrite；hit = cacheRead / prompt（prompt=0 → null）。
 * 只保留计数（按文件 × sessionId），不保留记录本身。
 */
import { createReadStream } from 'node:fs'
import { readdir, stat } from 'node:fs/promises'
import path from 'node:path'
import { dateInTimezone } from './usage-ledger.js'
import type { CacheHitRatio, CacheHitStats, SessionCacheHit } from '../shared/src/usage.js'

export type { CacheHitRatio, CacheHitStats, SessionCacheHit }

export const CACHE_STATS_REFRESH_MS = 20_000
const LEDGER_FILE = /^(\d{4}-\d{2})\.jsonl$/
const NEWLINE = 0x0a

interface Counts { cacheRead: number; prompt: number; turns: number }
interface SessionAcc extends Counts { latestAt: number; latest: Counts | null; lastAt: number }
interface FileState {
  /** 已读到的字节位置（包含 carry） */
  cursor: number
  /** 最后一个换行之后的半行残片，等下次拼接 */
  carry: Buffer
  total: Counts
  sessions: Map<string, SessionAcc>
}

const emptyCounts = (): Counts => ({ cacheRead: 0, prompt: 0, turns: 0 })
const num = (value: unknown): number => (typeof value === 'number' && Number.isFinite(value) ? value : 0)

function ratio(counts: Counts): CacheHitRatio {
  return {
    cacheReadTokens: counts.cacheRead,
    promptTokens: counts.prompt,
    hitPercent: counts.prompt > 0 ? (counts.cacheRead / counts.prompt) * 100 : null,
    turns: counts.turns,
  }
}

function addTo(target: Counts, cacheRead: number, prompt: number, turns = 1): void {
  target.cacheRead += cacheRead
  target.prompt += prompt
  target.turns += turns
}

/** 仅裁剪返回的 sessions；global/monthHit 始终是全量口径。 */
export interface CacheHitFilter {
  /** 只返回这些 sessionId */
  sessionIds?: readonly string[]
  /** 只返回最近 N 天内有记录的会话（sessionIds 非空时忽略） */
  recentDays?: number
}

export const CACHE_HIT_MAX_SESSION_IDS = 200
export const CACHE_HIT_MAX_ID_LENGTH = 200
export const CACHE_HIT_DEFAULT_RECENT_DAYS = 30

/** 解析 ?sessions=a,b,c；空/非法/超限一律返回 undefined（按无参处理，不报错）。 */
export function parseSessionsParam(raw: unknown): string[] | undefined {
  if (typeof raw !== 'string' || raw.length === 0) return undefined
  try {
    // Decode each comma-separated part again because the frontend double-encodes IDs,
    // allowing IDs that contain commas to survive Express's query-string decoding.
    // If any part is invalid percent-encoding, the outer catch returns undefined for all.
    const ids = raw.split(',').map(part => decodeURIComponent(part))
    if (ids.length === 0 || ids.length > CACHE_HIT_MAX_SESSION_IDS) return undefined
    if (ids.some(id => id.length === 0 || id.length > CACHE_HIT_MAX_ID_LENGTH)) return undefined
    return [...new Set(ids)]
  } catch {
    return undefined
  }
}

export class CacheHitStatsService {
  private readonly files = new Map<string, FileState>()
  private readonly scanned: string[] = []
  private refreshing?: Promise<void>
  private lastRefreshAt = 0
  private started = false
  private initialDone = false

  constructor(
    private readonly storageDirectory: string,
    private readonly timezone: string,
    private readonly now: () => number = Date.now,
  ) {}

  /** 首次调用后台扫描并立刻返回 partial 快照；之后 20s 内返回缓存，否则增量 tail 后返回。 */
  async getStats(month?: string, filter: CacheHitFilter = {}): Promise<CacheHitStats> {
    if (!this.started) {
      this.started = true
      void this.refresh()
    } else if (this.initialDone && !this.refreshing && this.now() - this.lastRefreshAt >= CACHE_STATS_REFRESH_MS) {
      await this.refresh()
    }
    return this.snapshot(month, filter)
  }

  /** 触发一次（增量）刷新；已有刷新在途则复用。 */
  refresh(): Promise<void> {
    if (this.refreshing) return this.refreshing
    const run = this.refreshNow().finally(() => {
      if (this.refreshing === run) this.refreshing = undefined
    })
    this.refreshing = run
    return run
  }

  private async refreshNow(): Promise<void> {
    try {
      let names: string[] = []
      try {
        names = (await readdir(this.storageDirectory)).filter(name => LEDGER_FILE.test(name)).sort()
      } catch { /* 目录不存在：空统计 */ }
      for (const gone of [...this.files.keys()]) {
        if (!names.includes(gone)) this.dropFile(gone)
      }
      for (const name of names) {
        try {
          await this.tailFile(name)
        } catch { /* 单文件读失败不影响其它文件 */ }
      }
    } finally {
      this.initialDone = true
      this.lastRefreshAt = this.now()
    }
  }

  private dropFile(name: string): void {
    this.files.delete(name)
    const index = this.scanned.indexOf(name)
    if (index >= 0) this.scanned.splice(index, 1)
  }

  private async tailFile(name: string): Promise<void> {
    const file = path.join(this.storageDirectory, name)
    let size: number
    try {
      size = (await stat(file)).size
    } catch {
      this.dropFile(name)
      return
    }
    let state = this.files.get(name)
    if (state && size < state.cursor) {
      this.dropFile(name) // 被轮转/重写：从头重扫
      state = undefined
    }
    if (!state) {
      state = { cursor: 0, carry: Buffer.alloc(0), total: emptyCounts(), sessions: new Map() }
      this.files.set(name, state)
    }
    if (size > state.cursor) {
      const target = state
      const start = state.cursor
      let carry = state.carry
      let read = 0
      try {
        for await (const chunk of createReadStream(file, { start, end: size - 1 }) as AsyncIterable<Buffer>) {
          read += chunk.length
          let from = 0
          let index = chunk.indexOf(NEWLINE, from)
          while (index >= 0) {
            const line = carry.length > 0 ? Buffer.concat([carry, chunk.subarray(from, index)]) : chunk.subarray(from, index)
            carry = Buffer.alloc(0)
            this.ingestLine(target, line)
            from = index + 1
            index = chunk.indexOf(NEWLINE, from)
          }
          if (from < chunk.length) carry = Buffer.concat([carry, chunk.subarray(from)])
        }
      } finally {
        target.cursor = start + read
        target.carry = carry
      }
    }
    if (!this.scanned.includes(name)) {
      this.scanned.push(name)
      this.scanned.sort()
    }
  }

  private ingestLine(state: FileState, line: Buffer): void {
    if (line.length === 0) return
    let value: unknown
    try {
      value = JSON.parse(line.toString('utf8'))
    } catch {
      return // 坏行跳过
    }
    if (!value || typeof value !== 'object') return
    const record = value as Record<string, unknown>
    const prompt = num(record.inputTokens) + num(record.cacheReadTokens) + num(record.cacheWriteTokens)
    const cacheRead = num(record.cacheReadTokens)
    const at = num(record.at)
    addTo(state.total, cacheRead, prompt)
    const sessionId = typeof record.sessionId === 'string' ? record.sessionId : ''
    if (!sessionId) return
    let session = state.sessions.get(sessionId)
    if (!session) {
      session = { ...emptyCounts(), latestAt: -1, latest: null, lastAt: 0 }
      state.sessions.set(sessionId, session)
    }
    addTo(session, cacheRead, prompt)
    if (at >= session.latestAt) {
      session.latestAt = at
      session.lastAt = at
      session.latest = { cacheRead, prompt, turns: 1 }
    }
  }

  private snapshot(month?: string, filter: CacheHitFilter = {}): CacheHitStats {
    const now = this.now()
    const targetMonth = month || dateInTimezone(now, this.timezone).slice(0, 7)
    const global = emptyCounts()
    const sessions = new Map<string, SessionAcc>()
    for (const state of this.files.values()) {
      addTo(global, state.total.cacheRead, state.total.prompt, state.total.turns)
      for (const [id, part] of state.sessions) {
        let merged = sessions.get(id)
        if (!merged) {
          merged = { ...emptyCounts(), latestAt: -1, latest: null, lastAt: 0 }
          sessions.set(id, merged)
        }
        addTo(merged, part.cacheRead, part.prompt, part.turns)
        if (part.latest && part.latestAt >= merged.latestAt) {
          merged.latestAt = part.latestAt
          merged.lastAt = part.lastAt
          merged.latest = part.latest
        }
      }
    }
    const monthState = this.files.get(`${targetMonth}.jsonl`)
    const out: Record<string, SessionCacheHit> = {}
    const wanted = filter.sessionIds && filter.sessionIds.length > 0 ? new Set(filter.sessionIds) : undefined
    const since = !wanted && filter.recentDays !== undefined ? now - filter.recentDays * 86_400_000 : undefined
    for (const [sessionId, acc] of sessions) {
      if (wanted && !wanted.has(sessionId)) continue
      if (since !== undefined && acc.lastAt < since) continue
      out[sessionId] = {
        sessionId,
        latest: acc.latest ? ratio(acc.latest) : null,
        cumulative: ratio(acc),
        lastAt: acc.lastAt,
      }
    }
    return {
      global: ratio(global),
      month: targetMonth,
      monthHit: ratio(monthState ? monthState.total : emptyCounts()),
      sessions: out,
      generatedAt: now,
      partial: !this.initialDone,
      scannedFiles: [...this.scanned],
    }
  }
}
