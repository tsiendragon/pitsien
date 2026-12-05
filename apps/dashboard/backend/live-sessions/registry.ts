import { SERVER_FRAME_BUDGET_BYTES } from './frame-budget.js'
import { EventEmitter } from 'events'
import { isDeepStrictEqual } from 'node:util'
import { randomUUID } from 'crypto'
import {
  applyLiveSessionSummaryPatch,
  parseLiveSessionSummaryPatch,
  type LiveSessionCommand,
  type LiveSessionCommandEnvelope,
  type LiveSessionCommandResult,
  type LiveSessionDetail,
  type LiveSessionEventMessage,
  type LiveSessionHello,
  type LiveSessionReloadResult,
  type LiveSessionSnapshot,
  type LiveSessionSummary,
  type LiveSessionUiRequest,
} from '../../shared/src/live-sessions.js'
import { LiveSessionAuditStore, type LiveSessionAuditAction } from './audit.js'
import { PI_SUBAGENT_CHILD_ENV, readProcessEnviron } from './process-env.js'
import { validateLiveSessionCommand } from './protocol.js'
import { SessionGoalFileTracker, type GoalFileScan } from './session-goal-tracker.js'
import { goalAnchorFromEntries, goalProgressOf, type GoalAnchor } from '../../shared/src/goal-anchor.js'

/**
 * Session rows must show goal progress without shipping whole timelines to the
 * browser, so the counts are derived here from the anchor the registry caches.
 * Absent key = this session never set a goal.
 */
function goalProgressField(goal: GoalAnchor | null | undefined): { goal?: LiveSessionSummary['goal'] } {
  const progress = goalProgressOf(goal)
  return progress ? { goal: progress } : {}
}

/** Roughly the most recent few turns for the first screen, independent of registry retention. */
export const DEFAULT_SNAPSHOT_TAIL_ENTRIES = 120

interface WindowedLiveSessionDetail extends LiveSessionDetail {
  /** Size of the currently retained timeline, not the on-disk session history. */
  totalEntries: number
  entriesTruncated?: true
}

export interface LiveSessionTransport {
  send(message: LiveSessionCommandEnvelope | { type: 'welcome'; protocolVersion: 2; heartbeatMs: number }): void
  close?(): void
}

export class LiveSessionRegistryError extends Error {
  constructor(public readonly code: string, message: string) {
    super(message)
    this.name = 'LiveSessionRegistryError'
  }
}

type PendingCommand = {
  resolve: (value: unknown) => void
  reject: (error: Error) => void
  timer: ReturnType<typeof setTimeout>
}

type SessionLineage = Pick<LiveSessionSummary, 'role' | 'parentSessionId' | 'parentToolCallId' | 'subagentWorkId' | 'subagentTaskId'>

type Entry = {
  transport: LiveSessionTransport
  lineage?: SessionLineage
  hello: LiveSessionHello
  canonicalCwd: string
  summary?: LiveSessionSummary
  entries: unknown[]
  // Timeline rows coalesce streams and omit UI/summary events. Keep the actual wire
  // suffix separately: a delta here is the original fragment, never folded text.
  replay: { frame: LiveSessionEventMessage; bytes: number }[]
  replayBytes: number
  replayEpoch: string
  revision: number
  sequence: number
  awaitingResync: boolean
  attached: boolean
  pending: Map<string, PendingCommand>
  /** Unanswered extension UI requests, mirrored for reconnect/page-switch recovery. */
  pendingUi: Map<string, LiveSessionUiRequest>
  dispatchTail: Promise<unknown>
  generation: number
  /**
   * True while the cursor (`revision`/`sequence`) belongs to an older
   * connection, so the next snapshot may re-anchor it.
   *
   * A bridge that reconnects after rebuilding its projector (e.g. a `/reload`
   * inside pi) restarts at revision 1 / sequence 0 while this entry still holds
   * the previous, much larger numbering. Rejecting that first snapshot as
   * "not newer" used to strand the entry in `awaitingResync` forever: every
   * later event was dropped and every command failed with
   * `live_session_unavailable`, leaving the browser on a frozen transcript.
   */
  cursorStale: boolean
  reconnectTimer?: ReturnType<typeof setTimeout>
  leaseTimer?: ReturnType<typeof setTimeout>
  leaseOwner?: string
  /**
   * Parsed goal anchor, cached across snapshots.
   *
   * Recomputing it from the entries window alone is not enough: a long session
   * pushes its own `goal-state` entry out of the tail (registry cap + the
   * bridge's byte budget), and losing it would make the dashboard claim the
   * session never had a goal — exactly the long-session case the anchor exists
   * for. `null` means "no goal in any snapshot so far".
   */
  goal?: GoalAnchor | null
  /**
   * Timestamp of the newest `goal-state` entry already applied — from a snapshot
   * or from the session-file scan. Older data never overwrites newer data, which
   * is what keeps a file-scanned goal from flipping back on a stale snapshot.
   */
  goalUpdatedAt?: number
  /**
   * The busy/idle status this session itself reports.
   *
   * Kept apart from `summary.status` because the published status is an
   * aggregate: a main session that settled while a subagent child is still
   * working has to stay `running` in the sidebar, yet must go back to `idle` the
   * moment that child finishes — without inventing a status the bridge never
   * sent. `undefined` until the first snapshot / status event; a snapshot
   * re-anchors it, so it never outlives the connection that reported it.
   */
  ownStatus?: 'idle' | 'running'
}

export interface LiveSessionRegistryOptions {
  commandTimeoutMs?: number
  disconnectGraceMs?: number
  maxTimelineEntries?: number
  /**
   * How often live session files are scanned for `goal-state` entries the
   * snapshot stream did not carry. `0` disables the background scan (tests).
   */
  goalFileSyncIntervalMs?: number
  /**
   * How often a session stuck in `awaitingResync` re-asks the bridge for a
   * fresh snapshot. `0` disables the retry (tests).
   */
  resyncRetryIntervalMs?: number
  now?: () => number
  /** Where allowed/denied/withdrawn decisions are recorded. Omit in tests. */
  audit?: LiveSessionAuditStore
}

function resultRecord(value: unknown): Record<string, unknown> | undefined {
  return value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : undefined
}

// Bound sparse allocation from a wire index: snapshots serialize every intervening slot as null.
const MAX_STREAM_BLOCKS = 65_536

function foldMessageUpdate(event: LiveSessionEventMessage['event'], previous: unknown) {
  const data = resultRecord(event.data)
  if (!data || data.message || Array.isArray(data.blocks) || !('delta' in data)) return event
  const { messageId, blockIndex, blockType, delta } = data
  if (typeof messageId !== 'string' || typeof blockIndex !== 'number' || !Number.isSafeInteger(blockIndex) || blockIndex < 0 || blockIndex >= MAX_STREAM_BLOCKS
    || (blockType !== 'text' && blockType !== 'thinking' && blockType !== 'toolcall') || typeof delta !== 'string') return undefined
  const prior = resultRecord(resultRecord(previous)?.data)
  const blocks: unknown[] = Array.isArray(prior?.blocks) ? prior.blocks.slice() : []
  const block = resultRecord(blocks[blockIndex])
  const info = resultRecord(data.blockInfo)
  blocks[blockIndex] = {
    ...block, type: blockType, text: (typeof block?.text === 'string' ? block.text : '') + delta,
    ...(typeof info?.id === 'string' ? { toolId: info.id } : {}),
    ...(typeof info?.name === 'string' ? { toolName: info.name } : {}),
  }
  const usage = data.usage ?? prior?.usage
  return { ...event, data: { messageId, blocks, ...(usage ? { usage } : {}) } }
}

