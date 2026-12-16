import { fireEvent, render, screen } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import LiveSessionFeatures from '../features/live-sessions/LiveSessionFeatures'
import type { SubagentSessionItem } from '../features/live-sessions/subagentSessions'

const session = (id: string) => ({ processInstanceId: id } as unknown as SubagentSessionItem['session'])

const baseProps = {
  features: { 'subagent-workflow': { conversations: { items: [] }, workflows: { items: [] } } },
  status: 'running' as const,
  onFileOpen: vi.fn(),
  onOpenBtw: vi.fn(),
  onCloseBtw: vi.fn(),
  onBtwSubmit: vi.fn(),
  onBtwAbort: vi.fn(),
  onBtwRefreshParent: vi.fn(),
  onOpenWorkflow: vi.fn(),
  onCompact: vi.fn(),
  onClear: vi.fn(),
  onReload: vi.fn(),
  onAbort: vi.fn(),
  onSendPrompt: vi.fn(),
}

const item = (overrides: Partial<SubagentSessionItem> & { id: string }): SubagentSessionItem => ({
  label: overrides.id,
  status: 'running',
  bucket: 'active',
  ...overrides,
})

describe('LiveSessionFeatures subagent rail', () => {
  it('lists live child tasks and exposes stop, since the transcript no longer shows them', () => {
    const onOpenSubagent = vi.fn()
    const onStopSubagent = vi.fn()
    render(
      <LiveSessionFeatures
        {...baseProps}
        subagentItems={[item({ id: 'a', label: '正在跑的子任务', session: session('p1') })]}
        onOpenSubagent={onOpenSubagent}
        onStopSubagent={onStopSubagent}
      />,
    )
    expect(screen.getByText('正在跑的子任务')).toBeInTheDocument()
    expect(screen.getByText('运行中')).toBeInTheDocument()

    fireEvent.click(screen.getByText('正在跑的子任务'))
    expect(onOpenSubagent).toHaveBeenCalledWith(expect.objectContaining({ id: 'a' }))

    fireEvent.click(screen.getByText('停止'))
    expect(onStopSubagent).toHaveBeenCalledWith(expect.objectContaining({ id: 'a' }))
  })

  it('asks for a second click before stopping and shows progress', () => {
    const onStopSubagent = vi.fn()
    const { rerender } = render(
      <LiveSessionFeatures
        {...baseProps}
        subagentItems={[item({ id: 'a', label: '要停的任务', session: session('p9') })]}
        onStopSubagent={onStopSubagent}
        confirmStopSubagentId="p9"
      />,
    )
    expect(screen.getByText('确认停止（再点一次）')).toBeInTheDocument()

    rerender(
      <LiveSessionFeatures
        {...baseProps}
        subagentItems={[item({ id: 'a', label: '要停的任务', session: session('p9') })]}
        onStopSubagent={onStopSubagent}
        stoppingSubagentIds={['p9']}
      />,
    )
    expect(screen.getByText('正在停止')).toBeInTheDocument()
    expect(screen.getByText('正在停止').closest('button')).toBeDisabled()
  })

  it('does not offer stop for a finished child', () => {
    render(
      <LiveSessionFeatures
        {...baseProps}
        subagentItems={[
          item({ id: 'done', label: '已完成的子任务', bucket: 'completed', status: 'completed' }),
        ]}
        onOpenSubagent={vi.fn()}
        onStopSubagent={vi.fn()}
      />,
    )
    expect(screen.getByText('已完成')).toBeInTheDocument()
    expect(screen.queryByText('停止')).toBeNull()
  })

  it('shows how long a running child has been going', () => {
    const startedAt = Date.now() - 125_000
    render(
      <LiveSessionFeatures
        {...baseProps}
        subagentItems={[item({ id: 'a', label: '长跑任务', session: session('p3'), startedAt })]}
        onOpenSubagent={vi.fn()}
        onStopSubagent={vi.fn()}
      />,
    )
    expect(screen.getByText(/已运行 2m/)).toBeInTheDocument()
  })

  it('separates what needs handling from what is just finished, and filters', () => {
    const items = [
      item({ id: 'bad', label: '失败任务', bucket: 'attention', status: 'failed' }),
      item({ id: 'warn', label: '待确认任务', bucket: 'unknown', status: 'unknown', record: { stalled: true } }),
      item({ id: 'gone', label: '会话不可用任务', bucket: 'unknown', status: 'unknown', record: { availability: 'unavailable' } }),
      item({ id: 'run', label: '运行中任务', session: session('p4'), startedAt: Date.now() - 5_000 }),
      item({ id: 'done', label: '完成任务', bucket: 'completed', status: 'completed' }),
    ]
    render(
      <LiveSessionFeatures
        {...baseProps}
        subagentItems={items}
        onOpenSubagent={vi.fn()}
        onStopSubagent={vi.fn()}
      />,
    )
    expect(screen.getByRole('button', { name: '需要处理 2' })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: '运行中 1' })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: '失败 1' })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: '已完成 1' })).toBeInTheDocument()

    // A failure is history, not a todo: only a stalled task or an unreachable session needs a human.
    fireEvent.click(screen.getByRole('button', { name: '需要处理 2' }))
    expect(screen.getByText('待确认任务')).toBeInTheDocument()
    expect(screen.getByText('会话不可用任务')).toBeInTheDocument()
    expect(screen.queryByText('失败任务')).toBeNull()
    expect(screen.queryByText('完成任务')).toBeNull()
    expect(screen.queryByText('运行中任务')).toBeNull()

    fireEvent.click(screen.getByRole('button', { name: '失败 1' }))
    expect(screen.getByText('失败任务')).toBeInTheDocument()
    expect(screen.queryByText('待确认任务')).toBeNull()
    expect(screen.queryByText('会话不可用任务')).toBeNull()
    expect(screen.queryByText('完成任务')).toBeNull()

    fireEvent.click(screen.getByRole('button', { name: '已完成 1' }))
    expect(screen.getByText('完成任务')).toBeInTheDocument()
    expect(screen.queryByText('失败任务')).toBeNull()
    expect(screen.queryByText('待确认任务')).toBeNull()
  })

  it('puts failures and pending items above finished ones', () => {
    render(
      <LiveSessionFeatures
        {...baseProps}
        subagentItems={[
          item({ id: 'done', label: '已完成的任务', bucket: 'completed', status: 'completed' }),
          item({ id: 'bad', label: '失败的任务', bucket: 'attention', status: 'failed' }),
        ]}
        onOpenSubagent={vi.fn()}
        onStopSubagent={vi.fn()}
      />,
    )
    const labels = screen.getAllByText(/的任务$/).map(node => node.textContent)
    expect(labels[0]).toBe('失败的任务')
  })
})
