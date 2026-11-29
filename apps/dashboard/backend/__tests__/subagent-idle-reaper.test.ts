import { describe, expect, it, vi } from 'vitest'
import type { LiveSessionSummary } from '../../shared/src/live-sessions.js'
import {
  DEFAULT_SUBAGENT_IDLE_REAP_MS,
  DEFAULT_SUBAGENT_REAP_INTERVAL_MS,
  SubagentIdleReaper,
  subagentIdleReapMs,
  subagentReapIntervalMs,
} from '../live-sessions/subagent-idle-reaper.js'

function summary(overrides: Partial<LiveSessionSummary> = {}): LiveSessionSummary {
  return {
    processInstanceId: 'p1',
    sessionId: 's1',
    role: 'subagent',
    pid: 42,
    cwd: '/tmp',
    canonicalCwd: '/tmp',
    mode: 'rpc',
    status: 'idle',
    claim: { state: 'unclaimed' },
    startedAt: 1_000,
    lastActivityAt: 2_000,
    revision: 1,
    eventSequence: 0,
    ...overrides,
  }
}

describe('subagent idle reaper', () => {
  it('reclaims an idle subagent whose last event is older than the threshold', async () => {
    const closed: number[] = []
    const reaper = new SubagentIdleReaper({
      list: () => [summary({ lastActivityAt: 0, startedAt: 1_000 })],
      close: async target => { closed.push(target.pid) },
      idleMs: 30 * 60_000,
      now: () => 1_000 + 31 * 60_000,
      log: () => {},
    })
    const reaped = await reaper.sweep()
    expect(closed).toEqual([42])
    expect(reaped).toEqual([{ processInstanceId: 'p1', pid: 42, idleMs: 31 * 60_000 }])
  })

  it('leaves main sessions, busy subagents, and fresh activity alone', async () => {
    const closed: number[] = []
    const now = 10_000_000
    const reaper = new SubagentIdleReaper({
      list: () => [
        summary({ processInstanceId: 'main', role: 'main', lastActivityAt: 1 }),
        summary({ processInstanceId: 'busy', status: 'running', lastActivityAt: 1 }),
        summary({ processInstanceId: 'fresh', lastActivityAt: now - 60_000 }),
      ],
      close: async target => { closed.push(target.pid) },
      idleMs: 30 * 60_000,
      now: () => now,
      log: () => {},
    })
    expect(await reaper.sweep()).toEqual([])
    expect(closed).toEqual([])
  })

  it('treats a session with no timestamps as unknown instead of idling forever', async () => {
    const closed: number[] = []
    const reaper = new SubagentIdleReaper({
      list: () => [summary({ startedAt: 0, lastActivityAt: 0 })],
      close: async target => { closed.push(target.pid) },
      idleMs: 1,
      now: () => 10_000_000,
      log: () => {},
    })
    expect(await reaper.sweep()).toEqual([])
    expect(closed).toEqual([])
  })

  it('backs off after a failed close instead of retrying every sweep', async () => {
    let attempts = 0
    const now = { value: 10_000_000 }
    const reaper = new SubagentIdleReaper({
      list: () => [summary({ lastActivityAt: 1 })],
      close: async () => { attempts += 1; throw new Error('live_session_pid_unverifiable') },
      idleMs: 30 * 60_000,
      failureBackoffMs: 10 * 60_000,
      now: () => now.value,
      log: () => {},
    })
    await reaper.sweep()
    await reaper.sweep()
    expect(attempts).toBe(1)
    now.value += 11 * 60_000
    await reaper.sweep()
    expect(attempts).toBe(2)
  })

  it('does nothing when the threshold disables it', async () => {
    const closed: number[] = []
    const reaper = new SubagentIdleReaper({
      list: () => [summary({ lastActivityAt: 1 })],
      close: async target => { closed.push(target.pid) },
      idleMs: 0,
      now: () => 10_000_000,
      log: () => {},
    })
    expect(reaper.enabled).toBe(false)
    expect(await reaper.sweep()).toEqual([])
    reaper.start()
    expect(closed).toEqual([])
    reaper.stop()
  })

  it('does not start two closes for the same session', async () => {
    let resolveClose: (() => void) | undefined
    const close = vi.fn(() => new Promise<void>(resolve => { resolveClose = resolve }))
    const reaper = new SubagentIdleReaper({
      list: () => [summary({ lastActivityAt: 1 })],
      close,
      idleMs: 1,
      now: () => 10_000_000,
      log: () => {},
    })
    const first = reaper.sweep()
    await reaper.sweep()
    resolveClose?.()
    await first
    expect(close).toHaveBeenCalledTimes(1)
  })

  it('runs on its interval and stops cleanly', async () => {
    vi.useFakeTimers()
    try {
      const closed: number[] = []
      const reaper = new SubagentIdleReaper({
        list: () => [summary({ lastActivityAt: 1 })],
        close: async target => { closed.push(target.pid) },
        idleMs: 1,
        intervalMs: 1_000,
        now: () => 10_000_000,
        log: () => {},
      })
      reaper.start()
      await vi.advanceTimersByTimeAsync(1_100)
      expect(closed).toEqual([42])
      reaper.stop()
      await vi.advanceTimersByTimeAsync(5_000)
      expect(closed).toEqual([42])
    } finally {
      vi.useRealTimers()
    }
  })
})

describe('subagent idle reaper configuration', () => {
  it('defaults to thirty minutes and one minute', () => {
    expect(subagentIdleReapMs(undefined)).toBe(DEFAULT_SUBAGENT_IDLE_REAP_MS)
    expect(subagentReapIntervalMs(undefined)).toBe(DEFAULT_SUBAGENT_REAP_INTERVAL_MS)
  })

  it('accepts an explicit threshold, including zero to disable', () => {
    expect(subagentIdleReapMs('600000')).toBe(600_000)
    expect(subagentIdleReapMs('0')).toBe(0)
  })

  it('ignores unusable values instead of disabling the safeguard', () => {
    expect(subagentIdleReapMs('soon')).toBe(DEFAULT_SUBAGENT_IDLE_REAP_MS)
    expect(subagentIdleReapMs('-5')).toBe(DEFAULT_SUBAGENT_IDLE_REAP_MS)
    expect(subagentReapIntervalMs('0')).toBe(DEFAULT_SUBAGENT_REAP_INTERVAL_MS)
    expect(subagentReapIntervalMs('10')).toBe(5_000)
  })
})