/** Snapshot normalization replays wire events: a full message_start seeds every block for subsequent deltas. */
function replayableEntry(entry: unknown): unknown {
  const row = resultRecord(entry)
  if (row?.type !== 'message_update') return entry
  const data = resultRecord(row.data)
  if (!Array.isArray(data?.blocks)) return entry
  const content = data.blocks.map((value: unknown) => {
    const block = resultRecord(value)
    if (!block || typeof block.text !== 'string') return null
    if (block.type === 'thinking') return { type: 'thinking', thinking: block.text }
    if (block.type === 'toolcall') return { type: 'toolCall', id: block.toolId, name: block.toolName, arguments: block.text }
    return { type: 'text', text: block.text }
  })
  return { ...row, type: 'message_start', data: { messageId: data.messageId, message: { role: 'assistant', content, usage: data.usage } } }
}

/** Project a bridge `extension_ui` payload into the dashboard-side request shape. */
function uiRequestFromEvent(id: string, data: Record<string, unknown> | undefined): LiveSessionUiRequest {
  const options = Array.isArray(data?.options) ? data.options.filter((option): option is string => typeof option === 'string') : undefined
  return {
    id,
    method: (typeof data?.method === 'string' ? data.method : 'confirm') as LiveSessionUiRequest['method'],
    title: typeof data?.title === 'string' ? data.title : '',
    ...(typeof data?.message === 'string' ? { message: data.message } : {}),
    ...(typeof data?.command === 'string' ? { command: data.command } : {}),
    ...(typeof data?.cwd === 'string' ? { cwd: data.cwd } : {}),
    ...(typeof data?.host === 'string' ? { host: data.host } : {}),
    ...(typeof data?.expiresAt === 'number' ? { expiresAt: data.expiresAt } : {}),
    ...(options ? { options } : {}),
    ...(typeof data?.placeholder === 'string' ? { placeholder: data.placeholder } : {}),
    ...(typeof data?.prefill === 'string' ? { prefill: data.prefill } : {}),
  }
}

function inferProcessLineage(pid: number): SessionLineage | undefined {
  try {
    const env = readProcessEnviron(pid)
    if (!env) return undefined
    if (env.get(PI_SUBAGENT_CHILD_ENV) !== '1') return { role: 'main' }
    const raw = env.get('PI_TRACE_CONTEXT')
    const trace = raw ? JSON.parse(raw) as Record<string, unknown> : {}
    const bounded = (value: unknown): string | undefined => typeof value === 'string' && value.length > 0 ? value.slice(0, 512) : undefined
    return {
      role: 'subagent',
      ...(bounded(trace.parentSessionId) ? { parentSessionId: bounded(trace.parentSessionId) } : {}),
      ...(bounded(trace.parentToolCallId) ? { parentToolCallId: bounded(trace.parentToolCallId) } : {}),
      ...(bounded(trace.workId) ? { subagentWorkId: bounded(trace.workId) } : {}),
      ...(bounded(trace.taskId) ? { subagentTaskId: bounded(trace.taskId) } : {}),
    }
  } catch {
    return undefined
  }
}

export class LiveSessionRegistry extends EventEmitter {
  private readonly entries = new Map<string, Entry>()
  private readonly commandTimeoutMs: number
  private readonly disconnectGraceMs: number
  private readonly maxTimelineEntries: number
  private readonly now: () => number
  private readonly exclusiveSessionIds = new Set<string>()
  private readonly goalTracker = new SessionGoalFileTracker()
  private readonly goalFileSyncTimer?: ReturnType<typeof setInterval>
  private readonly resyncRetryTimer?: ReturnType<typeof setInterval>

  constructor(options: LiveSessionRegistryOptions = {}) {
    super()
    this.commandTimeoutMs = options.commandTimeoutMs ?? 30_000
    this.disconnectGraceMs = options.disconnectGraceMs ?? 15_000
    this.maxTimelineEntries = options.maxTimelineEntries ?? 1_000
    this.now = options.now || Date.now
    this.audit = options.audit
    const goalFileSyncIntervalMs = options.goalFileSyncIntervalMs ?? 5_000
    if (goalFileSyncIntervalMs > 0) {
      this.goalFileSyncTimer = setInterval(() => {
        void this.refreshGoalsFromFiles()
      }, goalFileSyncIntervalMs)
      this.goalFileSyncTimer.unref?.()
    }
    const resyncRetryIntervalMs = options.resyncRetryIntervalMs ?? 10_000
    if (resyncRetryIntervalMs > 0) {
      this.resyncRetryTimer = setInterval(() => this.retryResync(), resyncRetryIntervalMs)
      this.resyncRetryTimer.unref?.()
    }
  }

  connect(hello: LiveSessionHello, canonicalCwd: string, transport: LiveSessionTransport): void {
    const existing = this.entries.get(hello.processInstanceId)
    if (existing) {
      if (existing.reconnectTimer) clearTimeout(existing.reconnectTimer)
      if (existing.transport !== transport) existing.transport.close?.()
      this.rejectPending(existing, 'live_session_reconnected', 'live session connection was replaced')
      for (const [id, request] of existing.pendingUi) if (request.method === 'sudo') existing.pendingUi.delete(id)
      existing.transport = transport
      existing.hello = hello
      existing.lineage = inferProcessLineage(hello.pid)
      existing.canonicalCwd = canonicalCwd
      existing.awaitingResync = true
      existing.cursorStale = true
      existing.generation++
      existing.dispatchTail = Promise.resolve()
      return
    }
    this.entries.set(hello.processInstanceId, {
      transport,
      hello,
      lineage: inferProcessLineage(hello.pid),
      canonicalCwd,
      entries: [],
      replay: [], replayBytes: 0, replayEpoch: '',
      revision: -1,
      sequence: -1,
      awaitingResync: true,
      cursorStale: true,
      attached: false,
      pending: new Map(),
      pendingUi: new Map(),
      dispatchTail: Promise.resolve(),
      generation: 0,
    })
  }

