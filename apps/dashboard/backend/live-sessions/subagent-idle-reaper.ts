/**
 * Reclaim idle subagent sessions.
 *
 * A subagent child process is spawned per task and deliberately kept alive
 * after its job ends so the parent can follow up. Nothing ever closes it:
 * `subagent_cancel` only marks the job and interrupts the run, the workbench
 * extension has no idle timer, and a parent that exits leaves the child behind.
 * The result is a set of idle `pi` processes that hold memory forever and keep a
 * live-session row in the sidebar long after anyone cared — one measured parent
 * session had eight of them idle for a day (~950 MB).
 *
 * This is the server-side backstop, independent of the extension version: a
 * subagent that has been `idle` with no event for longer than the threshold is
 * history, so close it the same way the subagent strip's stop button does. The
 * parent's next task spawns a fresh child, so nothing is lost that the agent
 * could still collect — and anything it *does* still care about keeps the child
 * busy above the threshold.
 *
 * Threshold and cadence come from the environment so a machine can be tuned
 * without a rebuild, and `PI_SUBAGENT_IDLE_REAP_MS=0` turns it off entirely.
 */
import type { LiveSessionSummary } from '../../shared/src/live-sessions.js'
import { closeLiveSession } from './session-close.js'

/** Idle time after which a subagent session is reclaimed. */
export const DEFAULT_SUBAGENT_IDLE_REAP_MS = 30 * 60_000
/** How often the sweep runs. */
export const DEFAULT_SUBAGENT_REAP_INTERVAL_MS = 60_000
/**
 * A close can fail for a reason that will not fix itself (the pid belongs to a
 * process that is not a subagent child, for example). Retrying it every minute
 * would only fill the log, so a failed session is left alone for this long.
 */
export const DEFAULT_SUBAGENT_REAP_FAILURE_BACKOFF_MS = 10 * 60_000

export interface SubagentIdleReaperOptions {
  /** Current live-session rows; the registry is the only source. */
  list: () => readonly LiveSessionSummary[]
  /** Overridable so tests never signal a real process. */
  close?: (target: { pid: number }) => Promise<unknown>
  idleMs?: number
  intervalMs?: number
  failureBackoffMs?: number
  now?: () => number
  log?: (message: string, detail?: Record<string, unknown>) => void
}

export interface ReapedSubagent {
  processInstanceId: string
  pid: number
  idleMs: number
}

/**
 * Read the idle threshold from the environment. A missing or unparsable value
 * falls back to the default; `0` disables the reaper.
 */
export function subagentIdleReapMs(value = process.env.PI_SUBAGENT_IDLE_REAP_MS): number {
  const raw = value?.trim()
  if (!raw) return DEFAULT_SUBAGENT_IDLE_REAP_MS
  const parsed = Number(raw)
  if (!Number.isFinite(parsed) || parsed < 0) return DEFAULT_SUBAGENT_IDLE_REAP_MS
  return Math.floor(parsed)
}

export function subagentReapIntervalMs(value = process.env.PI_SUBAGENT_IDLE_REAP_INTERVAL_MS): number {
  const raw = value?.trim()
  if (!raw) return DEFAULT_SUBAGENT_REAP_INTERVAL_MS
  const parsed = Number(raw)
  // Below a minute a sweep costs more than it can save; keep it sane instead of
  // rejecting, so a typo still leaves the machine protected.
  if (!Number.isFinite(parsed) || parsed <= 0) return DEFAULT_SUBAGENT_REAP_INTERVAL_MS
  return Math.max(5_000, Math.floor(parsed))
}

export class SubagentIdleReaper {
  private readonly list: () => readonly LiveSessionSummary[]
  private readonly close: (target: { pid: number }) => Promise<unknown>
  private readonly idleMs: number
  private readonly intervalMs: number
  private readonly failureBackoffMs: number
  private readonly now: () => number
  private readonly log: (message: string, detail?: Record<string, unknown>) => void
  private timer?: ReturnType<typeof setInterval>
  private sweeping = false
  /** Sessions currently being closed, so a slow close is not started twice. */
  private readonly closing = new Set<string>()
  /** processInstanceId -> earliest time this session may be retried. */
  private readonly retryAfter = new Map<string, number>()

  constructor(options: SubagentIdleReaperOptions) {
    this.list = options.list
    this.close = options.close ?? (target => closeLiveSession(target))
    this.idleMs = options.idleMs ?? DEFAULT_SUBAGENT_IDLE_REAP_MS
    this.intervalMs = options.intervalMs ?? DEFAULT_SUBAGENT_REAP_INTERVAL_MS
    this.failureBackoffMs = options.failureBackoffMs ?? DEFAULT_SUBAGENT_REAP_FAILURE_BACKOFF_MS
    this.now = options.now ?? (() => Date.now())
    this.log = options.log ?? ((message, detail) => console.log(message, detail ? JSON.stringify(detail) : ''))
  }

  get enabled(): boolean {
    return this.idleMs > 0
  }

  start(): void {
    if (!this.enabled || this.timer) return
    this.timer = setInterval(() => { void this.sweep() }, this.intervalMs)
    this.timer.unref?.()
  }

  stop(): void {
    if (this.timer) clearInterval(this.timer)
    this.timer = undefined
    this.closing.clear()
    this.retryAfter.clear()
  }

  /** One pass; exposed for tests and for a manual sweep from the route layer. */
  async sweep(): Promise<ReapedSubagent[]> {
    if (!this.enabled || this.sweeping) return []
    this.sweeping = true
    const reaped: ReapedSubagent[] = []
    try {
      const now = this.now()
      for (const summary of this.list()) {
        if (summary.role !== 'subagent' || summary.status !== 'idle') continue
        if (this.closing.has(summary.processInstanceId)) continue
        const retryAt = this.retryAfter.get(summary.processInstanceId)
        if (retryAt !== undefined && retryAt > now) continue
        // `lastActivityAt` is zero until the bridge reports one; falling back to
        // the start time keeps a fresh session from being read as "idle forever".
        const lastEvent = Math.max(summary.lastActivityAt || 0, summary.startedAt || 0)
        if (lastEvent <= 0) continue
        const idleMs = now - lastEvent
        if (idleMs < this.idleMs) continue
        this.closing.add(summary.processInstanceId)
        try {
          // A subagent child has no tmux session, so the signal path is the only
          // one that applies; closeLiveSession re-verifies the pid first.
          await this.close({ pid: summary.pid })
          this.retryAfter.delete(summary.processInstanceId)
          reaped.push({ processInstanceId: summary.processInstanceId, pid: summary.pid, idleMs })
          this.log('[live-sessions] reclaimed idle subagent', {
            processInstanceId: summary.processInstanceId,
            pid: summary.pid,
            idleMinutes: Math.round(idleMs / 60_000),
            subagentWorkId: summary.subagentWorkId,
          })
        } catch (error) {
          // Not a retryable condition: the pid no longer belongs to a subagent
          // child, or the process is gone. Remember it so the log stays quiet.
          this.retryAfter.set(summary.processInstanceId, now + this.failureBackoffMs)
          this.log('[live-sessions] idle subagent reclaim failed', {
            processInstanceId: summary.processInstanceId,
            pid: summary.pid,
            error: error instanceof Error ? error.message : String(error),
          })
        } finally {
          this.closing.delete(summary.processInstanceId)
        }
      }
    } finally {
      this.sweeping = false
    }
    return reaped
  }
}