import { describe, it, expect, vi } from 'vitest'
import { screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { renderWithProviders } from './helpers'
import App from '../App'

/**
 * Mobile navigation wiring: the bottom bar keeps a few core destinations and folds the rest into
 * the 更多 sheet. These tests assert the sheet still reaches every route the sidebar offers.
 * Pages are stubbed so the test is about navigation, not page content.
 */

vi.mock('../pages/ChatPage', () => ({ default: () => <div data-testid="page-chat" /> }))
vi.mock('../pages/SupervisorPage', () => ({ default: () => <div data-testid="page-supervisor" /> }))
vi.mock('../pages/InsightsPage', () => ({ default: () => <div data-testid="page-insights" /> }))
vi.mock('../pages/SystemPage', () => ({ default: () => <div data-testid="page-system" /> }))
vi.mock('../pages/MemoryPage', () => ({ default: () => <div data-testid="page-memory" /> }))
vi.mock('../pages/LogsPage', () => ({ default: () => <div data-testid="page-logs" /> }))
vi.mock('../pages/ServicesPage', () => ({ default: () => <div data-testid="page-services" /> }))
vi.mock('../pages/JobsPage', () => ({ default: () => <div data-testid="page-jobs" /> }))
vi.mock('../pages/MemeStudioPage', () => ({ default: () => <div data-testid="page-memes" /> }))
vi.mock('../pages/SettingsPage', () => ({ default: () => <div data-testid="page-settings" /> }))
vi.mock('../pages/TasksPage', () => ({ default: () => <div data-testid="page-tasks" /> }))
vi.mock('../pages/EventLedgerPage', () => ({ default: () => <div data-testid="page-events" /> }))
vi.mock('../pages/ExtensionsPage', () => ({ default: () => <div data-testid="page-extensions" /> }))
vi.mock('../features/repos/ReposPage', () => ({ default: () => <div data-testid="page-repos" /> }))
vi.mock('../features/repos/RepoGraphPage', () => ({ default: () => <div data-testid="page-repo-graph" /> }))
vi.mock('../features/live-sessions/LiveSessionPage', () => ({ default: () => <div data-testid="page-live" /> }))
vi.mock('../features/live-sessions/SessionOverviewPage', () => ({ default: () => <div data-testid="page-gallery" /> }))
vi.mock('../features/live-sessions/graph/SessionGraphPage', () => ({ default: () => <div data-testid="page-live-graph" /> }))
vi.mock('../hooks/useWebSocket', () => ({ useWebSocket: () => ({ subscribeLogs: () => {}, subscribeFileChange: () => {}, wsRef: { current: null } }) }))
vi.mock('../components/MarkdownRenderer', () => ({ default: ({ content }: { content: string }) => <span>{content}</span> }))
vi.mock('../api/client', () => ({
  api: {
    chatSlots: vi.fn().mockResolvedValue([]),
    notifications: vi.fn().mockResolvedValue({ notifications: [] }),
    status: vi.fn().mockResolvedValue({ uptime: '1h', sessions: 0, messages: 0, cron_jobs: 0, subagents: 0, lessons: 0 }),
    changelog: vi.fn().mockResolvedValue({ content: '' }),
  },
}))

// jsdom has no matchMedia; useTheme() calls it on render (same stub as App.test.tsx).
Object.defineProperty(window, 'matchMedia', {
  writable: true,
  value: vi.fn().mockReturnValue({
    matches: false,
    addEventListener: vi.fn(),
    removeEventListener: vi.fn(),
  }),
})

function mobileBar() {
  return screen.getByRole('navigation', { name: '移动端导航' })
}

async function openMore() {
  const user = userEvent.setup()
  const button = within(mobileBar()).getByText('更多').closest('button')!
  await user.click(button)
  return { user, button, sheet: screen.getByRole('dialog', { name: '更多导航' }) }
}

/** Every sidebar destination that is not one of the four core bar tabs. */
const OVERFLOW = [
  { label: '会话总览', testId: 'page-gallery' },
  { label: '工作监督台', testId: 'page-supervisor' },
  { label: 'Cost · Time', testId: 'page-insights' },
  { label: 'System', testId: 'page-system' },
  { label: 'Memory', testId: 'page-memory' },
  { label: 'Repos', testId: 'page-repos' },
  { label: 'Extensions', testId: 'page-extensions' },
  { label: 'Logs', testId: 'page-logs' },
  { label: '服务', testId: 'page-services' },
  { label: 'Jobs', testId: 'page-jobs' },
  { label: '表情包', testId: 'page-memes' },
]

describe('App mobile navigation', () => {
  it('keeps four core tabs plus 更多 in the mobile bar', () => {
    renderWithProviders(<App />, { route: '/chat' })
    const bar = mobileBar()
    // The bar also hosts the confirmation badge and supervisor entry (no text), so match by label.
    expect(within(bar).getAllByRole('button').map(b => b.textContent).filter(Boolean)).toEqual(['Chat', 'Live Pi', 'Tasks', 'Settings', '更多'])
  })

  it('reaches every core tab from the bar', async () => {
    renderWithProviders(<App />, { route: '/chat' })
    const user = userEvent.setup()
    const cases = [
      { label: 'Tasks', testId: 'page-tasks' },
      { label: 'Settings', testId: 'page-settings' },
      { label: 'Live Pi', testId: 'page-live' },
      { label: 'Chat', testId: 'page-chat' },
    ]
    for (const c of cases) {
      await user.click(within(mobileBar()).getByText(c.label).closest('button')!)
      expect(screen.getByTestId(c.testId)).toBeInTheDocument()
    }
  })

  it('reaches every remaining route from the 更多 sheet', async () => {
    renderWithProviders(<App />, { route: '/chat' })
    for (const item of OVERFLOW) {
      const { user, sheet } = await openMore()
      await user.click(within(sheet).getByText(item.label).closest('button')!)
      expect(screen.queryByRole('dialog', { name: '更多导航' })).not.toBeInTheDocument()
      expect(screen.getByTestId(item.testId)).toBeInTheDocument()
    }
  })

  it('marks 更多 as current on a route that lives inside the sheet', async () => {
    renderWithProviders(<App />, { route: '/memory' })
    const moreButton = within(mobileBar()).getByText('更多').closest('button')!
    expect(moreButton).toHaveAttribute('aria-current', 'page')
    expect(within(mobileBar()).getByText('Chat').closest('button')).not.toHaveAttribute('aria-current')

    const { sheet } = await openMore()
    expect(within(sheet).getByText('Memory').closest('button')).toHaveAttribute('aria-current', 'page')
  })

  it('closes the sheet on Escape without leaving the page', async () => {
    renderWithProviders(<App />, { route: '/logs' })
    const { user, button } = await openMore()
    await user.keyboard('{Escape}')
    expect(screen.queryByRole('dialog', { name: '更多导航' })).not.toBeInTheDocument()
    expect(screen.getByTestId('page-logs')).toBeInTheDocument()
    expect(button).toHaveFocus()
  })

  it('still reaches the event ledger and session sub-routes', async () => {
    renderWithProviders(<App />, { route: '/tasks/events' })
    expect(screen.getByTestId('page-events')).toBeInTheDocument()

    // /live-sessions/* keeps Live Pi selected, including its graph sub-route.
    const { unmount } = renderWithProviders(<App />, { route: '/live-sessions/graph' })
    expect(screen.getByTestId('page-live-graph')).toBeInTheDocument()
    unmount()
  })
})