  applySnapshot(snapshot: LiveSessionSnapshot, transport: LiveSessionTransport, canonicalCwd: string): boolean {
    const entry = this.requireConnection(snapshot.processInstanceId, transport)
    if (snapshot.summary.processInstanceId !== entry.hello.processInstanceId || snapshot.summary.pid !== entry.hello.pid) {
      throw new LiveSessionRegistryError('identity_mismatch', 'snapshot identity does not match hello')
    }
    const previousSessionId = entry.summary?.sessionId
    const sessionChanged = !!previousSessionId && previousSessionId !== snapshot.summary.sessionId
    // An in-process session switch (`/clear`, `/ls-fork`) rebuilds the extension's
    // projector, whose revision/sequence restart at 1/0, while the entry's cursor
    // still holds the finished numbering of the previous session. Applying that
    // cursor would reject every snapshot of the new session until it happened to
    // count past the old position — i.e. the row would sit on “重连中” for ages.
    // A reconnect without a session switch hits the same numbering restart when a
    // reload rebuilt the bridge: the first snapshot on a new connection is
    // authoritative, so accept it and re-anchor the cursor via `cursorStale`.
    if (!sessionChanged && !entry.cursorStale && snapshot.revision <= entry.revision) return false
    if (sessionChanged) {
      entry.generation++
      this.clearLease(entry)
    }
    // A session switch (`/clear`, `/ls-fork`) ends the previous session's dialogs.
    if (sessionChanged) entry.pendingUi.clear()
    entry.canonicalCwd = canonicalCwd
    entry.revision = snapshot.revision
    entry.sequence = snapshot.sequence
    entry.replay.length = 0
    entry.replayBytes = 0
    entry.replayEpoch = randomUUID()
    entry.awaitingResync = false
    entry.cursorStale = false
    // A snapshot re-anchors the row, so the status it carries is this session's
    // own state again. Without the reset a `reconnecting` entry kept the old
    // `ownStatus` and a stale field would survive a reconnect that reported a
    // different state. Cleared here (not kept across the gap) so `absorbOwnStatus`
    // below has the last word.
    entry.ownStatus = undefined
    entry.entries = snapshot.entries.slice(-this.maxTimelineEntries)
    // A session switch (`/clear`, `/ls-fork`) starts a new goal, or none at all.
    if (sessionChanged) {
      entry.goal = null
      entry.goalUpdatedAt = undefined
    }
    const parsedGoal = goalAnchorFromEntries(snapshot.entries)
    // Keep the last known anchor when this window no longer carries it, and keep
    // a newer file-scanned anchor when the snapshot trails a `goal_changed` push.
    if (parsedGoal && (parsedGoal.updatedAt ?? 0) >= (entry.goalUpdatedAt ?? 0)) {
      entry.goal = parsedGoal
      entry.goalUpdatedAt = parsedGoal.updatedAt ?? entry.goalUpdatedAt
    }
    entry.summary = {
      ...snapshot.summary,
      ...(!snapshot.summary.role && entry.lineage ? entry.lineage : {}),
      processInstanceId: entry.hello.processInstanceId,
      pid: entry.hello.pid,
      cwd: snapshot.summary.cwd,
      canonicalCwd,
      mode: entry.hello.mode,
      revision: snapshot.revision,
      eventSequence: snapshot.sequence,
      ...goalProgressField(entry.goal),
    }
    const orphanedLeaseId = !entry.leaseOwner && entry.summary.claim.state === 'claimed'
      ? entry.summary.claim.leaseId
      : undefined
    if (orphanedLeaseId) entry.summary.claim = { state: 'unclaimed' }
    const wasAttached = entry.attached
    entry.attached = true
    this.absorbOwnStatus(entry, snapshot.summary.status)
    this.reconcileStatus(entry)
    // An attached child changes what its ancestors may show, even when they
    // received no event of their own.
    this.republishAncestorSummaries(entry, new Set([entry.hello.processInstanceId]))
    this.emit(wasAttached ? 'snapshot' : 'attached', this.detailOf(entry))
    if (sessionChanged || orphanedLeaseId) this.emit('claim_changed', entry.summary)
    if (orphanedLeaseId) {
      void this.dispatch(snapshot.processInstanceId, { type: 'release', leaseId: orphanedLeaseId }).catch(() => {})
    }
    // A brand-new entry starts with an empty dialog mirror, so ask the bridge to
    // replay the unanswered dialogs pi is still holding (a browser alone cannot
    // reconstruct them from the snapshot protocol).
    if (!wasAttached) {
      void this.dispatch(entry.hello.processInstanceId, { type: 'resync' }).catch(() => {})
    }
    return true
  }

  applyEvent(message: LiveSessionEventMessage, transport: LiveSessionTransport): boolean {
    const entry = this.requireConnection(message.processInstanceId, transport)
    if (!entry.summary || entry.awaitingResync) return false
    if (message.sequence !== entry.sequence + 1) {
      entry.awaitingResync = true
      this.sendResync(entry)
      return false
    }
    entry.sequence = message.sequence
    entry.cursorStale = false
    entry.summary.eventSequence = message.sequence
    entry.summary.lastActivityAt = this.now()
    const summaryChanged = this.projectEvent(entry, message)
    const event = this.slimEvent(message.event)
    this.appendTimelineEvent(entry, event)
    if (entry.entries.length > this.maxTimelineEntries) entry.entries.splice(0, entry.entries.length - this.maxTimelineEntries)
    const frame = event === message.event ? message : { ...message, event }
    const bytes = Buffer.byteLength(JSON.stringify({ type: 'live_session_event', data: frame }))
    entry.replay.push({ frame, bytes })
    entry.replayBytes += bytes
    while (entry.replay.length && (entry.replay.length > this.maxTimelineEntries || entry.replayBytes > SERVER_FRAME_BUDGET_BYTES)) {
      entry.replayBytes -= entry.replay.shift()!.bytes
    }
    this.emit('event', frame)
    if (summaryChanged) this.emit('summary_changed', { ...entry.summary, claim: { ...entry.summary.claim } })
    // A child that just started/stopped working changes what its ancestors may
    // show, even when the ancestor itself saw no event at all.
    this.republishAncestorSummaries(entry, new Set([entry.hello.processInstanceId]))
    return true
  }

  /**
   * A WebSocket ping proves the socket is alive, not that the session did
   * anything.
   *
   * Bumping `lastActivityAt` here made every sidebar row read a few seconds old:
   * the browser client pings every 10 s while an idle bridge sends nothing, so the
   * “最近活动” column could never show the hours/days an idle session had really
   * been silent. The bridge keeps its own status heartbeat off `lastActivityAt`
   * for the same reason, and liveness already has its own clock in the broker
   * (`ConnectionState.lastSeenAt`), so the summary is left untouched.
   */
  heartbeat(processInstanceId: string, transport: LiveSessionTransport, _at: number): void {
    this.requireConnection(processInstanceId, transport)
  }

  handleCommandResult(result: LiveSessionCommandResult, transport: LiveSessionTransport): void {
    const entry = [...this.entries.values()].find(candidate => candidate.transport === transport)
    if (!entry) return
    const pending = entry.pending.get(result.requestId)
    if (!pending) return
    entry.pending.delete(result.requestId)
    clearTimeout(pending.timer)
    if (result.ok) pending.resolve(result.result)
    else pending.reject(new LiveSessionRegistryError(result.error?.code || 'command_failed', result.error?.message || 'live session command failed'))
  }

  disconnect(processInstanceId: string, transport: LiveSessionTransport, reason = 'connection_closed'): void {
    const entry = this.entries.get(processInstanceId)
    if (!entry || entry.transport !== transport) return
    this.rejectPending(entry, 'live_session_disconnected', 'live session disconnected')
    if (!entry.summary) {
      this.detach(processInstanceId, reason, transport)
      return
    }
    entry.awaitingResync = true
    // `ownStatus` is deliberately kept: a child that was working when its socket
    // blipped is most likely still working, and clearing it here made its parent
    // flap to `idle` for the whole reconnect grace period. The row itself still
    // reads `reconnecting` (its own socket is gone), and the next snapshot
    // re-anchors the field, so a stale status cannot outlive the connection.
    this.publishStatus(entry, 'reconnecting')
    this.emit('reconnecting', entry.summary)
    this.republishAncestorSummaries(entry, new Set([processInstanceId]))
    if (entry.reconnectTimer) clearTimeout(entry.reconnectTimer)
    entry.reconnectTimer = setTimeout(() => this.detach(processInstanceId, reason, transport), this.disconnectGraceMs)
    entry.reconnectTimer.unref?.()
  }

