/** Bounded transcript scanning and merged subagent activity tests. */
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import fs, * as fsModule from 'fs'
import { appendFileSync, mkdirSync, mkdtempSync, rmSync, statSync, writeFileSync } from 'fs'
import { tmpdir } from 'os'
import { join } from 'path'
import {
  collectLiveSessionActivity,
  readLatestSessionActivity,
  readLatestSessionActivityCached,
} from '../live-sessions/activity.js'

const transcriptReads = vi.hoisted(() => [] as { position: number | null; length: number }[])
vi.mock('fs', async importOriginal => {
  const actual = await importOriginal<typeof fsModule>()
  const readSync = (fd: number, buffer: Buffer, offset: number, length: number, position: number | null) => {
    transcriptReads.push({ position, length })
    return actual.readSync(fd, buffer, offset, length, position as never)
  }
  return { ...actual, readSync, default: { ...actual, readSync } }
})

let dir: string
let ledgerDir: string
let sequence = 0

beforeAll(() => {
  dir = mkdtempSync(join(tmpdir(), 'live-session-activity-'))
  ledgerDir = join(dir, 'agent')
  mkdirSync(ledgerDir)
})
afterAll(() => { rmSync(dir, { recursive: true, force: true }) })
afterEach(() => { vi.restoreAllMocks() })

function writeRows(name: string, rows: unknown[]): string {
  sequence += 1
  const file = join(dir, `${name}-${sequence}.jsonl`)
  writeFileSync(file, rows.map(row => typeof row === 'string' ? row : JSON.stringify(row)).join('\n') + (rows.length ? '\n' : ''))
  return file
}

function writeLedger(rows: unknown[]): void {
  writeFileSync(
    join(ledgerDir, 'subagent-jobs.jsonl'),
    rows.map(row => typeof row === 'string' ? row : JSON.stringify(row)).join('\n') + (rows.length ? '\n' : ''),
  )
}

function toolCall(at: number, command = 'python3 verify.py', name = 'bash') {
  return {
    type: 'message',
    timestamp: new Date(at).toISOString(),
    message: {
      role: 'assistant',
      timestamp: at,
      content: [{ type: 'toolCall', id: 'call-1', name, arguments: { command } }],
    },
  }
}

function assistant(at: number, text: string) {
  return {
    type: 'message',
    timestamp: new Date(at).toISOString(),
    message: { role: 'assistant', timestamp: at, content: [{ type: 'text', text }] },
  }
}

function toolResult(at: number) {
  return {
    type: 'message',
    timestamp: new Date(at).toISOString(),
    message: { role: 'toolResult', timestamp: at, toolName: 'read', content: [{ type: 'text', text: 'done' }] },
  }
}

