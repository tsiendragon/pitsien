import { Provider } from 'react-redux'
import { MemoryRouter, Route, Routes, useLocation, useNavigate } from 'react-router-dom'
import { act, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { LiveSessionSummary } from '@shared/live-sessions'
import LiveSessionPage from '../features/live-sessions/LiveSessionPage'
import { createTestStore } from './helpers'
import { liveSessionSnapshot, setLiveWebSocketConnected } from '../store/liveSessionsSlice'

vi.mock('../features/live-sessions/LiveSessionsRuntime', () => ({
  useLiveSessionsRefresh: () => ({ refresh: vi.fn().mockResolvedValue(undefined) }),
}))

vi.mock('../features/live-sessions/LiveSessionComposer', () => ({
  default: () => <footer data-testid="live-composer">会话输入区</footer>,
}))

vi.mock('../features/live-sessions/LiveSessionFeatures', () => ({
  default: () => <aside data-testid="live-features" />,
}))

vi.mock('../features/live-sessions/LiveSessionsList', () => ({
  default: () => <nav aria-label="会话列表" />,
}))

vi.mock('../features/live-sessions/LiveApprovalQueue', () => ({
  default: () => null,
}))

let failRendering = false
vi.mock('../features/live-sessions/ActivityTimeline', () => ({
  default: function ActivityTimelineStub({ activities }: { activities: Array<{ request?: { text: string }; replies: Array<{ text: string }> }> }) {
    if (failRendering) throw new Error('测试：活动渲染失败')
    return <div>{activities.map(activity => <article key={activity.request?.text}>{activity.request?.text}{activity.replies.map(reply => reply.text)}</article>)}</div>
  },
}))

const summary: LiveSessionSummary = {
  processInstanceId: 'process-1',
  sessionId: 'session-1',
  role: 'main',
  pid: 42,
  cwd: '/repo',
  canonicalCwd: '/repo',
  mode: 'rpc',
  status: 'idle',
  claim: { state: 'unclaimed' },
  startedAt: 1_700_000_000_000,
  lastActivityAt: 1_700_000_000_000,
  revision: 1,
  eventSequence: 1,
}

function createPageStore(withDetail = true) {
  const store = createTestStore({
    liveSessions: {
      auth: 'authenticated',
      browserClientId: 'browser-1',
      sessions: { [summary.processInstanceId]: summary },
      details: {},
      ownedLeases: {},
      activeId: summary.processInstanceId,
      wsConnected: false,
      pendingUi: {},
      notifications: {},
    },
  })
  if (withDetail) {
    store.dispatch(liveSessionSnapshot({
      summary,
      entries: [{ type: 'message', id: 'entry-1', message: { role: 'user', content: '离线仍可读的消息' } }],
    }))
    store.dispatch(setLiveWebSocketConnected(false))
  }
  return store
}

function renderPage(store: ReturnType<typeof createPageStore>) {
  let navigateTo: ((path: string) => void) | undefined
  function NavigationProbe() {
    const location = useLocation()
    const navigate = useNavigate()
    navigateTo = navigate
    return <output data-testid="location">{location.pathname}</output>
  }
  const view = render(
    <Provider store={store}>
      <MemoryRouter initialEntries={['/live-sessions/process-1']}>
        <NavigationProbe />
        <Routes>
          <Route path="/live-sessions/:processInstanceId" element={<LiveSessionPage />} />
          <Route path="/live-sessions" element={<div>会话列表页</div>} />
        </Routes>
      </MemoryRouter>
    </Provider>,
  )
  return { ...view, navigateTo: (path: string) => act(() => navigateTo?.(path)) }
}


beforeEach(() => {
  localStorage.setItem('live-session-auxiliary-v2', 'hide')
  failRendering = false
  Object.defineProperty(window, 'matchMedia', {
    configurable: true,
    value: vi.fn().mockReturnValue({ matches: false, addEventListener: vi.fn(), removeEventListener: vi.fn() }),
  })
})

afterEach(() => {
  localStorage.clear()
  vi.restoreAllMocks()
})

describe('LiveSessionPage recovery', () => {
  it('keeps a real detail readable after the WebSocket disconnects', () => {
    const store = createPageStore()
    renderPage(store)

    expect(screen.getByText('离线仍可读的消息')).toBeInTheDocument()
    expect(screen.getByText('◐ 正在重连')).toBeInTheDocument()
    expect(screen.getByTestId('live-composer')).toBeInTheDocument()
    expect(screen.queryByText('正在加载会话…')).not.toBeInTheDocument()

    act(() => { store.dispatch(setLiveWebSocketConnected(true)) })
    expect(screen.getByText('离线仍可读的消息')).toBeInTheDocument()
    act(() => { store.dispatch(setLiveWebSocketConnected(false)) })
    expect(screen.getByText('离线仍可读的消息')).toBeInTheDocument()
    expect(screen.getByTestId('live-composer')).toBeInTheDocument()
  })

  it('renders a restored detail even before its list summary arrives', () => {
    const store = createPageStore(false)
    store.dispatch(liveSessionSnapshot({ summary, entries: [] }))
    // Model a cache restore directly: the detail is authoritative; no summary is synthesized.
    const state = store.getState().liveSessions
    const restoredStore = createTestStore({ liveSessions: { ...state, sessions: {}, wsConnected: false } })
    renderPage(restoredStore)

    expect(screen.getByTestId('live-composer')).toBeInTheDocument()
    expect(screen.getByText('Pi 42')).toBeInTheDocument()
    expect(screen.queryByText('正在加载会话…')).not.toBeInTheDocument()
  })

  it('shows the first-load state only when no detail is available', () => {
    renderPage(createPageStore(false))

    expect(screen.getByText('正在加载会话…')).toBeInTheDocument()
    expect(screen.queryByText('离线仍可读的消息')).not.toBeInTheDocument()
    expect(screen.getByText('◐ 正在重连')).toBeInTheDocument()
  })

  it('shows a Chinese recovery UI, logs the component stack, and retries', () => {
    failRendering = true
    const error = vi.spyOn(console, 'error').mockImplementation(() => {})
    renderPage(createPageStore())

    expect(screen.getByRole('alert')).toHaveTextContent('会话内容渲染失败')
    expect(screen.getByLabelText('错误摘要')).toHaveTextContent('测试：活动渲染失败')
    expect(screen.getByRole('button', { name: '重试当前会话' })).toBeInTheDocument()
    expect(error.mock.calls.some(call => call[0] === '[LiveSessionErrorBoundary] 会话渲染失败'
      && typeof call[2] === 'string' && call[2].includes('ActivityTimelineStub'))).toBe(true)

    failRendering = false
    fireEvent.click(screen.getByRole('button', { name: '重试当前会话' }))
    expect(screen.getByText('离线仍可读的消息')).toBeInTheDocument()
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
  })

  it('resets a broken transcript when the session changes', () => {
    failRendering = true
    vi.spyOn(console, 'error').mockImplementation(() => {})
    const store = createPageStore()
    const otherSummary = { ...summary, processInstanceId: 'process-2', sessionId: 'session-2', pid: 43 }
    store.dispatch(liveSessionSnapshot({ summary: otherSummary, entries: [] }))
    const page = renderPage(store)

    failRendering = false
    page.navigateTo('/live-sessions/process-2')
    expect(screen.getByTestId('live-composer')).toBeInTheDocument()
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
  })

  it('can leave a broken transcript for the session list', () => {
    failRendering = true
    vi.spyOn(console, 'error').mockImplementation(() => {})
    renderPage(createPageStore())

    fireEvent.click(screen.getByRole('button', { name: '返回会话列表' }))
    expect(screen.getByTestId('location')).toHaveTextContent('/live-sessions')
    expect(screen.getByText('会话列表页')).toBeInTheDocument()
  })
})