  detach(processInstanceId: string, reason = 'detached', transport?: LiveSessionTransport): void {
    const entry = this.entries.get(processInstanceId)
    if (!entry || (transport && entry.transport !== transport)) return
    this.entries.delete(processInstanceId)
    if (entry.summary?.sessionFile) this.goalTracker.forget(entry.summary.sessionFile)
    if (entry.reconnectTimer) clearTimeout(entry.reconnectTimer)
    this.clearLease(entry)
    this.rejectPending(entry, 'live_session_detached', 'live session detached')
    if (entry.attached && entry.summary) this.emit('detached', { summary: entry.summary, reason })
    // The lineage snapshot is taken after the removal, so a parent sees the
    // child's disappearance in the same update.
    this.republishAncestorSummaries(entry, new Set([processInstanceId]))
  }

  list(): LiveSessionSummary[] {
    return [...this.entries.values()]
      .filter(entry => entry.attached && !!entry.summary)
      .map(entry => entry.summary!)
      .map(summary => this.publishableSummary(summary))
      .sort((left, right) => left.startedAt - right.startedAt || left.processInstanceId.localeCompare(right.processInstanceId))
  }

  /** undefined means the client needs an authoritative baseline; [] is already current. */
  replaySince(id: string, since: number, epoch: string | null): LiveSessionEventMessage[] | undefined {
    const entry = this.entries.get(id)
    if (!entry?.attached || entry.awaitingResync || (epoch !== null && epoch !== entry.replayEpoch) || since < 0 || since > entry.sequence) return
    const missing = entry.sequence - since
    if (missing > entry.replay.length) return
    return entry.replay.slice(entry.replay.length - missing).map(({ frame }) => frame)
  }

  /** Internal consumers such as the supervisor still see the entire retained timeline. */
  get(processInstanceId: string, tailEntries = this.maxTimelineEntries): WindowedLiveSessionDetail | undefined {
    const entry = this.entries.get(processInstanceId)
    return entry?.attached && entry.summary ? this.detailOf(entry, tailEntries) : undefined
  }

  /**
   * before is an exclusive zero-based index in the current retained timeline (default: end).
   * Start with snapshot.totalEntries - snapshot.entries.length, then use nextBefore.
   * Offsets are not durable: a resync, removal or retention eviction can shift them.
   */
  getEntries(processInstanceId: string, before: number | undefined, limit: number) {
    const { entries } = this.requireAttached(processInstanceId)
    const end = before ?? entries.length
    if (end > entries.length) throw new LiveSessionRegistryError('invalid_before', 'before exceeds the retained timeline')
    const start = Math.max(0, end - limit)
    return { entries: entries.slice(start, end).map(replayableEntry), hasMore: start > 0, nextBefore: start > 0 ? start : null }
  }

  /** Return metadata for usage accounting even when this process is not the newest process for its cwd. */
  getSummaryForUsage(processInstanceId: string): LiveSessionSummary | undefined {
    const entry = this.entries.get(processInstanceId)
    return entry?.summary ? { ...entry.summary, claim: { ...entry.summary.claim } } : undefined
  }

  /**
   * Sync goal anchors from the live session files.
   *
   * The snapshot stream is authoritative only for sessions whose process projects
   * `goal-state` entries; a session started with older bridge code (or simply not
   * reloaded since the goal was created) would show a stale or missing anchor.
   * The file is append-only and cheap to tail, so one incremental pass per tick
   * keeps every connected session in sync regardless of its process age — and a
   * freshly created goal shows up without a reconnect.
   */
  async refreshGoalsFromFiles(): Promise<void> {
    const active = new Set<string>()
    for (const entry of [...this.entries.values()]) {
      const file = entry.summary?.sessionFile
      if (!file || !entry.attached || !entry.summary) continue
      active.add(file)
      let scan: GoalFileScan | undefined
      try {
        scan = await this.goalTracker.refresh(file)
      } catch {
        continue
      }
      if (!scan) continue
      if (scan.updatedAt !== undefined && scan.updatedAt < (entry.goalUpdatedAt ?? 0)) continue
      this.applyGoalFromFile(entry, scan)
    }
    this.goalTracker.retain(active)
  }

  private applyGoalFromFile(entry: Entry, scan: GoalFileScan): void {
    if (!entry.summary) return
    const nextProgress = goalProgressOf(scan.goal) ?? null
    const changed =
      JSON.stringify({ goal: entry.goal ?? null, progress: entry.summary.goal ?? null }) !==
      JSON.stringify({ goal: scan.goal, progress: nextProgress })
    entry.goal = scan.goal
    if (scan.updatedAt !== undefined) entry.goalUpdatedAt = scan.updatedAt
    if (nextProgress) entry.summary.goal = nextProgress
    else delete entry.summary.goal
    if (!changed) return
    this.emit('goal_changed', {
      processInstanceId: entry.hello.processInstanceId,
      goal: nextProgress,
      anchor: scan.goal,
    })
  }

  async withExclusiveSession<T>(processInstanceId: string, operation: () => Promise<T>): Promise<T> {
    const entry = this.entries.get(processInstanceId)
    if (!entry?.attached || !entry.summary) throw new LiveSessionRegistryError('live_session_unavailable', 'live session is unavailable')
    const sessionId = entry.summary.sessionId
    if (this.exclusiveSessionIds.has(sessionId)) throw new LiveSessionRegistryError('session_operation_in_progress', 'a session operation is already in progress')
    this.exclusiveSessionIds.add(sessionId)
    try {
      await entry.dispatchTail
      const current = this.entries.get(processInstanceId)
      if (current !== entry || !current.attached || current.summary?.sessionId !== sessionId) {
        throw new LiveSessionRegistryError('session_changed', 'the live session changed before the operation began')
      }
      return await operation()
    } finally {
      this.exclusiveSessionIds.delete(sessionId)
    }
  }

  async dispatch(processInstanceId: string, command: LiveSessionCommand): Promise<unknown> {
    const validated = validateLiveSessionCommand(command)
    const entry = this.entries.get(processInstanceId)
    if (!entry?.attached || !entry.summary || entry.awaitingResync) throw new LiveSessionRegistryError('live_session_unavailable', 'live session is unavailable')
    if (this.exclusiveSessionIds.has(entry.summary.sessionId)) throw new LiveSessionRegistryError('session_operation_in_progress', 'a session operation is in progress; retry after it completes')
    const run = () => this.dispatchNow(entry, validated)
    const result = entry.dispatchTail.then(run, run)
    entry.dispatchTail = result.catch(() => undefined)
    return result
  }

  /** Cheap preflight before reserving a durable input ID; the dispatch path rechecks it. */
  hasRemoteLease(processInstanceId: string, sessionId: string, remoteClientId: string, leaseId: string): boolean {
    const entry = this.entries.get(processInstanceId)
    const claim = entry?.summary?.claim
    return !!entry?.attached && !entry.awaitingResync && !this.exclusiveSessionIds.has(sessionId) && entry.summary?.sessionId === sessionId &&
      entry.leaseOwner === remoteClientId && claim?.state === 'claimed' && claim.leaseId === leaseId &&
      typeof claim.expiresAt === 'number' && Number.isFinite(claim.expiresAt) && claim.expiresAt > this.now()
  }

