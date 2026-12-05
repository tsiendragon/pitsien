import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { act, render, waitFor } from '@testing-library/react'
import { Provider } from 'react-redux'
import { MemoryRouter, useNavigate } from 'react-router-dom'
import { useEffect } from 'react'
import type { LiveSessionDetail } from '@shared/live-sessions'
import { IDBFactory as FakeIndexedDBFactory } from 'fake-indexeddb'
import { createLiveSessionOfflineCache } from '../features/live-sessions/liveSessionOfflineCache'
import { useLiveSessionsRuntime } from '../features/live-sessions/useLiveSessions'
import { authenticated, liveSessionSnapshot } from '../store/liveSessionsSlice'
import { createTestStore } from './helpers'

class MockWebSocket {
  static instances: MockWebSocket[] = []
  static readonly OPEN = 1
  readonly url: string
  readonly sent: string[] = []
  readyState = MockWebSocket.OPEN
  onopen: (() => void) | null = null
  onmessage: ((event: MessageEvent) => void) | null = null
  onerror: (() => void) | null = null
  onclose: ((event: CloseEvent) => void) | null = null

  constructor(url: string) {
    this.url = url
    MockWebSocket.instances.push(this)
  }

  send(message: string) {
    this.sent.push(message)
  }

  close() {
    this.readyState = 3
  }

  open() {
    this.onopen?.()
  }

  disconnect() {
    this.readyState = 3
    this.onclose?.({ code: 1006 } as CloseEvent)
  }
}

function Runtime() {
  useLiveSessionsRuntime()
  return null
}

function NavigateOnMount({ to }: { to: string }) {
  const navigate = useNavigate()
  useEffect(() => { navigate(to) }, [navigate, to])
  return null
}

function detail(processInstanceId: string): LiveSessionDetail {
  return {
    summary: {
      processInstanceId,
      sessionId: `session-${processInstanceId}`,
      pid: 123,
      cwd: '/tmp/project',
      canonicalCwd: '/tmp/project',
      mode: 'tui',
      capabilities: [],
      status: 'idle',
      claim: { state: 'unclaimed' },
      startedAt: 1,
      lastActivityAt: 1,
      revision: 1,
      eventSequence: 0,
    },
    entries: [],
  }
}

async function renderRuntime(route: string) {
  const store = createTestStore()
  store.dispatch(authenticated())
  store.dispatch(liveSessionSnapshot(detail('session-a')))
  const view = render(
    <Provider store={store}>
      <MemoryRouter initialEntries={[route]}>
        <Runtime />
      </MemoryRouter>
    </Provider>,
  )
  await waitFor(() => expect(MockWebSocket.instances).toHaveLength(1))
  act(() => { MockWebSocket.instances[0].open() })
  return { store, view }
}

