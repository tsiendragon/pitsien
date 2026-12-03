import { describe, expect, it } from 'vitest'
import { compactBrowserMessage, compactDetail, compactEvent } from '../live-sessions/compact.js'

function messageEntry() {
  return {
    type: 'message', id: 'm1',
    message: {
      role: 'assistant',
      content: [
        { type: 'thinking', thinking: 'first secret' },
        { type: 'text', text: 'answer' },
        { type: 'thinking', thinking: '' },
        { type: 'thinking', thinking: 'third secret' },
        { type: 'toolCall', id: 'call-1', name: 'bash', arguments: { command: 'private command' } },
      ],
    },
  }
}

function expectThinkingRemoved(entry) {
  expect(entry.message.content).toEqual([
    { type: 'text', text: 'answer' },
    { type: 'toolCall', id: 'call-1', name: 'bash', piArgsOmitted: true },
  ])
  expect(entry.message.piThinkingCount).toBe(3)
  expect(entry.message.piOmitted).toEqual({ args: true })
  expect(entry.piOmitted).toEqual({ args: true })
  expect(JSON.stringify(entry)).not.toContain('thinking')
  expect(JSON.stringify(entry)).not.toContain('secret')
}

describe('thinking block compaction', () => {
  it('removes thinking parts and counts every original block in compactDetail', () => {
    const input = { entries: [messageEntry()] }
    const before = structuredClone(input)
    const output = compactDetail(input)
    expectThinkingRemoved(output.entries[0])
    expect(input).toEqual(before)
  })

  it('behaves identically for compactEvent', () => {
    const input = messageEntry()
    const event = { type: 'message_end', data: { message: input.message } }
    const output = compactEvent(event)
    expect(output.piOmitted).toEqual({ args: true })
    expect(output.data.message.content).toEqual([
      { type: 'text', text: 'answer' },
      { type: 'toolCall', id: 'call-1', name: 'bash', piArgsOmitted: true },
    ])
    expect(output.data.message.piThinkingCount).toBe(3)
    expect(output.data.message.piOmitted).toEqual({ args: true })
    expect(JSON.stringify(output)).not.toContain('thinking')
    expect(JSON.stringify(output)).not.toContain('secret')
  })

  it('behaves identically for compactBrowserMessage', () => {
    const input = messageEntry()
    const output = compactBrowserMessage({
      type: 'live_session_event',
      data: { processInstanceId: 'p', event: { type: 'message_end', data: { message: input.message } } },
    })
    expect(output.data.event.data.message.content).toEqual([
      { type: 'text', text: 'answer' },
      { type: 'toolCall', id: 'call-1', name: 'bash', piArgsOmitted: true },
    ])
    expect(output.data.event.data.message.piThinkingCount).toBe(3)
    expect(output.data.event.data.message.piOmitted).toEqual({ args: true })
    expect(output.data.event.piOmitted).toEqual({ args: true })
    expect(JSON.stringify(output)).not.toContain('thinking')
    expect(JSON.stringify(output)).not.toContain('secret')
  })

  it('does not add a count or thinking omission marker when no thinking exists', () => {
    const output = compactDetail({ entries: [{ type: 'message', message: {
      role: 'assistant', content: [{ type: 'text', text: 'plain' }],
    } }] })
    expect(output.entries[0].message.piThinkingCount).toBeUndefined()
    expect(output.entries[0].message.piOmitted).toBeUndefined()
    expect(output.entries[0].piOmitted).toBeUndefined()
  })
})

describe('existing argument and output compaction', () => {
  it('retains tool arguments and output omission markers', () => {
    const output = compactDetail({ entries: [
      messageEntry(),
      { type: 'message', message: {
        role: 'toolResult', toolCallId: 'call-1', toolName: 'bash',
        content: [{ type: 'text', text: 'private output' }],
      } },
      { type: 'tool_execution_end', data: {
        toolCallId: 'call-1', toolName: 'bash', args: { command: 'private command' },
        result: { content: [{ type: 'text', text: 'private output' }] },
      } },
    ] })
    expect(output.entries[0].piOmitted).toEqual({ args: true })
    expect(output.entries[1].message.piOmitted).toEqual({ output: true })
    expect(output.entries[1].piOmitted).toEqual({ output: true })
    expect(output.entries[2].piOmitted).toEqual({ args: true, output: true })
    expect(JSON.stringify(output)).not.toContain('private command')
    expect(JSON.stringify(output)).not.toContain('private output')
  })
})