  /** Remote input is deliberately narrower than the local browser command path. */
  async sendRemoteInput(processInstanceId: string, sessionId: string, remoteClientId: string, leaseId: string, text: string): Promise<unknown> {
    if ([processInstanceId, sessionId, remoteClientId, leaseId].some(value => typeof value !== 'string' || !value.trim()) ||
      typeof text !== 'string' || !text.trim() || Buffer.byteLength(text, 'utf8') > 4096 || text.trimStart().startsWith('/')) {
      throw new LiveSessionRegistryError('invalid_remote_input', 'invalid remote input arguments')
    }
    const entry = this.entries.get(processInstanceId)
    const generation = entry?.generation
    const check = (): void => {
      if (!entry || this.entries.get(processInstanceId) !== entry || !entry.attached || !entry.summary || entry.awaitingResync ||
        this.exclusiveSessionIds.has(sessionId) || entry.generation !== generation || entry.summary.sessionId !== sessionId) {
        throw new LiveSessionRegistryError('live_session_unavailable', 'remote input target is unavailable')
      }
      const expiresAt = entry.summary.claim.expiresAt
      if (entry.leaseOwner !== remoteClientId || entry.summary.claim.state !== 'claimed' ||
        entry.summary.claim.leaseId !== leaseId || typeof expiresAt !== 'number' || !Number.isFinite(expiresAt) ||
        expiresAt <= this.now()) {
        throw new LiveSessionRegistryError('invalid_lease', 'remote input requires a current lease')
      }
    }
    check()
    const command: LiveSessionCommand = { type: 'input', text, channel: 'mobile' }
    const run = () => {
      check()
      return this.dispatchNow(entry!, command)
    }
    const result = entry!.dispatchTail.then(run, run)
    entry!.dispatchTail = result.catch(() => undefined)
    return result
  }

  async claim(processInstanceId: string, browserClientId: string, requestedLeaseMs: number): Promise<unknown> {
    const entry = this.requireAttached(processInstanceId)
    if (entry.summary!.claim.state === 'claimed') {
      if (entry.leaseOwner !== browserClientId) {
        throw new LiveSessionRegistryError('session_already_claimed', 'live session is already claimed')
      }
      return {
        state: 'claimed',
        leaseId: entry.summary!.claim.leaseId,
        expiresAt: entry.summary!.claim.expiresAt,
        alreadyClaimed: true,
      }
    }
    const result = await this.dispatch(processInstanceId, { type: 'claim', browserClientId, requestedLeaseMs })
    const data = resultRecord(result)
    const leaseId = typeof data?.leaseId === 'string' ? data.leaseId : undefined
    if (!leaseId) throw new LiveSessionRegistryError('invalid_command_result', 'claim result did not include a leaseId')
    const expiresAt = typeof data?.expiresAt === 'number' ? data.expiresAt : this.now() + requestedLeaseMs
    entry.leaseOwner = browserClientId
    entry.summary!.claim = { state: 'claimed', leaseId, expiresAt }
    this.scheduleLeaseExpiry(entry, expiresAt)
    this.emit('claim_changed', entry.summary)
    return result
  }

  async renew(processInstanceId: string, browserClientId: string, leaseId: string): Promise<unknown> {
    const entry = this.requireLease(processInstanceId, browserClientId, leaseId)
    const result = await this.dispatch(processInstanceId, { type: 'renew', leaseId })
    const data = resultRecord(result)
    const expiresAt = typeof data?.expiresAt === 'number' ? data.expiresAt : this.now() + 30_000
    entry.summary!.claim.expiresAt = expiresAt
    this.scheduleLeaseExpiry(entry, expiresAt)
    this.emit('claim_changed', entry.summary)
    return result
  }

  async release(processInstanceId: string, browserClientId: string, leaseId?: string): Promise<unknown> {
    const entry = this.requireAttached(processInstanceId)
    if (entry.summary!.claim.state === 'unclaimed') return { released: false }
    const activeLeaseId = entry.summary!.claim.leaseId
    if (entry.leaseOwner !== browserClientId || !leaseId || activeLeaseId !== leaseId) {
      throw new LiveSessionRegistryError('invalid_lease', 'lease does not belong to this browser')
    }
    try {
      return await this.dispatch(processInstanceId, { type: 'release', leaseId })
    } finally {
      this.clearLease(entry)
      this.emit('claim_changed', entry.summary)
    }
  }

  /** Decision log; undefined when the registry runs without one (tests). */
  readonly audit?: LiveSessionAuditStore

  private recordAnswer(processInstanceId: string, browserClientId: string, command: { id: string; value?: string; cancelled?: boolean }, action: LiveSessionAuditAction): void {
    if (!this.audit) return
    const entry = this.entries.get(processInstanceId)
    const request = entry?.pendingUi.get(command.id)
    // The pending request may already be settled by another client; the answer still
    // happened, so record it with whatever context is left instead of dropping it.
    this.audit.record({
      processInstanceId,
      ...(entry?.summary?.sessionId ? { sessionId: entry.summary.sessionId } : {}),
      action,
      ...(request?.method ? { method: request.method } : {}),
      ...(request?.title ? { title: request.title } : {}),
      client: browserClientId.slice(0, 8),
    })
  }

