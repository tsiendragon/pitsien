import { describe, it, expect, vi, beforeEach } from 'vitest'
import { render, screen, waitFor } from '@testing-library/react'
import type { LiveSessionSummary } from '@shared/live-sessions'
import type { CacheHitRatio, CacheHitStats } from '@shared/usage'
import LiveSessionsList from '../features/live-sessions/LiveSessionsList'

function session(processInstanceId: string, pid: number): LiveSessionSummary {
  return {
    processInstanceId,
    sessionId: `session-${processInstanceId}`,
    pid,
    cwd: `~/repos/app-${pid}`,
    canonicalCwd: `~/repos/app-${pid}`,
    mode: 'tui',
    capabilities: ['session_shutdown'],
    status: 'idle',
    claim: { state: 'unclaimed' },
    startedAt: pid,
    lastActivityAt: Date.now() - pid * 60_000,
    revision: 1,
    eventSequence: 0,
  }
}

const ratio = (cacheReadTokens: number, promptTokens: number, turns: number): CacheHitRatio => ({
  cacheReadTokens,
  promptTokens,
  hitPercent: promptTokens > 0 ? (cacheReadTokens / promptTokens) * 100 : null,
  turns,
})

function stats(over: Partial<CacheHitStats> = {}): CacheHitStats {
  return {
    global: ratio(905, 1000, 5000),
    month: '2026-11',
    monthHit: ratio(949, 1000, 100),
    sessions: {
      'session-pid-a': {
        sessionId: 'session-pid-a',
        latest: ratio(11_900, 12_300, 1),
        cumulative: ratio(1_155_000, 1_200_000, 742),
        lastAt: 1,
      },
      'session-pid-b': {
        sessionId: 'session-pid-b',
        latest: { cacheReadTokens: 0, promptTokens: 0, hitPercent: null, turns: 0 },
        cumulative: ratio(500, 1000, 3),
        lastAt: 2,
      },
    },
    generatedAt: 1,
    partial: false,
    scannedFiles: ['2026-11.jsonl'],
    ...over,
  }
}

function mockFetch(cacheHit: CacheHitStats | 'fail') {
  const fetchMock = vi.fn(async (url: string) => {
    const ok = (payload: unknown) => ({ ok: true, status: 200, json: async () => payload })
    if (url.startsWith('/api/usage/cache-hit')) {
      if (cacheHit === 'fail') return { ok: false, status: 500, json: async () => ({}) }
      return ok(cacheHit)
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

const sessions = [session('pid-a', 101), session('pid-b', 102)]
const rowOf = (container: HTMLElement, id: string) => container.querySelector(`[data-live-row="session-${id}"]`) as HTMLElement

describe('LiveSessionsList cache-hit badge', () => {
  beforeEach(() => { vi.restoreAllMocks(); window.localStorage.clear() })

  it('shows the latest hit percent with only two percentages in the tooltip', async () => {
    mockFetch(stats())
    const { container } = render(<LiveSessionsList sessions={sessions} activeId="pid-a" onSelect={() => {}} />)
    await waitFor(() => expect(rowOf(container, 'pid-a').querySelector('[data-cache-hit-badge]')).not.toBeNull())
    const badge = rowOf(container, 'pid-a').querySelector('[data-cache-hit-badge]') as HTMLElement
    expect(badge.textContent).toBe('⚡97%')
    expect(badge.className).toContain('text-ok')
    expect(badge.className).toContain('shrink-0')
    expect(badge.className).not.toContain('group-hover:hidden')
    expect(badge.className).not.toContain('group-focus-within:hidden')
    const title = badge.getAttribute('title') ?? ''
    expect(title).toBe('最近一轮 96.7%\n本会话累计 96.3%')
    expect(title).not.toContain('全站')
    expect(title).not.toContain('prompt tokens')
    expect(title.replace('最近一轮', '').replace('本会话累计', '')).not.toContain('轮')
  })

  it('draws no badge when latest.hitPercent is null', async () => {
    mockFetch(stats())
    const { container } = render(<LiveSessionsList sessions={sessions} activeId="pid-a" onSelect={() => {}} />)
    await waitFor(() => expect(container.querySelector('[data-cache-hit-badge]')).not.toBeNull())
    expect(rowOf(container, 'pid-b')).not.toBeNull()
    expect(rowOf(container, 'pid-b').querySelector('[data-cache-hit-badge]')).toBeNull()
  })

  it('still shows the row badge while the scan is partial, with no header text', async () => {
    mockFetch(stats({ partial: true }))
    const { container } = render(<LiveSessionsList sessions={sessions} activeId="pid-a" onSelect={() => {}} />)
    await waitFor(() => expect(rowOf(container, 'pid-a').querySelector('[data-cache-hit-badge]')?.textContent).toBe('⚡97%'))
    expect(screen.queryByText(/统计中/)).toBeNull()
    expect(container.querySelector('[data-cache-hit-global]')).toBeNull()
  })

  it('has no global figure in the header and survives a failing endpoint', async () => {
    mockFetch(stats())
    const first = render(<LiveSessionsList sessions={sessions} activeId="pid-a" onSelect={() => {}} />)
    await waitFor(() => expect(rowOf(first.container, 'pid-a').querySelector('[data-cache-hit-badge]')).not.toBeNull())
    expect(first.container.querySelector('[data-cache-hit-global]')).toBeNull()
    expect(first.container.textContent).not.toContain('全站')
    first.unmount()

    mockFetch('fail')
    const { container } = render(<LiveSessionsList sessions={sessions} activeId="pid-a" onSelect={() => {}} />)
    await waitFor(() => expect(rowOf(container, 'pid-a')).not.toBeNull())
    expect(container.querySelector('[data-cache-hit-badge]')).toBeNull()
    expect(container.querySelector('[data-cache-hit-global]')).toBeNull()
  })

  it('re-pulls while partial, passes sorted session ids, and keeps the badge visible on hover', async () => {
    const fetchMock = mockFetch(stats({ partial: true }))
    const done = stats()
    let calls = 0
    fetchMock.mockImplementation(async (url: string) => {
      const ok = (payload: unknown) => ({ ok: true, status: 200, json: async () => payload })
      if (url.startsWith('/api/usage/cache-hit')) { calls += 1; return ok(calls >= 2 ? done : stats({ partial: true })) }
      if (url === '/api/live-session-groups') return ok({ groups: [] })
      if (url === '/api/live-session-order') return ok({ order: [], sectionOrder: [] })
      if (url === '/api/live-session-meta') return ok({ meta: {} })
      return ok({})
    })
    const { container } = render(<LiveSessionsList sessions={sessions} activeId="pid-a" onSelect={() => {}} />)
    await waitFor(() => expect(calls).toBeGreaterThanOrEqual(2), { timeout: 4000 })
    await waitFor(() => expect(container.querySelector('[data-cache-hit-badge]')).not.toBeNull(), { timeout: 4000 })
    const urls = fetchMock.mock.calls.map(c => String(c[0])).filter(u => u.startsWith('/api/usage/cache-hit'))
    expect(urls[0]).toBe('/api/usage/cache-hit?sessions=session-pid-a,session-pid-b')
    expect(container.querySelector('[data-cache-hit-badge]')?.className).not.toContain('group-hover:hidden')
  }, 10_000)
})
