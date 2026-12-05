import { describe, it, expect, vi } from 'vitest'
import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import MobileTabBar, { splitMobileNav, type MobileNavItem } from '../components/MobileTabBar'

const ITEMS: MobileNavItem[] = [
  { path: '/chat', id: 'chat', label: 'Chat', group: 'Main', icon: <path d="M1 1" /> },
  { path: '/live-sessions', id: 'live-sessions', label: 'Live Pi', group: 'Main', icon: <circle cx="12" cy="12" r="10" /> },
  { path: '/live-sessions/gallery', id: 'live-gallery', label: '会话总览', group: 'Main', icon: <rect x="3" y="4" width="7" height="7" /> },
  { path: '/tasks', id: 'tasks', label: 'Tasks', group: 'Main', icon: <path d="M9 6h11" /> },
  { path: '/supervisor', id: 'supervisor', label: '工作监督台', group: 'Main', icon: <circle cx="12" cy="12" r="9" /> },
  { path: '/memory', id: 'memory', label: 'Memory', group: 'Tools', icon: <path d="M12 3v9l6 3" /> },
  { path: '/logs', id: 'logs', label: 'Logs', group: 'Tools', icon: <path d="M14 2H6" /> },
  { path: '/settings', id: 'settings', label: 'Settings', group: 'Tools', icon: <circle cx="12" cy="12" r="3" /> },
]

describe('splitMobileNav', () => {
  it('keeps core destinations in the bar and moves everything else to overflow', () => {
    const { primary, overflow } = splitMobileNav(ITEMS)
    expect(primary.map(i => i.id)).toEqual(['chat', 'live-sessions', 'tasks', 'settings'])
    expect(overflow.map(i => i.id)).toEqual(['live-gallery', 'supervisor', 'memory', 'logs'])
  })

  it('drops core ids that are absent (e.g. tasks disabled) without inventing entries', () => {
    const { primary, overflow } = splitMobileNav(ITEMS.filter(i => i.id !== 'tasks'))
    expect(primary.map(i => i.id)).toEqual(['chat', 'live-sessions', 'settings'])
    expect(overflow.some(i => i.id === 'tasks')).toBe(false)
    expect(overflow).toHaveLength(4)
  })

  it('loses nothing: primary + overflow covers every input item', () => {
    const { primary, overflow } = splitMobileNav(ITEMS)
    expect(new Set([...primary, ...overflow].map(i => i.id))).toEqual(new Set(ITEMS.map(i => i.id)))
    expect(primary.length + overflow.length).toBe(ITEMS.length)
  })
})

function setup(route = '/chat') {
  const onNavigate = vi.fn()
  render(
    <MobileTabBar
      items={ITEMS}
      isActive={path => path === route}
      onNavigate={onNavigate}
    />,
  )
  const bar = screen.getByRole('navigation', { name: '移动端导航' })
  return { bar, onNavigate }
}