describe('live session activity', () => {
  it('reports a normal tool activity with a short single-line label', () => {
    const file = writeRows('tool', [toolCall(1000, 'python3\nverify.py')])
    expect(readLatestSessionActivity(file)).toEqual({
      at: 1000,
      kind: 'tool',
      label: 'bash · python3 verify.py',
      waitingOn: 0,
      busy: false,
    })
  })

  it('reports assistant text and background tools, and skips damaged rows', () => {
    const messageFile = writeRows('message', [assistant(2000, '第一行\n第二行'), '{broken'])
    expect(readLatestSessionActivity(messageFile)).toMatchObject({ kind: 'message', label: '第一行 第二行', at: 2000 })
    const backgroundFile = writeRows('background', [toolCall(3000, 'bash-635a', 'background_command_start')])
    expect(readLatestSessionActivity(backgroundFile)).toMatchObject({ kind: 'background', label: 'background_command_start · bash-635a' })
    expect(readLatestSessionActivity(writeRows('damaged', ['{broken', 'not json']))).toBeUndefined()
  })

  it('uses a newer busy subagent heartbeat and counts every open workId once', () => {
    const now = Date.now()
    const file = writeRows('subagent', [assistant(now - 9000, '等待结果')])
    writeLedger([
      { workId: 'work-a', sessionId: 'session-a', status: 'queued' },
      { workId: 'work-b', sessionId: 'session-a', status: 'running' },
      { workId: 'work-c', sessionId: 'session-a', status: 'paused' },
      { workId: 'work-c', sessionId: 'session-a', status: 'completed' },
      { workId: 'work-other', sessionId: 'session-b', status: 'running' },
      '{bad ledger row',
      { event: 'heartbeat', workId: 'work-a', at: now - 5000, busy: true, runningTools: 1, pendingModelRequests: 0 },
      { event: 'heartbeat', workId: 'work-b', at: now - 4000, busy: true, runningTools: 0, pendingModelRequests: 1 },
      { event: 'heartbeat', workId: 'work-other', at: now - 3000, busy: true },
    ])
    expect(collectLiveSessionActivity([{ sessionId: 'session-a', sessionFile: file }], { ledgerDir })).toEqual({
      'session-a': { at: now - 4000, kind: 'subagent', label: '子代理运行中 ×2', waitingOn: 2, busy: true },
    })
  })

  it('uses an honest idle subagent record when a newer heartbeat is not busy', () => {
    const now = Date.now()
    const file = writeRows('idle-heartbeat', [toolCall(now - 5000, 'python3 verify.py')])
    writeLedger([
      { workId: 'work-idle', sessionId: 'session-idle', status: 'running' },
      { event: 'heartbeat', workId: 'work-idle', at: now - 1000, busy: false },
    ])
    expect(collectLiveSessionActivity([{ sessionId: 'session-idle', sessionFile: file }], { ledgerDir })['session-idle']).toEqual({
      at: now - 1000, kind: 'subagent', label: '子代理已空闲', waitingOn: 1, busy: false,
    })
  })

  it('keeps transcript activity when a heartbeat is older, but still reports waitingOn', () => {
    const now = Date.now()
    const file = writeRows('waiting', [toolResult(now - 5000)])
    writeLedger([
      { workId: 'work-old', sessionId: 'session-old', status: 'running' },
      { event: 'heartbeat', workId: 'work-old', at: now - 8000, busy: true },
    ])
    expect(collectLiveSessionActivity([{ sessionId: 'session-old', sessionFile: file }], { ledgerDir })['session-old']).toEqual({
      at: now - 5000, kind: 'tool', label: 'read', waitingOn: 1, busy: false,
    })
  })

  it('silently skips missing transcripts and a missing or damaged ledger', () => {
    expect(readLatestSessionActivity(join(dir, 'missing.jsonl'))).toBeUndefined()
    expect(collectLiveSessionActivity([
      { sessionId: 'missing', sessionFile: join(dir, 'missing.jsonl') },
      { sessionId: 'no-file' },
    ], { ledgerDir: join(dir, 'no-agent') })).toEqual({})
    expect(() => collectLiveSessionActivity([], { ledgerDir: join(dir, 'damaged-ledger.jsonl') })).not.toThrow()
  })

  it('grows the reverse tail window until it finds an activity', () => {
    const filler = Array.from({ length: 200 }, () => ({
      type: 'message',
      message: { role: 'user', content: 'x'.repeat(700) },
    }))
    const file = writeRows('growing-tail', [toolCall(10_000), ...filler])
    transcriptReads.length = 0
    expect(readLatestSessionActivity(file)).toMatchObject({ kind: 'tool', at: 10_000 })
    // The second window is `min(64K * 4, file size)`, so assert the growth rule rather
    // than a fixed second size: the tail must be re-read with a strictly larger window
    // that never exceeds the file.
    const sizes = transcriptReads.map(read => read.length)
    const fileSize = statSync(file).size
    expect(sizes[0]).toBe(Math.min(64 * 1024, fileSize))
    expect(sizes.length).toBeGreaterThan(1)
    expect(sizes[1]).toBeGreaterThan(sizes[0])
    expect(sizes[1]).toBe(Math.min(256 * 1024, fileSize))
  })

  it('stops growing at 4MB and never reads the whole transcript at once', () => {
    const filler = Array.from({ length: 7000 }, () => ({
      type: 'message',
      message: { role: 'user', content: 'x'.repeat(700) },
    }))
    const file = writeRows('bounded-tail', [toolCall(10_000), ...filler])
    transcriptReads.length = 0
    expect(readLatestSessionActivity(file)).toBeUndefined()
    const size = statSync(file).size
    expect(size).toBeGreaterThan(4 * 1024 * 1024)
    expect(transcriptReads.map(read => read.length)).toEqual([
      64 * 1024,
      256 * 1024,
      1024 * 1024,
      4 * 1024 * 1024,
    ])
    expect(transcriptReads.every(read => read.length < size)).toBe(true)
  })

  it('memoizes unchanged transcripts and re-reads after append', () => {
    const file = writeRows('cache', [assistant(20_000, 'old')])
    expect(readLatestSessionActivityCached(file)).toMatchObject({ at: 20_000 })
    const open = vi.spyOn(fs, 'openSync')
    expect(readLatestSessionActivityCached(file)).toMatchObject({ at: 20_000 })
    expect(open).not.toHaveBeenCalled()
    open.mockRestore()
    appendFileSync(file, JSON.stringify(assistant(21_000, 'new')) + '\n')
    expect(readLatestSessionActivityCached(file)).toMatchObject({ at: 21_000, label: 'new' })
  })

  it('expires stale heartbeats for both busy and waitingOn', () => {
    const now = Date.now()
    const file = writeRows('stale-heartbeat', [assistant(now - 90_000, 'already persisted')])
    writeLedger([
      { workId: 'work-stale', sessionId: 'session-stale', status: 'running' },
      { event: 'heartbeat', workId: 'work-stale', at: now - 60_001, busy: true },
    ])
    expect(collectLiveSessionActivity([{ sessionId: 'session-stale', sessionFile: file }], { ledgerDir })).toEqual({
      'session-stale': { at: now - 90_000, kind: 'message', label: 'already persisted', waitingOn: 0, busy: false },
    })
  })

  it('parses an unchanged ledger only once across collections', () => {
    writeLedger([{ workId: 'cached', sessionId: 'cached-session', status: 'running' }])
    expect(collectLiveSessionActivity([], { ledgerDir })).toEqual({})
    const open = vi.spyOn(fs, 'openSync')
    expect(collectLiveSessionActivity([], { ledgerDir })).toEqual({})
    expect(open).not.toHaveBeenCalled()
  })
})
