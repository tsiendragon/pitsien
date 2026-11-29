import { fireEvent, render, screen } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import type { LiveSessionSummary } from '@shared/live-sessions'
import { projectSubagentSessions, subagentGroups } from '../features/live-sessions/subagentSessions'
import LiveSubagentRecordPanel from '../features/live-sessions/LiveSubagentRecordPanel'
import LiveSubagentPanel from '../features/live-sessions/LiveSubagentPanel'

const child = (workId = 'work-1'): LiveSessionSummary => ({
  processInstanceId: 'proc-1', sessionId: 'pi-session', parentSessionId: 'parent', role: 'subagent',
  subagentWorkId: workId, pid: 42, cwd: '/tmp/project', canonicalCwd: '/tmp/project', mode: 'rpc',
  status: 'idle', claim: { state: 'unclaimed' }, startedAt: 0, lastActivityAt: 0, revision: 1, eventSequence: 0,
})

describe('subagent task/session projection', () => {
  it('matches a work handle through jobs and keeps completed tasks out of active work', () => {
    const items = projectSubagentSessions([child()], {
      jobs: { items: [{ kind: 'agent', workId: 'work-1', sessionId: 'controller-session', status: 'completed' }] },
      conversations: { items: [{ id: 'controller-session', label: '检查代码', status: 'idle', latestRunStatus: 'completed' }] },
    })
    expect(items).toHaveLength(1)
    expect(items[0].session?.processInstanceId).toBe('proc-1')
    expect(subagentGroups(items).active).toHaveLength(0)
    expect(subagentGroups(items).completed).toHaveLength(1)
  })

  it('does not guess completion from idle or incorrectly match missing work identifiers', () => {
    const items = projectSubagentSessions([child()], {
      jobs: { items: [{ kind: 'agent', workId: 'unrelated', sessionId: 'other', status: 'completed' }] },
      conversations: { items: [{ id: 'unknown-session', label: '待确认', status: 'idle' }] },
    })
    expect(items).toHaveLength(2)
    expect(items.every(item => item.bucket === 'unknown')).toBe(true)
  })

  it('uses explicit tool result status, including failed and cancelled, without hiding unknown records', () => {
    expect(projectSubagentSessions([child()], {}, { 'work-1': 'completed' })[0].bucket).toBe('completed')
    expect(projectSubagentSessions([child()], {}, { 'work-1': 'failed' })[0].bucket).toBe('attention')
    expect(projectSubagentSessions([child()], {}, { 'work-1': 'cancelled' })[0].bucket).toBe('stopped')
    expect(projectSubagentSessions([child()], {})[0].bucket).toBe('unknown')
  })

  it('keeps an offline result and excludes only explicitly associated workflow children', () => {
    const items = projectSubagentSessions([], { conversations: { items: [
      { id: 'done', status: 'idle', latestRunStatus: 'completed', resultPreview: '检查通过' },
      { id: 'workflow-child', workflowId: 'flow', status: 'running' },
    ] } })
    expect(items).toHaveLength(1)
    expect(items[0].record?.resultPreview).toBe('检查通过')
    expect(items[0].session).toBeUndefined()
  })

  it('uses a known workflow identity, not a generic work-id prefix, to associate child sessions', () => {
    const items = projectSubagentSessions([child('flow:stage:task'), { ...child('work-direct'), processInstanceId: 'proc-2', sessionId: 'pi-2' }], {
      workflows: { items: [{ id: 'flow', stages: [] }] },
    })
    expect(items.map(item => item.id)).toEqual(['work-direct'])
  })
})

describe('subagent grouped UI', () => {
  it('does not keep a finished subagent in 运行中 just because its launch record says queued', () => {
    // `subagent_start` leaves status=queued behind forever when the caller never asks for
    // `subagent_results`; those rows have no live process and cannot be collapsed.
    const items = projectSubagentSessions([], { conversations: { items: [
      { id: 'work-1', label: '跑完的子助手', status: 'queued' },
      { id: 'work-2', label: '还在跑的子助手', status: 'queued' },
    ] } })
    const withLive = projectSubagentSessions([{ ...child('work-2'), status: 'running' }], { conversations: { items: [
      { id: 'work-1', label: '跑完的子助手', status: 'queued' },
      { id: 'work-2', label: '还在跑的子助手', status: 'queued' },
    ] } })

    expect(items.find(item => item.id === 'work-1')?.bucket).toBe('stopped')
    expect(items.find(item => item.id === 'work-1')?.session).toBeUndefined()
    expect(withLive.find(item => item.id === 'work-2')?.bucket).toBe('active')
    // An explicit active run is proof of work even before this browser has its session.
    const retrying = projectSubagentSessions([], { conversations: { items: [{ id: 'work-3', label: '重试中', status: 'queued', activeRunId: 'run-3' }] } })
    expect(retrying[0].bucket).toBe('active')
  })

  it('explains missing models and confirmed process exits while preserving the original error', () => {
    const error = 'Pi RPC process exited (code=1 signal=null); stderr: Error: Model "azure-gateway/gpt-5.6-luna" not found.'
    const { rerender } = render(<LiveSubagentRecordPanel record={{ error }} onClose={() => {}} />)
    expect(screen.getByText(/子助手进程已退出/)).toBeInTheDocument()
    expect(screen.getByRole('alert')).toHaveTextContent('所选模型不可用')
    expect(screen.getByText(error)).toBeInTheDocument()
    expect(screen.getByText('子助手在模型启动阶段退出，本次没有生成结果。')).toBeInTheDocument()
    rerender(<LiveSubagentRecordPanel record={{ error, activeRunId: 'retry' }} onClose={() => {}} />)
    expect(screen.queryByText(/子助手进程已退出/)).toBeNull()
    rerender(<LiveSubagentRecordPanel record={{ error: '网络断开' }} onClose={() => {}} />)
    expect(screen.getByText(/不代表执行进程已退出/)).toBeInTheDocument()
    expect(screen.queryByText(/所选模型不可用/)).toBeNull()
  })

  it('retains detail text when disconnected and disables a dead live route', () => {
    render(<LiveSubagentPanel summary={child()} disconnected detail={{ summary: child(), entries: [
      { type: 'message', message: { role: 'assistant', content: [{ type: 'text', text: '结果仍可阅读' }] } },
    ] }} onClose={() => {}} />)
    expect(screen.getByText('结果仍可阅读')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: '完整页' })).toBeDisabled()
    expect(screen.getByText('当前无连接')).toBeInTheDocument()
  })

  it('shows saved result previews and marks partial results honestly', () => {
    render(<LiveSubagentRecordPanel record={{ label: '检查', model: 'model-a', resultPreview: '快照结果', resultTruncated: true }} onClose={() => {}} />)
    expect(screen.getByText('快照结果')).toBeInTheDocument()
    expect(screen.getByText('这里只展示结果摘要，完整结果未删除。')).toBeInTheDocument()
  })
})
