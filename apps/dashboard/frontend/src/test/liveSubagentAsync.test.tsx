import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import type { LiveSessionDetail } from '@shared/live-sessions'
import { buildSubagentStatuses } from '../features/live-sessions/sessionTitle'
import { projectSubagentSessions } from '../features/live-sessions/subagentSessions'
import { collectLiveFeatures, collectToolStates, TimelineEntry } from '../features/live-sessions/LiveSessionPage'

const workId = 'work_live_async'
const startCall = { type: 'message_end', data: { message: {
  role: 'assistant',
  content: [{ type: 'toolCall', id: 'call-start', name: 'subagent_start', arguments: { task: '独立检查' } }],
} } }
const startResult = { type: 'message_end', data: { message: {
  role: 'toolResult', toolCallId: 'call-start', toolName: 'subagent_start',
  content: [{ type: 'text', text: 'Subagent accepted in background (work_live_async).' }],
  details: { status: 'queued', background: true, workId },
} } }
const completedResult = { type: 'message_end', data: { message: {
  role: 'toolResult', toolCallId: 'call-results', toolName: 'subagent_results',
  content: [{ type: 'text', text: `${workId} · agent · completed · 独立检查` }],
  details: { status: 'completed', completed: [{ workId, status: 'completed' }], pending: [] },
} } }

function detail(entries: unknown[]): LiveSessionDetail {
  return { summary: {} as LiveSessionDetail['summary'], entries }
}

describe('Live asynchronous subagent state', () => {
  it('reads message_end launch/result receipts and moves from queued to completed', () => {
    const queued = buildSubagentStatuses({ parent: detail([startCall, startResult]) })
    expect(queued[workId]).toBe('queued')
    const queuedItems = projectSubagentSessions([], collectLiveFeatures([startCall, startResult])['subagent-workflow'], queued)
    expect(queuedItems).toHaveLength(1)
    expect(queuedItems[0]).toMatchObject({ id: workId, status: 'queued', bucket: 'active' })

    const entries = [startCall, startResult, completedResult]
    const completed = buildSubagentStatuses({ parent: detail(entries) })
    expect(completed[workId]).toBe('completed')
    const items = projectSubagentSessions([], collectLiveFeatures(entries)['subagent-workflow'], completed)
    expect(items).toHaveLength(1)
    expect(items[0]).toMatchObject({ id: workId, status: 'completed', bucket: 'completed' })
  })

  it('uses a completed Workbench conversation even without a child process or jobs', () => {
    const items = projectSubagentSessions([], {
      conversations: { items: [{ id: workId, label: '独立检查', status: 'queued', latestRunStatus: 'completed' }] },
    }, { [workId]: 'queued' })
    expect(items).toHaveLength(1)
    expect(items[0]).toMatchObject({ status: 'completed', bucket: 'completed', session: undefined })
  })

  it('accepts the persisted Workbench completion notification', () => {
    const entries = [startCall, startResult, {
      type: 'custom_message', customType: 'subagent-workbench-completion',
      details: { workId, status: 'completed' },
    }]
    const statuses = buildSubagentStatuses({ parent: detail(entries) })
    expect(statuses[workId]).toBe('completed')
    expect(collectToolStates(entries, statuses).get('call-start')?.subagentTaskStatus).toBe('completed')
  })

  it('reads streamed message_start/message_update calls and raw message results', () => {
    const streamedCall = { type: 'message_start', data: { message: {
      role: 'assistant', responseId: 'message-1',
      content: [{ type: 'toolCall', id: 'call-stream', name: 'subagent_start', arguments: { task: '流式检查' } }],
    } } }
    const result = { type: 'message', message: {
      role: 'toolResult', toolCallId: 'call-stream',
      content: 'accepted', details: { workId, status: 'completed' },
    } }
    expect(buildSubagentStatuses({ parent: detail([streamedCall, result]) })[workId]).toBe('completed')
    expect(collectToolStates([streamedCall, result]).get('call-stream')).toMatchObject({
      called: true, toolName: 'subagent_start', result: { details: { workId } },
    })
  })

  it('shows the accepted receipt without a running spinner, then updates to completed', () => {
    const { container, rerender } = render(<TimelineEntry
      entry={startCall} onFileOpen={() => {}} toolStates={collectToolStates([startCall, startResult], { [workId]: 'queued' })}
    />)
    expect(screen.getByRole('status')).toHaveTextContent('已受理 / 排队中')
    expect(container.querySelector('[data-pidash-tool-status="ok"]')).not.toBeNull()
    expect(container.querySelector('[aria-label="运行中"]')).toBeNull()

    rerender(<TimelineEntry
      entry={startCall} onFileOpen={() => {}} toolStates={collectToolStates([startCall, startResult], { [workId]: 'completed' })}
    />)
    expect(screen.getByRole('status')).toHaveTextContent('子任务已完成')
  })

  it('does not interpret another async tool workId as a subagent task', () => {
    const call = { type: 'message_start', data: { message: {
      role: 'assistant', content: [{ type: 'toolCall', id: 'other-call', name: 'background_start', arguments: {} }],
    } } }
    const result = { type: 'message_end', data: { message: {
      role: 'toolResult', toolCallId: 'other-call', content: 'accepted',
      details: { workId, status: 'completed' },
    } } }
    expect(buildSubagentStatuses({ parent: detail([call, result]) })).toEqual({})
    expect(collectToolStates([call, result]).get('other-call')?.subagentTaskStatus).toBeUndefined()
    expect(collectLiveFeatures([call, result])['subagent-workflow']).toBeUndefined()
  })
})