  async sendBrowserCommand(processInstanceId: string, browserClientId: string, command: unknown): Promise<unknown> {
    const validated = validateLiveSessionCommand(command, true)
    if (validated.type !== 'resync' && validated.type !== 'input' && validated.type !== 'abort' && validated.type !== 'set_session_name' && validated.type !== 'get_models' && validated.type !== 'get_context' && validated.type !== 'set_model' && validated.type !== 'compact' && validated.type !== 'reload' && validated.type !== 'shutdown' && validated.type !== 'feature_command' && validated.type !== 'answer_ui' && validated.type !== 'answer_sudo' && validated.type !== 'get_queue' && validated.type !== 'cancel_queue_item') {
      throw new LiveSessionRegistryError('unsupported_command', 'browser command is not allowed')
    }
    if (validated.type === 'answer_ui' && this.entries.get(processInstanceId)?.pendingUi.get(validated.id)?.method === 'sudo') {
      throw new LiveSessionRegistryError('invalid_sudo_request', 'Sudo requires its dedicated authorization channel')
    }
    if (validated.type === 'answer_sudo') {
      const entry = this.entries.get(processInstanceId)
      const request = entry?.pendingUi.get(validated.id)
      if (request?.method !== 'sudo' || !request.expiresAt || request.expiresAt <= this.now()) {
        throw new LiveSessionRegistryError('invalid_sudo_request', 'Sudo request expired or unavailable')
      }
      // Never expose a bridge exception/result through the credential response.
      try {
        const result = await this.dispatch(processInstanceId, validated) as { accepted?: boolean }
        if (result?.accepted === true) this.recordAnswer(processInstanceId, browserClientId, validated, validated.cancelled === true ? 'cancelled' : 'authorized')
        return { accepted: result?.accepted === true }
      } catch {
        throw new LiveSessionRegistryError('sudo_answer_failed', 'Sudo authorization could not be delivered; check request status before retrying')
      }
    }
    // answer_ui settles a pending extension UI request (first answer wins), so it
    // is deliberately dispatchable without holding the lease.
    if (validated.type === 'answer_ui') {
      const result = await this.dispatch(processInstanceId, validated)
      const request = this.entries.get(processInstanceId)?.pendingUi.get(validated.id)
      const action: LiveSessionAuditAction = validated.cancelled === true
        ? 'cancelled'
        : request?.method === 'confirm'
          ? (validated.value === 'true' ? 'allowed' : validated.value === 'false' ? 'denied' : 'answered')
          : 'answered'
      this.recordAnswer(processInstanceId, browserClientId, validated, action)
      return result
    }
    if (validated.type === 'cancel_queue_item') {
      const result = await this.dispatch(processInstanceId, validated) as { cancelled?: boolean; remaining?: number } | undefined
      if (result?.cancelled === true && this.audit) {
        const entry = this.entries.get(processInstanceId)
        this.audit.record({
          processInstanceId,
          ...(entry?.summary?.sessionId ? { sessionId: entry.summary.sessionId } : {}),
          action: 'withdrawn',
          method: 'queue',
          client: browserClientId.slice(0, 8),
          detail: `剩余 ${typeof result.remaining === 'number' ? result.remaining : 0} 条`,
        })
      }
      return result
    }
    if (validated.type === 'resync' || validated.type === 'input' || validated.type === 'set_session_name' || validated.type === 'get_models' || validated.type === 'get_context' || validated.type === 'set_model' || validated.type === 'reload' || validated.type === 'shutdown' || validated.type === 'get_queue') return this.dispatch(processInstanceId, validated)

    this.requireLease(processInstanceId, browserClientId, validated.leaseId)
    return this.dispatch(processInstanceId, validated)
  }

  async releaseByBrowser(browserClientId: string): Promise<void> {
    const releases: Promise<unknown>[] = []
    for (const [processInstanceId, entry] of this.entries) {
      if (entry.leaseOwner !== browserClientId || !entry.summary?.claim.leaseId) continue
      releases.push(this.release(processInstanceId, browserClientId, entry.summary.claim.leaseId).catch(() => {
        this.clearLease(entry)
        this.emit('claim_changed', entry.summary)
      }))
    }
    await Promise.allSettled(releases)
  }

  /**
   * Reload every attached session in one shot — the bulk counterpart of the
   * per-session `重载` button, for when dashboard extensions, skills, prompts or
   * themes changed and every running Pi has to re-read them.
   *
   * Each session is dispatched independently so one unreachable process cannot
   * hold up the rest; per-session failures are collected rather than thrown.
   * Subagent child processes are skipped: restarting one mid-run would silently
   * discard the task it is executing.
   */
  async reloadAll(): Promise<LiveSessionReloadResult> {
    const sessions = this.list()
    const reloaded: string[] = []
    const skipped: string[] = []
    const failed: LiveSessionReloadResult['failed'] = []
    await Promise.all(sessions.map(async session => {
      if (session.role === 'subagent') { skipped.push(session.processInstanceId); return }
      try {
        await this.dispatch(session.processInstanceId, { type: 'reload' })
        reloaded.push(session.processInstanceId)
      } catch (error) {
        failed.push({
          processInstanceId: session.processInstanceId,
          code: error instanceof LiveSessionRegistryError ? error.code : 'reload_failed',
          message: error instanceof Error ? error.message : String(error),
        })
      }
    }))
    // Dispatches settle in arbitrary order; report in the sidebar's own order.
    const rank = new Map(sessions.map((session, index) => [session.processInstanceId, index]))
    const byRank = (left: string, right: string) => (rank.get(left) ?? 0) - (rank.get(right) ?? 0)
    return {
      reloaded: reloaded.sort(byRank),
      skipped: skipped.sort(byRank),
      failed: failed.sort((left, right) => byRank(left.processInstanceId, right.processInstanceId)),
    }
  }

  async stop(): Promise<void> {
    if (this.goalFileSyncTimer) clearInterval(this.goalFileSyncTimer)
    if (this.resyncRetryTimer) clearInterval(this.resyncRetryTimer)
    const entries = [...this.entries.values()]
    this.entries.clear()
    for (const entry of entries) {
      if (entry.reconnectTimer) clearTimeout(entry.reconnectTimer)
      this.clearLease(entry)
      this.rejectPending(entry, 'broker_stopped', 'live session broker stopped')
      entry.transport.close?.()
    }
    this.removeAllListeners()
  }

  cleanup(): Promise<void> {
    return this.stop()
  }

  private timelineIdentity(event: LiveSessionEventMessage['event']): string | undefined {
    const data = resultRecord(event.data)
    const message = resultRecord(data?.message)
    const id = data?.messageId ?? data?.toolCallId ?? data?.id ?? message?.id
    if (typeof id === 'string') return id
    if (event.type.startsWith('message_') && typeof message?.role === 'string') return `message:${message.role}`
    if (event.type.startsWith('tool_execution_') && typeof data?.toolName === 'string') return `tool:${data.toolName}`
    return undefined
  }

  /**
   * Drop pi's per-turn copy of the full context prefix while retaining turn_end
   * as an activity boundary (including turnIndex, message and toolResults).
   * Copy the event/data objects because the original may still be published elsewhere.
   */
  private slimEvent(event: LiveSessionEventMessage['event']): LiveSessionEventMessage['event'] {
    if (event.type !== 'turn_end') return event
    const data = resultRecord(event.data)
    if (!data || !('context' in data)) return event
    const { context: _omitted, ...rest } = data
    return { ...event, data: rest }
  }

