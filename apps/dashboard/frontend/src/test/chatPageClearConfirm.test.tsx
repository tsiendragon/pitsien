/**
 * ChatPage 的 Clear 在「回合运行中」是两步确认（页内 arm，非 window.confirm）：
 * 运行中放弃当前回合是破坏性操作，一次误点不能把回合扔掉；第二次点击才执行。
 * 非运行状态保持原样：一次点击就清空。Clear 的最终行为不变（`/clear` → 新的空
 * session，旧对话保留在文件里），所以这里断言的是「发了几次请求 / 是否切走」。
 */
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { render, screen, waitFor, cleanup } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { Provider } from 'react-redux'
import { MemoryRouter } from 'react-router-dom'
import { configureStore } from '@reduxjs/toolkit'
import ChatPage from '../pages/ChatPage'
import chatReducer, { setSlotRunning } from '../store/chatSlice'
import dashboardReducer from '../store/dashboardSlice'
import liveSessionsReducer from '../store/liveSessionsSlice'
import notificationsReducer from '../store/notificationsSlice'
import integrationsReducer from '../store/integrationsSlice'

// The page fires model/workspace/history/integration requests on mount; none of
// them matter here. Every api method resolves to an empty list, which the page
// and the thunks it dispatches tolerate (`d.models || []`, `for (… of list)`).
// The page re-syncs `slotRunning` from the slot detail it loads on mount, so the
// api mock has to report the same running state as the fixture.
const slotState = vi.hoisted(() => ({ running: false }))

vi.mock('../api/client', () => {
  // `api.integrations()` is unwrapped to a bare array by the real client, so the
  // mock has to return an array there too (integrationsSlice iterates the payload).
  const LIST_METHODS = new Set(['integrations'])
  const api = new Proxy({}, {
    get: (_target, prop) => vi.fn(async () => (LIST_METHODS.has(String(prop)) ? [] : {
      models: [], workspaces: [], sessions: [], integrations: [], messages: [],
      hasMore: false, has_more: false, offset: 0, ok: true,
      running: slotState.running, stopping: false,
    })),
  })
  return { api, j: async (r: Response) => r.json(), authHeader: () => ({}), afetch: async () => new Response('{}') }
})

// jsdom has no matchMedia; useTheme() calls it on render.
Object.defineProperty(window, 'matchMedia', {
  writable: true,
  value: vi.fn().mockReturnValue({
    matches: false,
    media: '',
    addEventListener: vi.fn(),
    removeEventListener: vi.fn(),
    addListener: vi.fn(),
    removeListener: vi.fn(),
  }),
})

function renderChat(slotRunning: boolean) {
  // Start from the slices' real initial state so no field is left undefined
  // (the page reads maps like extensionStatuses / integrations.bySlot while rendering).
  slotState.running = slotRunning
  const chat = chatReducer(undefined, { type: '@@init' })
  const store = configureStore({
    reducer: {
      dashboard: dashboardReducer,
      chat: chatReducer,
      liveSessions: liveSessionsReducer,
      notifications: notificationsReducer,
      integrations: integrationsReducer,
    },
    // A transcript (one finished turn) puts the page in its normal chat layout,
    // which is where the composer's Clear button lives.
    preloadedState: {
      chat: {
        ...chat,
        activeSlot: 'slot-1',
        slotRunning,
        messages: [{ role: 'assistant', content: 'done', cls: '', ts: '2024-01-01T00:00:00.000Z' }],
      },
    } as any,
  })
  const utils = render(
    <Provider store={store}>
      <MemoryRouter initialEntries={['/chat']}>
        <ChatPage />
      </MemoryRouter>
    </Provider>,
  )
  return { store, ...utils }
}

/** Count send requests (`POST /api/chat?ws=1`) — the only way /clear can escape
 *  the page. `/api/chat/slots…` (history) must not be counted. */
function chatPosts(spy: ReturnType<typeof vi.spyOn>) {
  return spy.mock.calls.filter(([url]) => /^\/api\/chat(\?|$)/.test(String(url)))
}

describe('ChatPage Clear — running turn needs two presses', () => {
  let fetchSpy: ReturnType<typeof vi.spyOn>
  let confirmSpy: ReturnType<typeof vi.spyOn>

  beforeEach(() => {
    fetchSpy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(
      new Response(JSON.stringify({ ok: true }), { status: 200, headers: { 'Content-Type': 'application/json' } }),
    )
    confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(true)
  })

  afterEach(() => {
    cleanup()
    fetchSpy.mockRestore()
    confirmSpy.mockRestore()
  })

  it('arms on the first press and clears on the second', async () => {
    const user = userEvent.setup()
    const { store } = renderChat(true)

    const clear = await screen.findByRole('button', { name: 'Clear' }, { timeout: 5000 })
    await user.click(clear)

    // First press: confirming label, nothing cleared, no request sent.
    expect(screen.getByRole('button', { name: '确认 Clear' })).toBeInTheDocument()
    expect(store.getState().chat.activeSlot).toBe('slot-1')
    expect(chatPosts(fetchSpy)).toHaveLength(0)

    await user.click(screen.getByRole('button', { name: '确认 Clear' }))

    // Second press: the final behaviour is unchanged — switch to a fresh session.
    await waitFor(() => expect(store.getState().chat.activeSlot).toBeNull(), { timeout: 5000 })
    // `/clear` drops the slot, so the page falls back to the empty new-session
    // view: no Clear button and no leftover confirming label.
    await waitFor(() => expect(screen.queryByRole('button', { name: '确认 Clear' })).not.toBeInTheDocument(), { timeout: 5000 })
    expect(screen.queryByRole('button', { name: 'Clear' })).not.toBeInTheDocument()
    expect(confirmSpy).not.toHaveBeenCalled()
  })

  it('clears with a single press while idle', async () => {
    const user = userEvent.setup()
    const { store } = renderChat(false)

    const clear = await screen.findByRole('button', { name: 'Clear' }, { timeout: 5000 })
    await user.click(clear)

    await waitFor(() => expect(store.getState().chat.activeSlot).toBeNull(), { timeout: 5000 })
    expect(screen.queryByRole('button', { name: '确认 Clear' })).not.toBeInTheDocument()
    expect(chatPosts(fetchSpy)).toHaveLength(0)
    expect(confirmSpy).not.toHaveBeenCalled()
  })

  it('drops a pending arming when the turn ends', async () => {
    const user = userEvent.setup()
    const { store } = renderChat(true)

    await user.click(await screen.findByRole('button', { name: 'Clear' }, { timeout: 5000 }))
    expect(screen.getByRole('button', { name: '确认 Clear' })).toBeInTheDocument()

    store.dispatch(setSlotRunning(false))

    await waitFor(() => expect(screen.getByRole('button', { name: 'Clear' })).toBeInTheDocument(), { timeout: 5000 })
    expect(store.getState().chat.activeSlot).toBe('slot-1')
  })
})