describe('live session WebSocket subscription', () => {
  beforeEach(() => {
    MockWebSocket.instances = []
    vi.stubGlobal('WebSocket', MockWebSocket)
    vi.stubGlobal('fetch', vi.fn(async (url: string) => ({
      ok: true,
      status: 200,
      json: async () => url === '/api/live-sessions/ws-ticket'
        ? { ok: true, result: { ticket: 'ticket', expiresAt: Date.now() + 1000 } }
        : { sessions: [] },
    })))
  })

  afterEach(() => {
    vi.useRealTimers()
    vi.unstubAllGlobals()
  })

  it('restores the route snapshot before connecting and resumes its cursor', async () => {
    const factory = new FakeIndexedDBFactory()
    vi.stubGlobal('indexedDB', factory)
    const cached = detail('session-a')
    cached.replayEpoch = 'cached-epoch'
    cached.summary.eventSequence = 17
    cached.entries = [{ type: 'message', id: 'cached-message', message: { role: 'assistant', content: 'readable offline' } }]
    await createLiveSessionOfflineCache(factory).save(cached)

    const store = createTestStore()
    store.dispatch(authenticated())
    const view = render(
      <Provider store={store}>
        <MemoryRouter initialEntries={['/live-sessions/session-a']}>
          <Runtime />
        </MemoryRouter>
      </Provider>,
    )
    await waitFor(() => expect(MockWebSocket.instances).toHaveLength(1))
    expect(store.getState().liveSessions.details['session-a'].entries).toEqual(cached.entries)
    const socket = MockWebSocket.instances[0]
    const query = new URL(socket.url).searchParams
    expect([query.get('since'), query.get('epoch')]).toEqual(['17', 'cached-epoch'])

    act(() => {
      socket.onmessage?.(new MessageEvent('message', { data: JSON.stringify({
        type: 'live_session_event',
        data: { type: 'event', processInstanceId: 'session-a', sequence: 18, event: { type: 'agent_start' } },
      }) }))
    })
    expect(store.getState().liveSessions.details['session-a'].summary.eventSequence).toBe(18)
    expect(store.getState().liveSessions.details['session-a'].entries).toMatchObject([
      { id: 'cached-message' }, { type: 'agent_start', sequence: 18 },
    ])
    view.unmount()
  })

  it('persists details through the runtime subscription and restores them after remount', async () => {
    vi.stubGlobal('indexedDB', new FakeIndexedDBFactory())
    const first = await renderRuntime('/live-sessions/session-a')
    const live = detail('session-a')
    live.summary.eventSequence = 23
    live.replayEpoch = 'persisted-epoch'
    live.entries = [{ type: 'message', id: 'persisted-message', message: { role: 'assistant', content: 'real snapshot' } }]
    act(() => { first.store.dispatch(liveSessionSnapshot(live)) })
    await act(async () => { await new Promise(resolve => setTimeout(resolve, 350)) })
    first.view.unmount()

    const store = createTestStore()
    store.dispatch(authenticated())
    const view = render(
      <Provider store={store}>
        <MemoryRouter initialEntries={['/live-sessions/session-a']}>
          <Runtime />
        </MemoryRouter>
      </Provider>,
    )
    await waitFor(() => expect(MockWebSocket.instances).toHaveLength(2))
    expect(store.getState().liveSessions.details['session-a'].entries).toEqual(live.entries)
    const query = new URL(MockWebSocket.instances[1].url).searchParams
    expect([query.get('since'), query.get('epoch')]).toEqual(['23', 'persisted-epoch'])
    view.unmount()
  })

  it('keeps network retries working when cache access is unavailable', async () => {
    vi.stubGlobal('indexedDB', { open: () => { throw new Error('denied') } })
    const { store, view } = await renderRuntime('/live-sessions/session-a')
    expect(store.getState().liveSessions.details['session-a']).toBeDefined()
    expect(MockWebSocket.instances).toHaveLength(1)
    view.unmount()
  })

  it('includes the current session in the connection URL', async () => {
    const { view } = await renderRuntime('/live-sessions/session%2Fa')
    const socket = MockWebSocket.instances[0]
    expect(new URL(socket.url).searchParams.get('session')).toBe('session/a')
    expect(socket.sent).toEqual([])
    view.unmount()
  })

  it('omits the session parameter when no session is selected', async () => {
    const { view } = await renderRuntime('/live-sessions')
    const socket = MockWebSocket.instances[0]
    expect(new URL(socket.url).searchParams.has('session')).toBe(false)
    expect(new URL(socket.url).searchParams.get('list')).toBe('1')
    expect(socket.sent).toEqual([])
    view.unmount()
  })

  it('subscribes on navigation without replacing the socket or clearing details', async () => {
    const { store, view } = await renderRuntime('/live-sessions/session-a')
    const socket = MockWebSocket.instances[0]
    socket.sent.length = 0
    expect(store.getState().liveSessions.details['session-a']).toBeDefined()

    view.rerender(
      <Provider store={store}>
        <MemoryRouter initialEntries={['/live-sessions/session-a']}>
          <Runtime />
          <NavigateOnMount to="/live-sessions/session-b" />
        </MemoryRouter>
      </Provider>,
    )

    await waitFor(() => expect(socket.sent).toContain(JSON.stringify({ type: 'subscribe_session', processInstanceId: 'session-b' })))
    expect(MockWebSocket.instances).toHaveLength(1)
    expect(store.getState().liveSessions.details['session-a']).toBeDefined()
    view.unmount()
  })

  it('updates a background row without replacing cached details or removing other rows', async () => {
    const { store, view } = await renderRuntime('/live-sessions/session-a')
    const background = detail('session-b')
    act(() => {
      store.dispatch(liveSessionSnapshot({ ...background, entries: [{ type: 'turn_start' }] }))
      store.dispatch(liveSessionSnapshot({ ...detail('session-a'), summary: { ...detail('session-a').summary, revision: 2 } }))
    })
    const before = store.getState().liveSessions
    expect(before.sessions['session-b'].status).toBe('idle')
    act(() => {
      MockWebSocket.instances[0].onmessage?.(new MessageEvent('message', { data: JSON.stringify({
        type: 'live_session_summary_changed', data: { ...background.summary, status: 'running', eventSequence: 1 },
      }) }))
    })
    const after = store.getState().liveSessions
    expect(after.sessions['session-b'].status).toBe('running')
    expect(after.sessions['session-a']).toBe(before.sessions['session-a'])
    expect(after.details).toBe(before.details)
    view.unmount()
  })

  it('resumes the applied sequence, then replaces even a newer cursor on fallback', async () => {
    const id = 'session-a'
    const { store, view } = await renderRuntime('/live-sessions/session-a')
    vi.useFakeTimers()
    let socket = MockWebSocket.instances[0]
    const receive = (type: string, data: unknown) => act(() => socket.onmessage?.(new MessageEvent('message', { data: JSON.stringify({ type, data }) })))
    const reconnect = async () => {
      act(() => socket.disconnect())
      await act(async () => { await vi.advanceTimersByTimeAsync(500) })
      socket = MockWebSocket.instances.at(-1)!
      act(() => socket.open())
      expect(socket.sent).toEqual([])
      return new URL(socket.url).searchParams
    }
    const fragment = (sequence: number, delta: string) => receive('live_session_event', {
      type: 'event', processInstanceId: id, sequence,
      event: { type: 'message_update', data: { messageId: 'm', blockType: 'text', blockIndex: 0, delta } },
    })
    receive('live_session_snapshot', { ...detail(id), replayEpoch: 'initial' })
    fragment(1, 'A')
    expect((await reconnect()).get('since')).toBe('1')
    fragment(2, 'B')
    fragment(3, 'C')
    expect(store.getState().liveSessions.details[id].entries).toMatchObject([{ data: { blocks: [{ text: 'ABC' }] } }])
    receive('live_session_snapshot', { ...detail(id), replayEpoch: 'replacement' })
    expect(store.getState().liveSessions.details[id].entries).toEqual([])
    const query = await reconnect()
    expect([query.get('since'), query.get('epoch')]).toEqual(['0', 'replacement'])
    view.unmount()
  })

  it('uses the session current at reconnect time', async () => {
    const { store, view } = await renderRuntime('/live-sessions/session-a')
    vi.useFakeTimers()
    const first = MockWebSocket.instances[0]
    first.sent.length = 0

    view.rerender(
      <Provider store={store}>
        <MemoryRouter initialEntries={['/live-sessions/session-a']}>
          <Runtime />
          <NavigateOnMount to="/live-sessions/session-b" />
        </MemoryRouter>
      </Provider>,
    )
    await act(async () => {})
    expect(first.sent).toContain(JSON.stringify({ type: 'subscribe_session', processInstanceId: 'session-b' }))

    act(() => { first.disconnect() })
    await act(async () => { await vi.advanceTimersByTimeAsync(500) })

    expect(MockWebSocket.instances).toHaveLength(2)
    expect(new URL(MockWebSocket.instances[1].url).searchParams.get('session')).toBe('session-b')
    act(() => { MockWebSocket.instances[1].open() })
    expect(MockWebSocket.instances[1].sent).toEqual([])
    view.unmount()
  })
})