  private appendTimelineEvent(entry: Entry, event: LiveSessionEventMessage['event']): void {
    const type = event.type
    if (type === 'message_start') return
    // Dialog and notify events surface as pending-dialog / notification state, not
    // as transcript rows. They are also replayed on resync, so keeping them out of
    // the timeline avoids duplicate "extension ui" noise.
    if (type === 'extension_ui' || type === 'extension_ui_closed' || type === 'extension_ui_notify') return
    // Live telemetry (context usage + compaction trigger) is a summary patch, not a
    // transcript row: it carries no message and would render as a stray bubble.
    if (type === 'summary_update') return
    if (type === 'message_entry') {
      // The bridge can only read a message's session-entry id AFTER pi persists
      // it, so it publishes the id as a follow-up event. Fold it into the message
      // it belongs to (the nearest preceding `message_end` — nothing else can
      // complete in the one macrotask in between) and never render the carrier.
      const raw = resultRecord(event.data)?.entryId
      const entryId = typeof raw === 'string' ? raw : undefined
      if (entryId) {
        for (let index = entry.entries.length - 1; index >= 0; index--) {
          const candidate = resultRecord(entry.entries[index])
          if (candidate?.type !== 'message_end') continue
          const data = resultRecord(candidate.data) ?? {}
          entry.entries[index] = { ...candidate, data: { ...data, entryId } }
          break
        }
      }
      return
    }
    const identity = this.timelineIdentity(event)
    const matches = (candidate: unknown, candidateType: string): boolean => {
      const record = resultRecord(candidate)
      if (!record || record.type !== candidateType) return false
      const candidateIdentity = this.timelineIdentity(record as LiveSessionEventMessage['event'])
      return identity ? candidateIdentity === identity : true
    }
    if (type === 'live_feature_snapshot') {
      const feature = resultRecord(event.data)?.feature
      let index = -1
      for (let candidateIndex = entry.entries.length - 1; candidateIndex >= 0; candidateIndex--) {
        const candidate = resultRecord(entry.entries[candidateIndex])
        if (candidate?.type !== type) continue
        if (resultRecord(candidate.data)?.feature === feature) { index = candidateIndex; break }
      }
      if (index >= 0) entry.entries[index] = event
      else entry.entries.push(event)
      return
    }
    if (type === 'message_update' || type === 'tool_execution_update') {
      let index = -1
      for (let candidateIndex = entry.entries.length - 1; candidateIndex >= 0; candidateIndex--) {
        if (matches(entry.entries[candidateIndex], type)) { index = candidateIndex; break }
      }
      const next = type === 'message_update' ? foldMessageUpdate(event, entry.entries[index]) : event
      if (!next) return
      if (index >= 0) entry.entries[index] = next
      else entry.entries.push(next)
      return
    }
    if (type === 'message_end') {
      entry.entries = entry.entries.filter(candidate => !matches(candidate, 'message_update'))
      const serialized = JSON.stringify(event.data)
      const duplicate = entry.entries.slice(-3).some(candidate => {
        const record = resultRecord(candidate)
        return record?.type === 'message_end' && JSON.stringify(record.data) === serialized
      })
      if (!duplicate) entry.entries.push(event)
      return
    }
    if (type === 'tool_execution_end') {
      entry.entries = entry.entries.filter(candidate => !matches(candidate, 'tool_execution_update') && !matches(candidate, 'tool_execution_start'))
      entry.entries.push(event)
      return
    }
    entry.entries.push(event)
  }

  /**
   * Record the status the bridge itself reported.
   *
   * Taken from the wire payload (snapshot / patch), never from `summary.status`:
   * that field holds the aggregate, so reading it back after a child started
   * would launder the child's activity into this session's own state.
   */
  private absorbOwnStatus(entry: Entry, status: LiveSessionSummary['status'] | undefined): void {
    if (status === 'idle' || status === 'running') entry.ownStatus = status
  }

  /**
   * Write a status, announcing it when it changed.
   *
   * The aggregate lives on `entry.summary`, so every write has to go through the
   * same `summary_changed` broadcast the browser and `list()` read — an
   * aggregate kept in a side table would drift from what the sidebar shows.
   */
  private publishStatus(entry: Entry, status: LiveSessionSummary['status'], announce = true): boolean {
    const summary = entry.summary
    if (!summary || summary.status === status) return false
    // `reconnecting` describes the entry, not the workload, so it is never masked
    // by an aggregate while the entry is waiting for its own resync.
    if (entry.awaitingResync && status !== 'reconnecting') return false
    summary.status = status
    if (announce) this.emit('summary_changed', { ...summary, claim: { ...summary.claim } })
    return true
  }

  /**
   * Activity lives on the subagent's own row, so its ancestors have to be
   * re-derived whenever a lineage link changes.
   *
   * This is an identity/state fold over the current entries — never a counter
   * carried between events, which cannot be made correct across a reconnect,
   * a missed event, or a child that dies without one.
   */
  private reconcileStatus(entry: Entry, announce = true): boolean {
    const summary = entry.summary
    if (!summary || entry.awaitingResync || !entry.ownStatus) return false
    const want: LiveSessionSummary['status'] = entry.ownStatus === 'running' || this.lineageBusy(summary.sessionId)
      ? 'running'
      : 'idle'
    return this.publishStatus(entry, want, announce)
  }

  /** True when any attached descendant of this session is working, at any depth. */
  private lineageBusy(rootSessionId: string): boolean {
    if (!rootSessionId) return false
    const children = new Map<string, Entry[]>()
    for (const candidate of this.entries.values()) {
      const parentSessionId = candidate.summary?.parentSessionId
      if (!parentSessionId) continue
      const bucket = children.get(parentSessionId)
      if (bucket) bucket.push(candidate)
      else children.set(parentSessionId, [candidate])
    }
    const seen = new Set([rootSessionId])
    const queue = [rootSessionId]
    while (queue.length) {
      for (const child of children.get(queue.shift()!) ?? []) {
        const sessionId = child.summary?.sessionId
        if (!child.attached || !sessionId || seen.has(sessionId)) continue
        if (this.effectiveStatus(child) === 'running') return true
        seen.add(sessionId)
        queue.push(sessionId)
      }
    }
    return false
  }

  /** A child that is mid-reconnect keeps the status it last reported, so its ancestors do not read a blip as "finished". */
  private effectiveStatus(entry: Entry): LiveSessionSummary['status'] | undefined {
    return entry.ownStatus ?? entry.summary?.status
  }

  /**
   * Re-derive the published status of every ancestor of `entry` (nearest first),
   * broadcasting each change once.
   */
  private republishAncestorSummaries(entry: Entry, visited: Set<string>): void {
    if (!entry.summary) return
    for (const ancestor of this.ancestorEntries(entry)) {
      if (!ancestor.attached || !ancestor.summary || visited.has(ancestor.summary.sessionId)) continue
      visited.add(ancestor.summary.sessionId)
      this.reconcileStatus(ancestor)
      this.republishAncestorSummaries(ancestor, visited)
    }
  }

  /** Walk `parentSessionId` links upward through the attached entries (nested lineage included). */
  private ancestorEntries(entry: Entry): Entry[] {
    const bySessionId = new Map<string, Entry>()
    for (const candidate of this.entries.values()) {
      const sessionId = candidate.summary?.sessionId
      if (candidate.attached && sessionId) bySessionId.set(sessionId, candidate)
    }
    const ancestors: Entry[] = []
    const seen = new Set<string>()
    let current: Entry | undefined = entry
    for (;;) {
      const parentSessionId: string | undefined = current?.summary?.parentSessionId
      if (!parentSessionId || seen.has(parentSessionId)) return ancestors
      seen.add(parentSessionId)
      const parent = bySessionId.get(parentSessionId)
      if (!parent || parent === entry) return ancestors
      ancestors.push(parent)
      current = parent
    }
  }

  /** Apply the lineage aggregate to a copy of a stored summary, on every read path. */
  private publishableSummary(summary: LiveSessionSummary): LiveSessionSummary {
    const copy = { ...summary, claim: { ...summary.claim } }
    if (copy.status !== 'reconnecting' && this.lineageBusy(copy.sessionId)) copy.status = 'running'
    return copy
  }

