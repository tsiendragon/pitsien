import { beforeEach, describe, expect, it, vi } from 'vitest'
import { render, waitFor } from '@testing-library/react'
import type { LiveSessionActivity, LiveSessionSummary } from '@shared/live-sessions'
import LiveSessionsList from '../features/live-sessions/LiveSessionsList'
import { formatLiveSessionActivity } from '../features/live-sessions/liveSessionActivity'

const NOW = 1_800_000_000_000

function activity(over: Partial<LiveSessionActivity> = {}): LiveSessionActivity {
  return {
    at: NOW - 3 * 60_000,
    kind: 'tool',
    label: 'bash · python3 verify.py',
    waitingOn: 0,
    busy: false,
    ...over,
  }
}

function session(over: Partial<LiveSessionSummary> = {}): LiveSessionSummary {
  return {
    processInstanceId: 'pid-a',
    sessionId: 'session/pid a',
    pid: 101,
    cwd: '~/repos/app',
    canonicalCwd: '~/repos/app',
    mode: 'tui',
    capabilities: ['session_shutdown'],
    status: 'idle',
    claim: { state: 'unclaimed' },
    startedAt: NOW - 3_600_000,
    lastActivityAt: NOW - 60_000,
    revision: 1,
    eventSequence: 0,
    ...over,
  }
}

function mockFetch(sessions: Record<string, LiveSessionActivity> | 'fail') {
  const fetchMock = vi.fn(async (url: string) => {
    const ok = (payload: unknown) => ({ ok: true, status: 200, json: async () => payload })
    if (url.startsWith('/api/live-sessions/activity')) {
      return sessions === 'fail'
        ? { ok: false, status: 500, json: async () => ({}) }
        : ok({ at: NOW, sessions })
    }
    if (url === '/api/live-session-groups') return ok({ groups: [] })
    if (url === '/api/live-session-order') return ok({ order: [], sectionOrder: [] })
    if (url === '/api/live-session-meta') return ok({ meta: {} })
    if (url === '/api/live-sessions/repo-candidates') return ok({ repos: [] })
    return ok({})
  })
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

const rowActivity = (container: HTMLElement) => container.querySelector('[data-live-session-activity]') as HTMLElement

describe('live session activity formatting', () => {
  it('uses 暂无 for missing data instead of a zero-age timestamp', () => {
    expect(formatLiveSessionActivity(undefined, 'running', NOW)).toBe('最近活动：暂无')
  })

  it('marks busy activity older than ten minutes as possibly stuck', () => {
    const text = formatLiveSessionActivity(activity({ at: NOW - 10 * 60_000 - 1, busy: true }), 'running', NOW)
    expect(text).toBe('最近活动：bash · python3 verify.py · 10 分钟前 · 可能卡住')
  })

  it('marks idle activity in a running session older than thirty minutes as possibly stuck', () => {
    const text = formatLiveSessionActivity(activity({ at: NOW - 30 * 60_000 - 1 }), 'running', NOW)
    expect(text).toBe('最近活动：bash · python3 verify.py · 30 分钟前 · 可能卡住')
  })

  it('exempts an idle session waiting for subagents even past both thresholds', () => {
    const text = formatLiveSessionActivity(activity({
      at: NOW - 31 * 60_000,
      kind: 'subagent',
      label: '子代理运行中 ×2',
      waitingOn: 2,
      busy: true,
    }), 'idle', NOW)
    expect(text).toBe('最近活动：子代理运行中 ×2（等 2 个子代理） · 31 分钟前')
  })

  it('does not flag normal progress', () => {
    expect(formatLiveSessionActivity(activity({ busy: true }), 'running', NOW))
      .toBe('最近活动：bash · python3 verify.py · 3 分钟前')
  })

  it('does not flag a stale idle session that is not running', () => {
    expect(formatLiveSessionActivity(activity({ at: NOW - 31 * 60_000 }), 'idle', NOW))
      .not.toContain('可能卡住')
  })
})

describe('LiveSessionsList activity line', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    vi.spyOn(Date, 'now').mockReturnValue(NOW)
    window.localStorage.clear()
  })

  it('renders 暂无 when the endpoint has no record and survives endpoint failure', async () => {
    mockFetch({})
    const first = render(<LiveSessionsList sessions={[session()]} onSelect={() => {}} />)
    await waitFor(() => expect(rowActivity(first.container).textContent).toBe('最近活动：暂无'))
    expect(rowActivity(first.container).textContent).not.toContain('0 分钟前')
    first.unmount()

    mockFetch('fail')
    const failed = render(<LiveSessionsList sessions={[session()]} onSelect={() => {}} />)
    await waitFor(() => expect(rowActivity(failed.container).textContent).toBe('最近活动：暂无'))
  })

  it('renders the label, waiting count and relative age with sorted double-encoded ids', async () => {
    const fetchMock = mockFetch({
      'session/pid a': activity({
        at: NOW - 45_000,
        kind: 'subagent',
        label: '子代理运行中 ×2',
        waitingOn: 2,
        busy: true,
      }),
    })
    const { container } = render(<LiveSessionsList sessions={[session()]} onSelect={() => {}} />)
    await waitFor(() => expect(rowActivity(container).textContent)
      .toBe('最近活动：子代理运行中 ×2（等 2 个子代理） · 45 秒前'))
    const activityUrl = fetchMock.mock.calls.map(call => String(call[0]))
      .find(url => url.startsWith('/api/live-sessions/activity'))
    expect(activityUrl).toBe('/api/live-sessions/activity?sessions=session%252Fpid%2520a')
  })

  it('shows the possible-stuck hint returned by the pure formatter', async () => {
    mockFetch({ 'session/pid a': activity({ at: NOW - 11 * 60_000, busy: true }) })
    const { container } = render(<LiveSessionsList sessions={[session({ status: 'running' })]} onSelect={() => {}} />)
    await waitFor(() => expect(rowActivity(container).textContent)
      .toBe('最近活动：bash · python3 verify.py · 11 分钟前 · 可能卡住'))
    expect(rowActivity(container).className).toContain('text-warn')
  })
})
