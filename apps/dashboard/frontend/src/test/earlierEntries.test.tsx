import { act, fireEvent, screen } from '@testing-library/react'
import { Routes, Route } from 'react-router-dom'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { LiveSessionSummary } from '@shared/live-sessions'
import LiveSessionPage from '../features/live-sessions/LiveSessionPage'
import { liveSessionApi } from '../features/live-sessions/api'
import { authenticated, liveSessionEvent, liveSessionSnapshot } from '../store/liveSessionsSlice'
import { createTestStore, renderWithProviders } from './helpers'

vi.mock('../features/live-sessions/LiveSessionsRuntime', () => ({ useLiveSessionsRefresh: () => ({ refresh: vi.fn() }) }))
vi.mock('../features/live-sessions/LiveSessionsList', () => ({ default: () => null }))

const summary: LiveSessionSummary = {
  processInstanceId: 'p', sessionId: 's', pid: 1, cwd: '/x', canonicalCwd: '/x', mode: 'tui',
  status: 'idle', claim: { state: 'unclaimed' }, startedAt: 1, lastActivityAt: 1, revision: 1, eventSequence: 0,
}
const message = (id: number) => ({ id: String(id), type: 'message', message: { role: 'user', content: `row ${id}` } })
const snapshot = { summary, entriesTruncated: true, totalEntries: 5, entries: [{ type: 'message_start' }, message(4)] }
const lastPage = { entries: [message(0)], hasMore: false, nextBefore: null }

function openPage(truncated = true) {
  const store = createTestStore()
  store.dispatch(authenticated())
  store.dispatch(liveSessionSnapshot({ ...snapshot, entriesTruncated: truncated }))
  const { container } = renderWithProviders(<Routes><Route path="/live-sessions/:processInstanceId" element={<LiveSessionPage />} /></Routes>, { route: '/live-sessions/p', store })
  const el = container.querySelector<HTMLDivElement>('[data-timeline-scroll]')!
  // Simulate layout from the committed DOM, not the already-updated Redux state.
  Object.defineProperties(el, {
    scrollHeight: { get: () => 500 + (el.textContent?.includes('row 0') ? 250 : 0) },
    clientHeight: { value: 450 },
  })
  el.scrollTop = 20
  return { el, store }
}

beforeEach(() => { localStorage.setItem('live-session-auxiliary-v2', 'show') })
afterEach(() => { vi.restoreAllMocks(); vi.unstubAllGlobals(); localStorage.clear() })

describe('live timeline history paging', () => {
  it('requests only near the top and uses the raw snapshot boundary followed by the raw page cursor', async () => {
    const entries = vi.spyOn(liveSessionApi, 'entries')
      .mockResolvedValueOnce({ entries: [message(1), { type: 'message_start' }], hasMore: true, nextBefore: 1 })
      .mockResolvedValue(lastPage)
    const { el, store } = openPage()
    el.scrollTop = 80
    fireEvent.scroll(el)
    expect(entries).not.toHaveBeenCalled()
    el.scrollTop = 12
    await act(async () => { fireEvent.scroll(el) })
    expect(entries.mock.calls).toEqual([['p', 3]])
    el.scrollTop = 0
    await act(async () => { fireEvent.scroll(el) })
    expect(entries.mock.calls).toEqual([['p', 3], ['p', 1]])
    expect(store.getState().liveSessions.details.p.entries).toEqual([message(0), message(1), message(4)])
  })

  it('prepends once, preserves viewport and summaries, and stops when hasMore is false', async () => {
    let finish!: (result: typeof lastPage) => void
    const entries = vi.spyOn(liveSessionApi, 'entries').mockReturnValue(new Promise(resolve => { finish = resolve }))
    const { el, store } = openPage()
    const old = store.getState().liveSessions
    fireEvent.scroll(el)
    expect(screen.getByRole('button', { name: '加载更早…' })).toBeDisabled()
    fireEvent.scroll(el)
    expect(entries).toHaveBeenCalledTimes(1)
    await act(async () => { finish(lastPage) })
    const state = store.getState().liveSessions
    expect(state.details.p.entries).toEqual([message(0), message(4)])
    expect(state.details.p.summary).toBe(old.details.p.summary)
    expect(state.sessions).toBe(old.sessions)
    expect(state.details.p).toMatchObject({ snapshotStartIndex: 3, totalEntries: 5 })
    await act(async () => { await new Promise(resolve => requestAnimationFrame(resolve)) })
    expect(el.scrollTop).toBe(270)
    // The browser reports the restoration as a scroll. Even within 40px of
    // the bottom this must not re-arm follow for the next live entry.
    fireEvent.scroll(el)
    act(() => { store.dispatch(liveSessionEvent({ type: 'event', processInstanceId: 'p', sequence: 1, event: { type: 'agent_start' } })) })
    expect(el.scrollTop).toBe(270)
    el.scrollTop = 0
    fireEvent.scroll(el)
    expect(entries).toHaveBeenCalledTimes(1)
  })

  it('shows a retry on failure and retries the same cursor', async () => {
    const entries = vi.spyOn(liveSessionApi, 'entries').mockRejectedValueOnce(new Error('offline')).mockResolvedValue(lastPage)
    const { el } = openPage()
    fireEvent.scroll(el)
    const retry = await screen.findByRole('button', { name: /加载更早记录失败，点击重试/ })
    fireEvent.scroll(el)
    expect(entries).toHaveBeenCalledTimes(1)
    await act(async () => { fireEvent.click(retry) })
    expect(entries.mock.calls).toEqual([['p', 3], ['p', 3]])
    expect(retry).not.toBeInTheDocument()
  })

  it('does not request a full snapshot', () => {
    const entries = vi.spyOn(liveSessionApi, 'entries')
    const { el } = openPage(false)
    fireEvent.scroll(el)
    expect(entries).not.toHaveBeenCalled()
  })

  it('ignores an in-flight page after a replacement snapshot', async () => {
    let finish!: (result: typeof lastPage) => void
    vi.spyOn(liveSessionApi, 'entries').mockReturnValue(new Promise(resolve => { finish = resolve }))
    const { el, store } = openPage()
    fireEvent.scroll(el)
    act(() => { store.dispatch(liveSessionSnapshot({ ...snapshot, summary: { ...summary, revision: 2 }, entries: [message(8), message(9)] })) })
    await act(async () => { finish(lastPage) })
    expect(store.getState().liveSessions.details.p.entries).toEqual([message(8), message(9)])
  })

  it('encodes the entries URL and unwraps the server page', async () => {
    const fetchPage = vi.fn().mockResolvedValue({ ok: true, json: async () => ({ ok: true, result: lastPage }) })
    vi.stubGlobal('fetch', fetchPage)
    await expect(liveSessionApi.entries('p/q', 8, 3)).resolves.toEqual(lastPage)
    expect(fetchPage).toHaveBeenCalledWith('/api/live-sessions/p%2Fq/entries?before=8&limit=3', { credentials: 'same-origin' })
  })
})
