/**
 * Latest observable activity for each live session.
 *
 * Transcripts can be hundreds of megabytes, so each one is scanned backwards in
 * bounded windows and memoized by size+mtime. The subagent ledger is read once
 * per collection (and only re-parsed when it changes), then shared by all
 * sessions. The ledger retains parsed state and a byte offset so appends only
 * require parsing complete newly appended rows. Every reader is deliberately
 * best-effort: activity is auxiliary UI state and must never make the
 * live-session list unavailable.
 */
import {
  closeSync,
  existsSync,
  openSync,
  readSync,
  statSync,
} from 'fs'
import { join } from 'path'
import type { LiveSessionActivity } from '../../shared/src/live-sessions.js'
import { agentDir } from '../env-file.js'

const INITIAL_WINDOW_BYTES = 64 * 1024
const MAX_WINDOW_BYTES = 4 * 1024 * 1024
const WINDOW_GROWTH = 4
const TRANSCRIPT_CACHE_LIMIT = 256
const LEDGER_CACHE_LIMIT = 16
const OPEN_STATUSES = new Set(['queued', 'running', 'paused'])
export const LEDGER_HEARTBEAT_STALE_MS = 60_000
const BACKGROUND_TOOLS = new Set(['background_command_start', 'background_command_output'])

export type LiveSessionActivityEntry = LiveSessionActivity

export interface LiveSessionActivitySource {
  sessionId: string
  sessionFile?: string
}

export interface LiveSessionActivityOptions {
  /** Directory containing subagent-jobs.jsonl; primarily for tests. */
  ledgerDir?: string
  /** Alias for ledgerDir, matching the agentDir terminology. */
  agentDir?: string
}

function record(value: unknown): Record<string, unknown> | undefined {
  return value && typeof value === 'object' && !Array.isArray(value)
    ? value as Record<string, unknown>
    : undefined
}

function stringValue(value: unknown): string | undefined {
  return typeof value === 'string' && value.length > 0 ? value : undefined
}

function timestampOf(value: unknown): number | undefined {
  if (typeof value === 'number' && Number.isFinite(value) && value > 0) return value
  const raw = stringValue(value)
  if (!raw) return undefined
  const parsed = Date.parse(raw)
  return Number.isFinite(parsed) && parsed > 0 ? parsed : undefined
}

/** One printable line, clipped by Unicode code point so labels stay small and valid. */
function clip(value: string, limit: number): string {
  return Array.from(value.replace(/\s+/g, ' ').trim()).slice(0, limit).join('')
}

function toolDetail(value: unknown): string {
  const direct = stringValue(value)
  if (direct) return direct
  const args = record(value)
  if (!args) return ''
  for (const key of ['command', 'path', 'filePath', 'taskId']) {
    const detail = stringValue(args[key])
    if (detail) return clip(detail, 50)
  }
  return ''
}

function toolArguments(value: Record<string, unknown>): unknown {
  const args = value.arguments ?? value.input ?? value.args
  if (typeof args !== 'string') return args
  try { return JSON.parse(args) as unknown } catch { return args }
}

function toolActivity(
  nameValue: unknown,
  args: unknown,
  at: number,
): LiveSessionActivityEntry | undefined {
  const name = stringValue(nameValue)
  if (!name) return undefined
  const detail = toolDetail(args)
  return {
    at,
    kind: BACKGROUND_TOOLS.has(name) ? 'background' : 'tool',
    label: clip(`${name}${detail ? ` · ${detail}` : ''}`, 60),
    waitingOn: 0,
    busy: false,
  }
}

function messageActivity(text: string, at: number): LiveSessionActivityEntry | undefined {
  const label = clip(text, 50)
  if (!label) return undefined
  return { at, kind: 'message', label, waitingOn: 0, busy: false }
}

/** All observable rows in one JSONL entry, in their append/content order. */
function activitiesOf(entry: Record<string, unknown>): LiveSessionActivityEntry[] {
  if (entry.type === 'toolCall') {
    const at = timestampOf(entry.timestamp) ?? 0
    const activity = toolActivity(entry.name ?? entry.toolName, toolArguments(entry), at)
    return activity ? [activity] : []
  }
  if (entry.type !== 'message') return []
  const message = record(entry.message)
  if (!message) return []
  const at = timestampOf(message.timestamp) ?? timestampOf(entry.timestamp) ?? 0
  if (message.role === 'toolResult') {
    const activity = toolActivity(message.toolName, toolArguments(message), at)
    return activity ? [activity] : []
  }
  if (message.role !== 'assistant') return []
  const content = Array.isArray(message.content) ? message.content : []
  const result: LiveSessionActivityEntry[] = []
  for (const rawPart of content) {
    if (typeof rawPart === 'string') {
      const activity = messageActivity(rawPart, at)
      if (activity) result.push(activity)
      continue
    }
    const part = record(rawPart)
    if (!part) continue
    if (part.type === 'toolCall') {
      const activity = toolActivity(part.name ?? part.toolName, toolArguments(part), at)
      if (activity) result.push(activity)
    } else if (part.type === 'text') {
      const text = stringValue(part.text)
      if (text) {
        const activity = messageActivity(text, at)
        if (activity) result.push(activity)
      }
    }
  }
  return result
}