  private projectEvent(entry: Entry, message: LiveSessionEventMessage): boolean {
    const summary = entry.summary
    if (!summary) return false
    const { sessionName, model, thinkingLevel, contextUsage, compact, compacting } = summary
    const statusBefore = this.effectiveStatus(entry)
    const data = resultRecord(message.event.data)
    if (message.event.type === 'agent_start') entry.ownStatus = 'running'
    if (message.event.type === 'agent_settled') entry.ownStatus = 'idle'
    if (message.event.type === 'session_info_changed' && (typeof data?.name === 'string' || data?.name === null)) {
      summary.sessionName = typeof data.name === 'string' ? data.name : undefined
    }
    if (message.event.type === 'model_select') {
      const model = resultRecord(data?.model)
      if (typeof model?.provider === 'string' && typeof model.id === 'string') summary.model = { provider: model.provider, id: model.id }
    }
    if (message.event.type === 'thinking_level_select' && typeof data?.level === 'string') summary.thinkingLevel = data.level
    // Live summary patches. Without this the summary keeps whatever the last
    // SNAPSHOT carried — and snapshots are only built at connect / resync / tree /
    // fork, so a session that never had an event-sequence gap displayed the value
    // from its own first second (0 tokens for a fresh session) forever, and a
    // status change pi made without an agent event (a compaction, a reload landing
    // mid-work) left the dashboard claiming “工作中”.
    if (message.event.type === 'summary_update') {
      const patch = parseLiveSessionSummaryPatch(data)
      if (patch) {
        applyLiveSessionSummaryPatch(summary, patch)
        this.absorbOwnStatus(entry, patch.status)
      }
    }
    // Re-derive what this row displays: its own status, unless a descendant is
    // still working. Announcing is left to `applyEvent`, so one event still
    // produces exactly one `summary_changed` frame.
    const aggregateChanged = this.reconcileStatus(entry, false)
    if (message.event.type === 'extension_ui' || message.event.type === 'extension_ui_closed') {
      // Mirror the bridge's one-shot dialog events so a browser that reconnects
      // (or comes back to this page) can re-open an unanswered dialog instead of
      // leaving pi blocked on a request nobody can see.
      const uiId = typeof data?.id === 'string' ? data.id : undefined
      if (uiId) {
        if (message.event.type === 'extension_ui') entry.pendingUi.set(uiId, uiRequestFromEvent(uiId, data))
        else entry.pendingUi.delete(uiId)
      }
    }
    if (message.event.type === 'claim_changed') {
      const claim = resultRecord(data?.claim)
      if (claim?.state === 'unclaimed') {
        this.clearLease(entry)
      } else if (claim?.state === 'claimed' && typeof claim.leaseId === 'string' && typeof claim.expiresAt === 'number' && entry.leaseOwner) {
        summary.claim = { state: 'claimed', leaseId: claim.leaseId, expiresAt: claim.expiresAt }
        this.scheduleLeaseExpiry(entry, claim.expiresAt)
      }
      this.emit('claim_changed', summary)
    }
    // Cursor/activity advance on every event; only projected display values warrant a list frame.
    return aggregateChanged || this.effectiveStatus(entry) !== statusBefore
      || summary.sessionName !== sessionName || summary.thinkingLevel !== thinkingLevel
      || summary.model?.provider !== model?.provider || summary.model?.id !== model?.id
      || (message.event.type === 'summary_update' && (!isDeepStrictEqual(summary.contextUsage, contextUsage)
        || !isDeepStrictEqual(summary.compact, compact) || !isDeepStrictEqual(summary.compacting, compacting)))
  }

  private requireConnection(processInstanceId: string, transport: LiveSessionTransport): Entry {
    const entry = this.entries.get(processInstanceId)
    if (!entry || entry.transport !== transport) throw new LiveSessionRegistryError('connection_mismatch', 'message does not belong to this connection')
    return entry
  }

  private requireAttached(processInstanceId: string): Entry {
    const entry = this.entries.get(processInstanceId)
    if (!entry?.attached || !entry.summary) throw new LiveSessionRegistryError('live_session_not_found', 'live session not found')
    return entry
  }

  private requireLease(processInstanceId: string, browserClientId: string, leaseId: string): Entry {
    const entry = this.requireAttached(processInstanceId)
    if (entry.leaseOwner !== browserClientId || entry.summary!.claim.state !== 'claimed' || entry.summary!.claim.leaseId !== leaseId) {
      throw new LiveSessionRegistryError('invalid_lease', 'lease does not belong to this browser')
    }
    return entry
  }

  private dispatchNow(entry: Entry, command: LiveSessionCommand): Promise<unknown> {
    const requestId = randomUUID()
    const envelope: LiveSessionCommandEnvelope = {
      type: 'command',
      requestId,
      processInstanceId: entry.hello.processInstanceId,
      command,
    }
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        entry.pending.delete(requestId)
        reject(new LiveSessionRegistryError('command_timeout', 'live session command timed out'))
      }, this.commandTimeoutMs)
      timer.unref?.()
      entry.pending.set(requestId, { resolve, reject, timer })
      try { entry.transport.send(envelope) } catch (error) {
        clearTimeout(timer)
        entry.pending.delete(requestId)
        reject(error instanceof Error ? error : new Error(String(error)))
      }
    })
  }

  private sendResync(entry: Entry): void {
    const envelope: LiveSessionCommandEnvelope = {
      type: 'command',
      requestId: randomUUID(),
      processInstanceId: entry.hello.processInstanceId,
      command: { type: 'resync' },
    }
    try { entry.transport.send(envelope) } catch {}
  }

  /**
   * Re-ask for a snapshot while an entry is waiting for one.
   *
   * `sendResync` fires once, at the moment a sequence gap is seen; if that
   * request (or the snapshot it triggers) is lost, nothing asks again and the
   * entry silently drops every following event until the dashboard restarts.
   * One cheap retry per sweep makes that state self-healing.
   */
  private retryResync(): void {
    for (const entry of this.entries.values()) {
      if (!entry.summary || !entry.awaitingResync) continue
      this.sendResync(entry)
    }
  }

  private detailOf(entry: Entry, tailEntries = DEFAULT_SNAPSHOT_TAIL_ENTRIES): WindowedLiveSessionDetail {
    const totalEntries = entry.entries.length
    return {
      summary: this.publishableSummary(entry.summary!),
      replayEpoch: entry.replayEpoch,
      entries: entry.entries.slice(Math.max(0, totalEntries - tailEntries)).map(replayableEntry),
      totalEntries,
      ...(totalEntries > tailEntries ? { entriesTruncated: true as const } : {}),
      pendingUi: [...entry.pendingUi.values()],
      ...(entry.goal ? { goal: entry.goal } : {}),
    }
  }

  private rejectPending(entry: Entry, code: string, message: string): void {
    for (const pending of entry.pending.values()) {
      clearTimeout(pending.timer)
      pending.reject(new LiveSessionRegistryError(code, message))
    }
    entry.pending.clear()
  }

  private scheduleLeaseExpiry(entry: Entry, expiresAt: number): void {
    if (entry.leaseTimer) clearTimeout(entry.leaseTimer)
    entry.leaseTimer = setTimeout(() => {
      this.clearLease(entry)
      if (entry.summary) this.emit('claim_changed', entry.summary)
    }, Math.max(0, expiresAt - this.now()))
    entry.leaseTimer.unref?.()
  }

  private clearLease(entry: Entry): void {
    if (entry.leaseTimer) clearTimeout(entry.leaseTimer)
    entry.leaseTimer = undefined
    entry.leaseOwner = undefined
    if (entry.summary) entry.summary.claim = { state: 'unclaimed' }
  }
}

function defaultAuditStore(): LiveSessionAuditStore | undefined {
  // Vitest constructs registries per test; a shared audit file would leak between them.
  return process.env.VITEST ? undefined : new LiveSessionAuditStore()
}

export const liveSessionRegistry = new LiveSessionRegistry({ audit: defaultAuditStore() })
