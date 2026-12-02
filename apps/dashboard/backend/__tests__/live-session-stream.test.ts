import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { LiveSessionRegistry, DEFAULT_SNAPSHOT_TAIL_ENTRIES } from '../live-sessions/registry.js'
import type { LiveSessionEventMessage, LiveSessionSummary } from '../../shared/src/live-sessions.js'
import reducer, { liveSessionEvent, liveSessionSnapshot } from '../../frontend/src/store/liveSessionsSlice'
import { startStream, streamMessageOf } from '../../frontend/src/features/live-sessions/streamMessage'

// The backend test config does not install the Web app's @shared Vite alias.
vi.mock('@shared/live-sessions', async () => vi.importActual('../../shared/src/live-sessions.js'))

const id = 'stream-test'
const summary: LiveSessionSummary = {
  processInstanceId: id, sessionId: 'session', pid: 42, cwd: '/tmp', canonicalCwd: '/tmp', mode: 'tui',
  status: 'running', claim: { state: 'unclaimed' }, startedAt: 1, lastActivityAt: 1, revision: 1, eventSequence: 0,
}
const transport = { send() {} }
let registry: LiveSessionRegistry
let sequence: number

beforeEach(() => {
  registry = new LiveSessionRegistry({ goalFileSyncIntervalMs: 0, resyncRetryIntervalMs: 0 })
  registry.connect({ ...summary, type: 'hello', protocolVersion: 2, brokerToken: '' }, '/tmp', transport)
  seed([])
})
afterEach(() => registry.stop())

function seed(entries: unknown[]) {
  sequence = 0
  registry.applySnapshot({ type: 'snapshot', processInstanceId: id, summary, revision: registry.get(id) ? 2 : 1, sequence, entries }, transport, '/tmp')
}

function send(type: string, data: unknown) {
  const frame: LiveSessionEventMessage = { type: 'event', processInstanceId: id, sequence: ++sequence, event: { type, data } }
  expect(registry.applyEvent(frame, transport)).toBe(true)
  return frame
}

function delta(text: string, extra = {}) {
  return send('message_update', { messageId: 'm', blockIndex: 0, blockType: 'text', delta: text, ...extra })
}

function refresh() {
  const snapshot = JSON.parse(JSON.stringify(registry.get(id, DEFAULT_SNAPSHOT_TAIL_ENTRIES)))
  return reducer(undefined, liveSessionSnapshot(snapshot))
}

describe('in-flight registry timeline', () => {
  it('retains one row for five deltas; a fresh Web store sees the entire body before message_end', () => {
    const emitted: LiveSessionEventMessage[] = []
    registry.on('event', frame => emitted.push(frame))
    const parts = ['one', ' two', ' three', ' four', ' five']
    parts.forEach(part => delta(part))
    expect(emitted.map(frame => frame.event.data)).toEqual(parts.map(delta => ({ messageId: 'm', blockIndex: 0, blockType: 'text', delta })))
    expect(registry.get(id)?.totalEntries).toBe(1)
    const state = refresh()
    expect(state.details[id].entries).toMatchObject([{ data: { message: { role: 'assistant', content: [{ type: 'text', text: parts.join('') }] } } }])
    const resumed = reducer(state, liveSessionEvent(delta(' six')))
    expect(streamMessageOf(resumed.details[id].entries[0])?.content).toEqual([{ type: 'text', text: 'one two three four five six' }])
  })

  it('preserves block indices, partial tool arguments, metadata and usage across refresh', () => {
    delta('hel', { usage: { input: 1 } })
    delta('lo')
    delta('{', { blockIndex: 2, blockType: 'toolcall', blockInfo: { id: 't', name: 'read' } })
    delta('"x":', { blockIndex: 2, blockType: 'toolcall', usage: { input: 2 } })
    const state = refresh()
    const [row] = state.details[id].entries as LiveSessionEventMessage['event'][]
    expect(startStream(row.data)).toEqual({ messageId: 'm', blocks: [
      { type: 'text', text: 'hello' }, null, { type: 'toolcall', text: '{"x":', toolId: 't', toolName: 'read' },
    ], usage: { input: 2 } })
    const resumed = reducer(state, liveSessionEvent(delta('1}', { blockIndex: 2, blockType: 'toolcall' })))
    expect(streamMessageOf(resumed.details[id].entries[0])?.content[1]).toEqual({ type: 'toolCall', id: 't', name: 'read', arguments: { x: 1 } })
  })

  it('continues a seeded blocks row and does not let a malformed index erase it', () => {
    seed([{ type: 'message_update', data: { messageId: 'm', blocks: [{ type: 'thinking', text: 'why' }] } }])
    delta('ignored', { blockIndex: 2 ** 31 })
    delta('?', { blockType: 'thinking' })
    const page = registry.getEntries(id, undefined, 1)
    expect(page.entries).toEqual(registry.get(id)?.entries)
    expect(page.entries).toMatchObject([{ data: { message: { content: [{ type: 'thinking', thinking: 'why?' }] } } }])
  })

  it('preserves legacy full-message rows, replacing them rather than treating them as deltas', () => {
    const old = { type: 'message_update', data: { messageId: 'm', message: { role: 'assistant', content: 'old' } } }
    seed([old])
    delta('other', { messageId: 'other' })
    expect(registry.get(id)?.entries[0]).toEqual(old)
    const next = send('message_update', { ...old.data, message: { ...old.data.message, content: 'new' } })
    expect(registry.get(id)?.entries[0]).toEqual(next.event)
    delta('fresh')
    expect(registry.get(id)?.entries[0]).toMatchObject({ data: { message: { content: [{ text: 'fresh' }] } } })
  })

  it('still replaces tool_execution_update and only clears the finished message on message_end', () => {
    delta('A')
    delta('B', { messageId: 'b' })
    send('tool_execution_update', { toolCallId: 'tool', partialResult: 'first' })
    const tool = send('tool_execution_update', { toolCallId: 'tool', partialResult: 'second' })
    const end = send('message_end', { messageId: 'm', message: { role: 'assistant', content: 'A' } })
    expect(registry.get(id)?.entries).toEqual([expect.objectContaining({ data: expect.objectContaining({ messageId: 'b' }) }), tool.event, end.event])
  })
})