function readRange(fd: number, start: number, length: number): Buffer {
  const buf = Buffer.allocUnsafe(length)
  let done = 0
  while (done < length) {
    const n = readSync(fd, buf, done, length - done, start + done)
    if (n <= 0) break
    done += n
  }
  return done === length ? buf : buf.subarray(0, done)
}

/** Position just after the last newline, so a half-written trailing row is ignored. */
function completeRowsLength(buf: Buffer): number {
  const idx = buf.lastIndexOf(10)
  return idx >= 0 ? idx + 1 : 0
}

/** Newest assistant/tool activity within the bounded transcript tail. */
export function readLatestSessionActivity(sessionFile: string): LiveSessionActivityEntry | undefined {
  if (!sessionFile || !existsSync(sessionFile)) return undefined
  let size = 0
  try { size = statSync(sessionFile).size } catch { return undefined }
  if (size <= 0) return undefined

  let fd: number
  try { fd = openSync(sessionFile, 'r') } catch { return undefined }
  try {
    let window = Math.min(INITIAL_WINDOW_BYTES, size)
    for (;;) {
      const start = Math.max(0, size - window)
      const buf = readRange(fd, start, size - start)
      const lines = buf.subarray(0, completeRowsLength(buf)).toString('utf8').split('\n')
      let best: LiveSessionActivityEntry | undefined
      for (let i = start > 0 ? 1 : 0; i < lines.length; i += 1) {
        const line = lines[i].trim()
        if (!line) continue
        let entry: Record<string, unknown>
        try { entry = JSON.parse(line) as Record<string, unknown> } catch { continue }
        for (const activity of activitiesOf(entry)) {
          if (!best || activity.at >= best.at) best = activity
        }
      }
      if (best) return best
      if (start === 0 || window >= MAX_WINDOW_BYTES) return undefined
      const next = Math.min(window * WINDOW_GROWTH, MAX_WINDOW_BYTES, size)
      if (next <= window) return undefined
      window = next
    }
  } catch {
    return undefined
  } finally {
    closeSync(fd)
  }
}

interface TranscriptCacheEntry {
  size: number
  mtimeMs: number
  value: LiveSessionActivityEntry | undefined
}

const transcriptCache = new Map<string, TranscriptCacheEntry>()

/** Memoized transcript read; unchanged files are never scanned again. */
export function readLatestSessionActivityCached(sessionFile: string): LiveSessionActivityEntry | undefined {
  if (!sessionFile) return undefined
  let stats
  try { stats = statSync(sessionFile) } catch {
    transcriptCache.delete(sessionFile)
    return undefined
  }
  const cached = transcriptCache.get(sessionFile)
  if (cached && cached.size === stats.size && cached.mtimeMs === stats.mtimeMs) return cached.value
  const value = readLatestSessionActivity(sessionFile)
  if (transcriptCache.size >= TRANSCRIPT_CACHE_LIMIT && !transcriptCache.has(sessionFile)) {
    const oldest = transcriptCache.keys().next()
    if (!oldest.done) transcriptCache.delete(oldest.value)
  }
  transcriptCache.set(sessionFile, { size: stats.size, mtimeMs: stats.mtimeMs, value })
  return value
}

export function pruneLiveSessionActivityCache(activeFiles: Iterable<string>): void {
  const keep = new Set(activeFiles)
  for (const key of transcriptCache.keys()) if (!keep.has(key)) transcriptCache.delete(key)
}

interface LedgerJob {
  sessionId: string
  status: string
}

interface LedgerHeartbeat {
  at: number
  busy: boolean
  sessionId?: string
}

interface LedgerState {
  jobs: Map<string, LedgerJob>
  heartbeats: Map<string, LedgerHeartbeat>
}

interface LedgerCacheEntry {
  size: number
  offset: number
  mtimeMs: number
  value: LedgerState
}

const EMPTY_LEDGER: LedgerState = { jobs: new Map(), heartbeats: new Map() }
const ledgerCache = new Map<string, LedgerCacheEntry>()

function parseLedger(content: string, state: LedgerState): LedgerState {
  const { jobs, heartbeats } = state
  for (const rawLine of content.split('\n')) {
    const line = rawLine.trim()
    if (!line) continue
    let row: Record<string, unknown>
    try {
      const parsed: unknown = JSON.parse(line)
      const parsedRecord = record(parsed)
      if (!parsedRecord) continue
      row = parsedRecord
    } catch { continue }
    const workId = stringValue(row.workId)
    if (!workId) continue
    if (row.event === 'heartbeat') {
      const at = timestampOf(row.at)
      if (at !== undefined) {
        heartbeats.set(workId, { at, busy: row.busy === true, sessionId: stringValue(row.sessionId) })
      }
      continue
    }
    const sessionId = stringValue(row.sessionId)
    const status = stringValue(row.status)
    // A settlement row without sessionId still settles a previously known job.
    if (status && (sessionId || jobs.has(workId))) {
      const previous = jobs.get(workId)
      jobs.set(workId, { sessionId: sessionId ?? previous?.sessionId ?? '', status })
    }
  }
  return state
}

