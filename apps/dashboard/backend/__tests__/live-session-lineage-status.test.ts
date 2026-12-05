/**
 * A busy subagent is a busy parent.
 *
 * The sidebar renders `registry.list()` and the `summary_changed` broadcast from
 * the same summary, so the aggregate has to live there: a main session whose own
 * agent settled while its child is still running must read `running`, and must
 * fall back to `idle` only once every descendant is terminal. These tests pin
 * that fold down for concurrent children, nested lineage, child exit/close and
 * reconnect, and check that the realtime projection and a fresh `list()` agree.
 */
import { afterEach, describe, expect, it, vi } from 'vitest'
import { LiveSessionRegistry } from '../live-sessions/registry.js'
import type { LiveSessionEventMessage, LiveSessionSummary } from '../../shared/src/live-sessions.js'

const CWD = '/tmp/root/task'
const cleanups: (() => unknown)[] = []
afterEach(async () => {
  await Promise.allSettled(cleanups.splice(0).map(cleanup => cleanup()))
})

type Transport = { send(message: unknown): void }

function summary(overrides: Partial<LiveSessionSummary> & Pick<LiveSessionSummary, 'processInstanceId' | 'sessionId'>): LiveSessionSummary {
  return {
    pid: 4242,
    cwd: CWD,
    canonicalCwd: CWD,
    mode: 'tui',
    status: 'idle',
    claim: { state: 'unclaimed' },
    startedAt: 1,
    lastActivityAt: 2,
    revision: 1,
    eventSequence: 0,
    ...overrides,
  } as LiveSessionSummary
}

function hello(processInstanceId: string, sessionId: string, pid: number) {
  return { type: 'hello', protocolVersion: 2, brokerToken: 'token', processInstanceId, pid, cwd: CWD, mode: 'tui', sessionId } as const
}

/** Attach one bridge connection whose snapshot already carries its lineage. */
function attach(registry: LiveSessionRegistry, options: {
  processInstanceId: string
  sessionId: string
  pid?: number
  role?: 'main' | 'subagent'
  parentSessionId?: string
  status?: LiveSessionSummary['status']
  startedAt?: number
}): Transport {
  const transport: Transport = { send() {} }
  const pid = options.pid ?? 4242
  const row = summary({
    processInstanceId: options.processInstanceId,
    sessionId: options.sessionId,
    pid,
    startedAt: options.startedAt ?? 1,
    status: options.status ?? 'idle',
    ...(options.role ? { role: options.role } : {}),
    ...(options.parentSessionId ? { parentSessionId: options.parentSessionId } : {}),
  })
  registry.connect(hello(options.processInstanceId, options.sessionId, pid), CWD, transport)
  registry.applySnapshot({ type: 'snapshot', processInstanceId: options.processInstanceId, revision: 1, sequence: 0, summary: row, entries: [] }, transport, CWD)
  return transport
}

function newRegistry(options: { disconnectGraceMs?: number } = {}): LiveSessionRegistry {
  const registry = new LiveSessionRegistry({
    commandTimeoutMs: 1_000,
    goalFileSyncIntervalMs: 0,
    resyncRetryIntervalMs: 0,
    ...options,
  })
  cleanups.push(() => registry.stop())
  return registry
}

/** Apply one event to one session's own cursor. */
function emit(registry: LiveSessionRegistry, transport: Transport, processInstanceId: string, sequence: number, type: string) {
  const frame: LiveSessionEventMessage = { type: 'event', processInstanceId, sequence, event: { type, data: {} } as LiveSessionEventMessage['event'] }
  expect(registry.applyEvent(frame, transport)).toBe(true)
}

function statusOf(registry: LiveSessionRegistry, processInstanceId: string) {
  return registry.list().find(row => row.processInstanceId === processInstanceId)?.status
}

/** Order-independent view of the list; rows sort by `startedAt`, not by test intent. */
function byId(registry: LiveSessionRegistry) {
  return Object.fromEntries(registry.list().map(row => [row.processInstanceId, row.status]))
}

/** Sequence counters per session so a helper call never has to track them by hand. */
function emitter(registry: LiveSessionRegistry) {
  const sequences = new Map<string, number>()
  return (transport: Transport, processInstanceId: string, type: string) => {
    const next = (sequences.get(processInstanceId) ?? 0) + 1
    sequences.set(processInstanceId, next)
    emit(registry, transport, processInstanceId, next, type)
  }
}