describe('MobileTabBar', () => {
  it('shows only the core tabs plus 更多 in the bar', () => {
    const { bar } = setup()
    for (const label of ['Chat', 'Live Pi', 'Tasks', 'Settings', '更多']) {
      expect(within(bar).getByText(label)).toBeInTheDocument()
    }
    for (const label of ['Memory', 'Logs', '会话总览', '工作监督台']) {
      expect(within(bar).queryByText(label)).not.toBeInTheDocument()
    }
    expect(within(bar).getAllByRole('button')).toHaveLength(5)
  })

  it('navigates from a bar tab and marks it as current', async () => {
    const user = userEvent.setup()
    const { bar, onNavigate } = setup('/tasks')
    const tasksTab = within(bar).getByText('Tasks').closest('button')!
    expect(tasksTab).toHaveAttribute('aria-current', 'page')
    expect(within(bar).getByText('Chat').closest('button')).not.toHaveAttribute('aria-current')

    await user.click(tasksTab)
    expect(onNavigate).toHaveBeenCalledWith('/tasks')
  })

  it('opens the 更多 sheet with every overflow route and navigates from it', async () => {
    const user = userEvent.setup()
    const { bar, onNavigate } = setup()
    expect(screen.queryByRole('dialog', { name: '更多导航' })).not.toBeInTheDocument()

    const moreButton = within(bar).getByText('更多').closest('button')!
    await user.click(moreButton)
    expect(moreButton).toHaveAttribute('aria-expanded', 'true')

    const sheet = screen.getByRole('dialog', { name: '更多导航' })
    expect(within(sheet).getByText('Memory')).toBeInTheDocument()
    expect(within(sheet).getByText('Logs')).toBeInTheDocument()
    expect(within(sheet).getByText('会话总览')).toBeInTheDocument()
    expect(within(sheet).getByText('工作监督台')).toBeInTheDocument()
    // Groups from the nav registry are preserved inside the sheet.
    expect(within(sheet).getByText('Tools')).toBeInTheDocument()

    await user.click(within(sheet).getByText('Logs'))
    expect(onNavigate).toHaveBeenCalledWith('/logs')
    expect(screen.queryByRole('dialog', { name: '更多导航' })).not.toBeInTheDocument()
  })

  it('marks 更多 as current when the active route lives in the sheet', async () => {
    const user = userEvent.setup()
    const { bar } = setup('/logs')
    const moreButton = within(bar).getByText('更多').closest('button')!
    expect(moreButton).toHaveAttribute('aria-current', 'page')

    await user.click(moreButton)
    const sheet = screen.getByRole('dialog', { name: '更多导航' })
    expect(within(sheet).getByText('Logs').closest('button')).toHaveAttribute('aria-current', 'page')
    expect(within(sheet).getByText('Memory').closest('button')).not.toHaveAttribute('aria-current')
  })

  it('closes the sheet on Escape and returns focus to the 更多 button', async () => {
    const user = userEvent.setup()
    const { bar } = setup()
    const moreButton = within(bar).getByText('更多').closest('button')!
    await user.click(moreButton)
    expect(screen.getByRole('dialog', { name: '更多导航' })).toBeInTheDocument()

    await user.keyboard('{Escape}')
    expect(screen.queryByRole('dialog', { name: '更多导航' })).not.toBeInTheDocument()
    expect(moreButton).toHaveFocus()
  })

  it('closes the sheet when the backdrop is clicked but not when the panel is', async () => {
    const user = userEvent.setup()
    const { bar } = setup()
    await user.click(within(bar).getByText('更多').closest('button')!)

    const sheet = screen.getByRole('dialog', { name: '更多导航' })
    await user.click(within(sheet).getByText('Tools'))
    expect(screen.getByRole('dialog', { name: '更多导航' })).toBeInTheDocument()

    await user.click(sheet)
    expect(screen.queryByRole('dialog', { name: '更多导航' })).not.toBeInTheDocument()
  })

  it('closes the sheet from its close button and leaves focus off the trigger when navigating', async () => {
    const user = userEvent.setup()
    const { bar, onNavigate } = setup()
    const moreButton = within(bar).getByText('更多').closest('button')!

    await user.click(moreButton)
    await user.click(screen.getByRole('button', { name: '关闭更多导航' }))
    expect(screen.queryByRole('dialog', { name: '更多导航' })).not.toBeInTheDocument()
    expect(moreButton).toHaveFocus()

    await user.click(moreButton)
    await user.click(within(screen.getByRole('dialog', { name: '更多导航' })).getByText('Memory'))
    expect(onNavigate).toHaveBeenCalledWith('/memory')
    expect(moreButton).not.toHaveFocus()
  })

  it('moves focus into the sheet when it opens', async () => {
    const user = userEvent.setup()
    const { bar } = setup()
    await user.click(within(bar).getByText('更多').closest('button')!)
    const sheet = screen.getByRole('dialog', { name: '更多导航' })
    expect(sheet.contains(document.activeElement)).toBe(true)
  })
})