function readLedgerCached(ledgerFile: string): LedgerState {
  let stats
  try { stats = statSync(ledgerFile) } catch {
    ledgerCache.delete(ledgerFile)
    return EMPTY_LEDGER
  }
  const cached = ledgerCache.get(ledgerFile)
  if (cached && cached.size === stats.size && cached.mtimeMs === stats.mtimeMs) return cached.value

  const reset = !cached || stats.size < cached.offset
  const offset = reset ? 0 : cached.offset
  const value: LedgerState = reset
    ? { jobs: new Map(), heartbeats: new Map() }
    : cached.value
  let nextOffset = offset
  try {
    if (stats.size > offset) {
      const fd = openSync(ledgerFile, 'r')
      try {
        const appended = readRange(fd, offset, stats.size - offset)
        const completeLength = completeRowsLength(appended)
        if (completeLength > 0) {
          parseLedger(appended.subarray(0, completeLength).toString('utf8'), value)
          nextOffset = offset + completeLength
        }
      } finally {
        closeSync(fd)
      }
    }
  } catch {
    return value
  }
  if (ledgerCache.size >= LEDGER_CACHE_LIMIT && !ledgerCache.has(ledgerFile)) {
    const oldest = ledgerCache.keys().next()
    if (!oldest.done) ledgerCache.delete(oldest.value)
  }
  ledgerCache.set(ledgerFile, { size: stats.size, offset: nextOffset, mtimeMs: stats.mtimeMs, value })
  return value
}

/**
 * Merge transcript and subagent activity for all supplied live sessions.
 * Sessions with no observable activity are omitted; a failed session read does
 * not affect any other session.
 */
export function collectLiveSessionActivity(
  sources: readonly LiveSessionActivitySource[],
  options: LiveSessionActivityOptions = {},
): Record<string, LiveSessionActivityEntry> {
  const result: Record<string, LiveSessionActivityEntry> = {}
  const activeFiles: string[] = []
  let ledger = EMPTY_LEDGER
  try {
    const directory = options.ledgerDir ?? options.agentDir ?? agentDir()
    ledger = readLedgerCached(join(directory, 'subagent-jobs.jsonl'))
  } catch { /* activity is optional */ }

  const now = Date.now()
  const heartbeatIsFresh = (heartbeat: LedgerHeartbeat | undefined): heartbeat is LedgerHeartbeat =>
    heartbeat !== undefined && heartbeat.at >= now - LEDGER_HEARTBEAT_STALE_MS

  for (const source of sources) {
    try {
      if (!source.sessionId) continue
      let activity: LiveSessionActivityEntry | undefined
      if (source.sessionFile) {
        activeFiles.push(source.sessionFile)
        activity = readLatestSessionActivityCached(source.sessionFile)
      }
      const waiting = new Map<string, LedgerHeartbeat>()
      for (const [workId, job] of ledger.jobs) {
        const heartbeat = ledger.heartbeats.get(workId)
        if (job.sessionId === source.sessionId && OPEN_STATUSES.has(job.status) && heartbeatIsFresh(heartbeat)) {
          waiting.set(workId, heartbeat)
        }
      }
      const relevantHeartbeats = new Map(waiting)
      for (const [workId, heartbeat] of ledger.heartbeats) {
        if (!ledger.jobs.has(workId) && heartbeat.sessionId === source.sessionId && heartbeatIsFresh(heartbeat)) {
          relevantHeartbeats.set(workId, heartbeat)
        }
      }
      const waitingOn = waiting.size
      let newestHeartbeat: LedgerHeartbeat | undefined
      let busyJobs = 0
      for (const heartbeat of relevantHeartbeats.values()) {
        if (heartbeat.busy) busyJobs += 1
        if (!newestHeartbeat || heartbeat.at >= newestHeartbeat.at) newestHeartbeat = heartbeat
      }
      if (newestHeartbeat && newestHeartbeat.at >= (activity?.at ?? 0)) {
        activity = newestHeartbeat.busy
          ? {
              at: newestHeartbeat.at,
              kind: 'subagent',
              label: `子代理运行中${busyJobs > 1 ? ` ×${busyJobs}` : busyJobs === 0 && waitingOn > 1 ? ` ×${waitingOn}` : ''}`,
              waitingOn,
              busy: true,
            }
          : activity
            ? { ...activity, at: newestHeartbeat.at, waitingOn, busy: false }
            : {
                at: newestHeartbeat.at,
                kind: 'subagent',
                label: '子代理已空闲',
                waitingOn,
                busy: false,
              }
      } else if (activity) {
        activity = { ...activity, waitingOn, busy: false }
      }
      if (activity && activity.at > 0) result[source.sessionId] = activity
    } catch { /* omit only this session */ }
  }
  pruneLiveSessionActivityCache(activeFiles)
  return result
}