describe('LiveSessionRegistry lineage status', () => {
  it('keeps a parent running until every concurrent child is terminal', () => {
    const registry = newRegistry()
    const send = emitter(registry)
    attach(registry, { processInstanceId: 'process-parent', sessionId: 'session-parent', role: 'main' })
    const first = attach(registry, { processInstanceId: 'process-child-1', sessionId: 'session-child-1', pid: 5151, role: 'subagent', parentSessionId: 'session-parent' })
    const second = attach(registry, { processInstanceId: 'process-child-2', sessionId: 'session-child-2', pid: 6161, role: 'subagent', parentSessionId: 'session-parent', startedAt: 2 })
    expect(statusOf(registry, 'process-parent')).toBe('idle')

    send(first, 'process-child-1', 'agent_start')
    expect(byId(registry)).toEqual({
      'process-parent': 'running',
      'process-child-1': 'running',
      'process-child-2': 'idle',
    })

    send(second, 'process-child-2', 'agent_start')
    expect(statusOf(registry, 'process-parent')).toBe('running')
    expect(statusOf(registry, 'process-child-2')).toBe('running')

    send(first, 'process-child-1', 'agent_settled')
    expect(statusOf(registry, 'process-child-1')).toBe('idle')
    // One child left: the parent must not fall back to idle yet.
    expect(statusOf(registry, 'process-parent')).toBe('running')

    send(second, 'process-child-2', 'agent_settled')
    expect(statusOf(registry, 'process-parent')).toBe('idle')
  })

  it('re-enters running when a child starts while the parent is already idle', () => {
    const registry = newRegistry()
    const send = emitter(registry)
    attach(registry, { processInstanceId: 'process-parent', sessionId: 'session-parent', role: 'main' })
    const child = attach(registry, { processInstanceId: 'process-child', sessionId: 'session-child', pid: 5252, role: 'subagent', parentSessionId: 'session-parent' })
    expect(statusOf(registry, 'process-parent')).toBe('idle')

    send(child, 'process-child', 'agent_start')
    expect(statusOf(registry, 'process-parent')).toBe('running')

    send(child, 'process-child', 'agent_settled')
    expect(statusOf(registry, 'process-parent')).toBe('idle')
  })

  it('does not let a settled main agent mask a child that is still running', () => {
    const registry = newRegistry()
    const send = emitter(registry)
    const parent = attach(registry, { processInstanceId: 'process-parent', sessionId: 'session-parent', role: 'main' })
    const child = attach(registry, { processInstanceId: 'process-child', sessionId: 'session-child', pid: 5353, role: 'subagent', parentSessionId: 'session-parent' })

    send(parent, 'process-parent', 'agent_start')
    send(child, 'process-child', 'agent_start')
    send(parent, 'process-parent', 'agent_settled')
    expect(statusOf(registry, 'process-parent')).toBe('running')

    // A status patch from the bridge says the same thing; it must not override the child either.
    registry.applyEvent({
      type: 'event', processInstanceId: 'process-parent', sequence: 3,
      event: { type: 'summary_update', data: { status: 'idle' } },
    }, parent)
    expect(statusOf(registry, 'process-parent')).toBe('running')

    send(child, 'process-child', 'agent_settled')
    expect(statusOf(registry, 'process-parent')).toBe('idle')
  })

  it('recomputes the parent when a child exits or is closed', async () => {
    const registry = newRegistry({ disconnectGraceMs: 20 })
    const send = emitter(registry)
    attach(registry, { processInstanceId: 'process-parent', sessionId: 'session-parent', role: 'main' })
    const crashed = attach(registry, { processInstanceId: 'process-crashed', sessionId: 'session-crashed', pid: 5454, role: 'subagent', parentSessionId: 'session-parent' })
    const closed = attach(registry, { processInstanceId: 'process-closed', sessionId: 'session-closed', pid: 5555, role: 'subagent', parentSessionId: 'session-parent', startedAt: 2 })

    send(crashed, 'process-crashed', 'agent_start')
    send(closed, 'process-closed', 'agent_start')
    expect(statusOf(registry, 'process-parent')).toBe('running')

    // Process gone: the broker drops the socket without a goodbye, so the child
    // only becomes terminal once the reconnect grace expires.
    registry.disconnect('process-crashed', crashed, 'connection_closed')
    await vi.waitFor(() => expect(Object.keys(byId(registry)).sort()).toEqual(['process-closed', 'process-parent']))
    expect(statusOf(registry, 'process-parent')).toBe('running')

    // Explicit close (`goodbye`): detached synchronously, no grace.
    registry.detach('process-closed', 'session_shutdown', closed)
    expect(statusOf(registry, 'process-parent')).toBe('idle')
    expect(Object.keys(byId(registry))).toEqual(['process-parent'])
  })

  it('keeps a reconnecting parent out of idle while a child settles during the grace', async () => {
    const registry = newRegistry({ disconnectGraceMs: 30 })
    const send = emitter(registry)
    const parent = attach(registry, { processInstanceId: 'process-parent', sessionId: 'session-parent', role: 'main' })
    const child = attach(registry, { processInstanceId: 'process-child', sessionId: 'session-child', pid: 5656, role: 'subagent', parentSessionId: 'session-parent' })
    send(child, 'process-child', 'agent_start')
    expect(statusOf(registry, 'process-parent')).toBe('running')

    registry.disconnect('process-parent', parent)
    expect(statusOf(registry, 'process-parent')).toBe('reconnecting')

    // The child finishing mid-reconnect must not turn the parent's row into `idle`.
    send(child, 'process-child', 'agent_settled')
    expect(statusOf(registry, 'process-parent')).toBe('reconnecting')
    expect(statusOf(registry, 'process-child')).toBe('idle')

    // A snapshot arriving within the grace ends the reconnect; its own status wins.
    const resumed: Transport = { send() {} }
    registry.connect(hello('process-parent', 'session-parent', 4242), CWD, resumed)
    registry.applySnapshot({
      type: 'snapshot', processInstanceId: 'process-parent', revision: 2, sequence: 2,
      summary: summary({ processInstanceId: 'process-parent', sessionId: 'session-parent', role: 'main', status: 'idle', revision: 2 }), entries: [],
    }, resumed, CWD)
    expect(statusOf(registry, 'process-parent')).toBe('idle')
    await new Promise(resolve => setTimeout(resolve, 60))
    expect(registry.list().map(row => row.processInstanceId)).toContain('process-parent')
  })

  it('aggregates on reconnect instead of trusting the snapshot alone', () => {
    const registry = newRegistry()
    const send = emitter(registry)
    const parent = attach(registry, { processInstanceId: 'process-parent', sessionId: 'session-parent', role: 'main' })
    attach(registry, { processInstanceId: 'process-child', sessionId: 'session-child', pid: 5757, role: 'subagent', parentSessionId: 'session-parent' })
    send(parent, 'process-parent', 'agent_start')
    send(parent, 'process-parent', 'agent_settled')
    expect(statusOf(registry, 'process-parent')).toBe('idle')

    // The child is still working when it attaches its own row after ours.
    const child = attach(registry, { processInstanceId: 'process-child-2', sessionId: 'session-child-2', pid: 5858, role: 'subagent', parentSessionId: 'session-parent', status: 'running', startedAt: 3 })
    expect(statusOf(registry, 'process-parent')).toBe('running')

    // ... and a reconnect that re-reports an idle parent still has to show the child.
    registry.disconnect('process-parent', parent)
    const resumed: Transport = { send() {} }
    registry.connect(hello('process-parent', 'session-parent', 4242), CWD, resumed)
    registry.applySnapshot({
      type: 'snapshot', processInstanceId: 'process-parent', revision: 2, sequence: 2,
      summary: summary({ processInstanceId: 'process-parent', sessionId: 'session-parent', role: 'main', status: 'idle', revision: 2 }), entries: [],
    }, resumed, CWD)
    expect(statusOf(registry, 'process-parent')).toBe('running')

    send(child, 'process-child-2', 'agent_settled')
    expect(statusOf(registry, 'process-parent')).toBe('idle')
  })

  it('solves nested lineage the same way', () => {
    const registry = newRegistry()
    const send = emitter(registry)
    attach(registry, { processInstanceId: 'process-root', sessionId: 'session-root', role: 'main' })
    attach(registry, { processInstanceId: 'process-child', sessionId: 'session-child', pid: 5959, role: 'subagent', parentSessionId: 'session-root', startedAt: 2 })
    const grandchild = attach(registry, { processInstanceId: 'process-grandchild', sessionId: 'session-grandchild', pid: 6060, role: 'subagent', parentSessionId: 'session-child', startedAt: 3 })

    send(grandchild, 'process-grandchild', 'agent_start')
    expect(statusOf(registry, 'process-root')).toBe('running')
    expect(statusOf(registry, 'process-child')).toBe('running')
    expect(statusOf(registry, 'process-grandchild')).toBe('running')

    send(grandchild, 'process-grandchild', 'agent_settled')
    expect(statusOf(registry, 'process-root')).toBe('idle')
    expect(statusOf(registry, 'process-child')).toBe('idle')
  })

  it('does not report a parent idle while a running child is only reconnecting', () => {
    const registry = newRegistry({ disconnectGraceMs: 50 })
    const send = emitter(registry)
    attach(registry, { processInstanceId: 'process-parent', sessionId: 'session-parent', role: 'main' })
    const child = attach(registry, { processInstanceId: 'process-child', sessionId: 'session-child', pid: 6262, role: 'subagent', parentSessionId: 'session-parent' })
    send(child, 'process-child', 'agent_start')
    expect(statusOf(registry, 'process-parent')).toBe('running')

    // The child's socket blips: its own row turns `reconnecting`, but it was
    // working and is expected back, so the parent must not claim it finished.
    registry.disconnect('process-child', child)
    expect(statusOf(registry, 'process-child')).toBe('reconnecting')
    expect(statusOf(registry, 'process-parent')).toBe('running')

    // Once the child really goes away, the parent is free to settle.
    registry.detach('process-child', 'session_shutdown', child)
    expect(statusOf(registry, 'process-parent')).toBe('idle')
  })

  it('takes the reconnect snapshot as the new own status, not the pre-blip one', () => {
    const registry = newRegistry({ disconnectGraceMs: 50 })
    const send = emitter(registry)
    attach(registry, { processInstanceId: 'process-parent', sessionId: 'session-parent', role: 'main' })
    const child = attach(registry, { processInstanceId: 'process-child', sessionId: 'session-child', pid: 6363, role: 'subagent', parentSessionId: 'session-parent' })
    send(child, 'process-child', 'agent_start')
    expect(statusOf(registry, 'process-parent')).toBe('running')

    registry.disconnect('process-child', child)
    expect(statusOf(registry, 'process-parent')).toBe('running')

    // It came back after finishing: the stale `running` must not leak into the
    // parent now that the bridge has spoken again.
    const resumed: Transport = { send() {} }
    registry.connect(hello('process-child', 'session-child', 6363), CWD, resumed)
    registry.applySnapshot({
      type: 'snapshot', processInstanceId: 'process-child', revision: 2, sequence: 2,
      summary: summary({
        processInstanceId: 'process-child', sessionId: 'session-child', pid: 6363,
        role: 'subagent', parentSessionId: 'session-parent', status: 'idle', revision: 2,
      }), entries: [],
    }, resumed, CWD)
    expect(statusOf(registry, 'process-child')).toBe('idle')
    expect(statusOf(registry, 'process-parent')).toBe('idle')
  })

  it('serves list(), get() and the summary broadcast from the same aggregate', () => {
    const registry = newRegistry()
    const send = emitter(registry)
    attach(registry, { processInstanceId: 'process-parent', sessionId: 'session-parent', role: 'main' })
    const child = attach(registry, { processInstanceId: 'process-child', sessionId: 'session-child', pid: 6161, role: 'subagent', parentSessionId: 'session-parent' })

    const broadcasts: LiveSessionSummary[] = []
    registry.on('summary_changed', (row: LiveSessionSummary) => {
      if (row.processInstanceId === 'process-parent') broadcasts.push(row)
    })

    send(child, 'process-child', 'agent_start')
    expect(broadcasts).toHaveLength(1)
    expect(broadcasts[0].status).toBe('running')

    const listed = registry.list().find(row => row.processInstanceId === 'process-parent')
    const detail = registry.get('process-parent')!.summary
    const usage = registry.getSummaryForUsage('process-parent')
    expect(listed).toEqual(broadcasts[0])
    expect(detail).toEqual(broadcasts[0])
    expect(usage).toEqual(broadcasts[0])

    send(child, 'process-child', 'agent_settled')
    expect(broadcasts).toHaveLength(2)
    expect(broadcasts[1].status).toBe('idle')
    expect(registry.list().find(row => row.processInstanceId === 'process-parent')).toEqual(broadcasts[1])
    expect(registry.get('process-parent')!.summary).toEqual(broadcasts[1])
  })
})