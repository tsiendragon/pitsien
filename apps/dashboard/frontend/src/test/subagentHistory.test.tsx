import { act, fireEvent, render, screen, within } from '@testing-library/react'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import LiveSessionFeatures from '../features/live-sessions/LiveSessionFeatures'
import { loadSubagentHistoryWindow, saveSubagentHistoryWindow } from '../features/live-sessions/subagentHistoryWindow'
import { filterSubagentHistory, needsSubagentHandling, type SubagentSessionItem } from '../features/live-sessions/subagentSessions'
import { subagentFailureSummary } from '../features/live-sessions/subagentFailure'

const item = (overrides: Partial<SubagentSessionItem> & { id: string }): SubagentSessionItem => ({
  label: overrides.id,
  status: 'completed',
  bucket: 'completed',
  ...overrides,
})

beforeEach(() => localStorage.clear())

describe('subagent history filtering', () => {
  it('hides only old finished records and never hides active work', () => {
    const now = Date.now()
    const recent = item({ id: 'recent', updatedAt: now - 30 * 60_000 })
    const old = item({ id: 'old', updatedAt: now - 2 * 60 * 60_000 })
    const active = item({ id: 'active', bucket: 'active', status: 'running', updatedAt: now - 2 * 60 * 60_000 })
    const result = filterSubagentHistory([recent, old, active], '1h', now)
    expect(result.visible.map(entry => entry.id)).toEqual(['recent', 'active'])
    expect(result.hidden.map(entry => entry.id)).toEqual(['old'])
    expect(filterSubagentHistory([recent, old, active], 'all', now).visible.map(entry => entry.id)).toEqual(['recent', 'old', 'active'])
  })

  it('keeps true blockers and records without a timestamp', () => {
    const now = Date.now()
    const stalled = item({ id: 'stalled', status: 'failed', bucket: 'attention', updatedAt: now - 2 * 60 * 60_000, record: { stalled: true } })
    const noTimestamp = item({ id: 'unknown-age' })
    expect(filterSubagentHistory([stalled, noTimestamp], '1h', now).visible.map(entry => entry.id)).toEqual(['stalled', 'unknown-age'])
    expect(needsSubagentHandling(stalled)).toBe(true)
    expect(needsSubagentHandling(item({ id: 'failure', status: 'failed', bucket: 'attention', record: { availability: 'ready' } }))).toBe(false)
  })
})

describe('subagent history panel', () => {
  const props = {
    features: {},
    status: 'idle' as const,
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

  it('uses filtered counts and expands older history without changing the setting', () => {
    const now = Date.now()
    render(<LiveSessionFeatures {...props} subagentItems={[
      item({ id: 'recent', label: '最近完成', updatedAt: now - 30 * 60_000 }),
      item({ id: 'old', label: '较早完成', updatedAt: now - 2 * 60 * 60_000 }),
      item({ id: 'active', label: '仍在运行', bucket: 'active', status: 'running', updatedAt: now - 2 * 60 * 60_000 }),
    ]} />)
    const rail = within(screen.getByLabelText('Subagent / Workflow').closest('details') as HTMLElement)
    expect(rail.getByRole('button', { name: '全部 2' })).toBeInTheDocument()
    expect(rail.queryByText('较早完成')).toBeNull()
    expect(rail.getByText('仍在运行')).toBeInTheDocument()
    fireEvent.click(rail.getByRole('button', { name: '更早的 1 项已隐藏' }))
    expect(rail.getByText('较早完成')).toBeInTheDocument()
    expect(rail.getByRole('button', { name: '全部 3' })).toBeInTheDocument()
    expect(loadSubagentHistoryWindow()).toBe('1h')
  })

  it('reacts to a saved window event and labels a failure with its reason', () => {
    const now = Date.now()
    render(<LiveSessionFeatures {...props} subagentItems={[
      item({ id: 'old', label: '格式失败', bucket: 'attention', status: 'failed', updatedAt: now - 2 * 60 * 60_000, record: { error: 'outputSchema mismatch' } }),
    ]} />)
    const rail = within(screen.getByLabelText('Subagent / Workflow').closest('details') as HTMLElement)
    expect(rail.queryByText('格式失败')).toBeNull()
    act(() => saveSubagentHistoryWindow('all'))
    expect(rail.getByText('格式失败')).toBeInTheDocument()
    expect(rail.getByText('失败 · 输出格式不符：任务需写明 JSON 形状')).toBeInTheDocument()
    expect(rail.getByRole('button', { name: '需要处理' })).toBeInTheDocument()
    expect(rail.getByRole('button', { name: '失败 1' })).toBeInTheDocument()
  })
})

describe('subagent failure summaries', () => {
  it('maps model call budget to the turn limit', () => {
    expect(subagentFailureSummary({ error: 'Agent stopped: model call budget (30 calls) exhausted' })).toContain('回合上限')
  })

  it('maps outputSchema to a format mismatch', () => {
    expect(subagentFailureSummary({ error: 'Result does not match outputSchema' })).toContain('输出格式不符')
  })

  it('uses a supplied C1 code before keyword fallback', () => {
    expect(subagentFailureSummary({ failureCode: 'timeout', error: 'outputSchema mismatch' })).toContain('运行超时')
    expect(subagentFailureSummary({ failure: { code: 'turn_budget' } })).toContain('回合上限')
  })
})
