import { once } from 'node:events'
import { mkdtemp, readFile, rm } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import express from 'express'
import WebSocket from 'ws'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { LiveSessionBrowserAuth } from '../live-sessions/auth.js'
import { LiveSessionGroupStore } from '../live-sessions/groups.js'
import { LiveSessionMetaStore } from '../live-sessions/meta.js'
import { LiveSessionOrderStore } from '../live-sessions/order.js'
import { LiveSessionRegistry } from '../live-sessions/registry.js'
import { createLiveSessionRoutes } from '../routes/live-sessions.js'

describe('live session WebSocket subscriptions', () => {
  let base, server, routes, registry, auth, cookie, origin
  const sockets = []
  const transports = new Map()
  beforeEach(async () => {
    base = await mkdtemp(path.join(os.tmpdir(), 'live-subscription-'))
    auth = new LiveSessionBrowserAuth({ tokenPath: path.join(base, 'token') })
    registry = new LiveSessionRegistry()
    const app = express()
    routes = createLiveSessionRoutes({
      app, registry, auth,
      groupStore: new LiveSessionGroupStore(path.join(base, 'groups')),
      metaStore: new LiveSessionMetaStore(path.join(base, 'meta')),
      orderStore: new LiveSessionOrderStore(path.join(base, 'order')),
    })
    for (const id of ['X', 'Y']) {
      const transport = { send() {} }
      transports.set(id, transport)
      const summary = {
        processInstanceId: id, sessionId: `pi-${id}`, pid: 42, cwd: base, canonicalCwd: base, mode: 'tui',
        status: 'idle', claim: { state: 'unclaimed' }, startedAt: 1, lastActivityAt: 2, revision: 1, eventSequence: 0,
      }
      registry.connect({ ...summary, type: 'hello', protocolVersion: 2, brokerToken: 'token' }, base, transport)
      registry.applySnapshot({ type: 'snapshot', processInstanceId: id, revision: 1, sequence: 0, summary, entries: [] }, transport, base)
    }
    await routes.start()
    server = app.listen(0, '127.0.0.1')
    server.on('upgrade', (req, socket, head) => { if (!routes.handleUpgrade(req, socket, head)) socket.destroy() })
    await once(server, 'listening')
    origin = `http://127.0.0.1:${server.address().port}`
    const login = await auth.authenticate((await readFile(auth.tokenPath, 'utf8')).trim(), false)
    cookie = login.setCookie.split(';', 1)[0]
  })
  afterEach(async () => {
    for (const ws of sockets.splice(0)) ws.terminate()
    await routes.stop()
    await registry.stop()
    await auth.stop()
    await new Promise(resolve => server.close(resolve))
    await rm(base, { recursive: true, force: true })
  })

  // The pong follows all earlier frames in both directions; no sleeps for negative assertions.
  async function drain(ws) {
    const pong = once(ws, 'pong')
    ws.ping()
    await pong
  }
  async function connect(params = {}, options = {}) {
    const { ticket } = auth.issueWebSocketTicket({ headers: { cookie } })
    const query = new URLSearchParams({ ticket, ...params })
    const ws = new WebSocket(`${origin.replace('http:', 'ws:')}/api/live-sessions/ws?${query}`, { headers: { origin }, ...options })
    const upgrade = once(ws, 'upgrade')
    sockets.push(ws)
    const frames = []
    ws.on('message', data => frames.push(JSON.parse(String(data))))
    await once(ws, 'open')
    await drain(ws)
    expect(frames.shift()).toEqual({ type: 'live_session_attached', data: { sessions: registry.list() } })
    return { ws, frames, response: (await upgrade)[0] }
  }

  it('negotiates deflate optionally and sends the same snapshot in fewer wire bytes', async () => {
    const entries = timeline(120)
    seed(entries)
    const sizes = []
    for (const options of [{ perMessageDeflate: false }, {}]) {
      const compressed = options.perMessageDeflate !== false
      const { ws, response } = await connect({ session: 'missing' }, options)
      const extension = response.headers['sec-websocket-extensions']
      if (compressed) expect(extension).toContain('permessage-deflate')
      else expect(extension).toBeUndefined()

      // Initial list and pong are drained. Only the requested snapshot follows.
      const tcp = response.socket
      const before = tcp.bytesRead
      const next = once(ws, 'message')
      ws.send(JSON.stringify({ type: 'subscribe_session', processInstanceId: 'X' }))
      const [data] = await next
      const wireBytes = tcp.bytesRead - before
      expect(JSON.parse(data)).toMatchObject({ type: 'live_session_snapshot', data: { entries } })
      if (compressed) expect(wireBytes).toBeLessThan(data.length / 2)
      else expect(wireBytes).toBeGreaterThan(data.length) // includes the WS header
      sizes.push(wireBytes)

      // Even on the negotiated connection a tiny update must have RSV1 clear.
      const packet = once(tcp, 'data')
      registry.emit('event', { processInstanceId: 'X' })
      const [chunk] = await packet
      expect(chunk[0] & 0x40).toBe(0)
      ws.terminate()
    }
    expect(sizes[1]).toBeLessThan(sizes[0] / 2)
    console.info(`120-entry snapshot (TCP bytes): ${sizes[0]} plain, ${sizes[1]} deflate`)
  })

  function publish(sequence, event) {
    const frame = { type: 'event', processInstanceId: 'X', sequence, event }
    expect(registry.applyEvent(frame, transports.get('X'))).toBe(true)
    return { type: 'live_session_event', data: frame }
  }

  it('skips an up-to-date window and immediately streams the next event', async () => {
    const { ws, frames } = await connect({ session: 'X', since: '0' })
    expect(frames).toEqual([])
    const next = publish(1, { type: 'turn_start' })
    await drain(ws)
    expect(frames).toEqual([next])
  })

  it('replays exactly three original fragments, not the coalesced timeline', async () => {
    const update = delta => ({ type: 'message_update', data: { messageId: 'm', blockIndex: 0, blockType: 'text', delta } })
    publish(1, update('A'))
    const expected = [publish(2, update('B')), publish(3, { type: 'extension_ui_notify', data: { message: 'note' } }), publish(4, update('C'))]
    expect(registry.get('X').entries[0]).toMatchObject({ type: 'message_start', data: { message: { content: [{ text: 'ABC' }] } } })
    const { frames } = await connect({ session: 'X', since: '1', compact: '1' })
    expect(frames).toEqual(expected)
    console.info('three replay frames (JSON bytes):', frames.reduce((n, frame) => n + Buffer.byteLength(JSON.stringify(frame)), 0))
  })

  it.each(['-1', 'abc', '1', '1.5', '', '9007199254740993'])('falls back to snapshot for since=%j', async since => {
    expect((await connect({ session: 'X', since })).frames).toMatchObject([{ type: 'live_session_snapshot' }])
  })

  it('falls back for an evicted event or a replaced epoch at the same sequence', async () => {
    for (let seq = 1; seq <= 1001; seq++) publish(seq, { type: 'turn_start' })
    const { frames } = await connect({ session: 'X', since: '0' })
    expect(frames).toMatchObject([{ type: 'live_session_snapshot' }])
    const epoch = frames[0].data.replayEpoch
    seed([])
    expect((await connect({ session: 'X', since: '0', epoch })).frames).toMatchObject([{ type: 'live_session_snapshot' }])
  })

  it('sends only the requested compact snapshot after the full summary list', async () => {
    const { frames } = await connect({ session: 'X', compact: '1' })
    expect(frames).toMatchObject([{ type: 'live_session_snapshot', data: { summary: { processInstanceId: 'X' }, compact: true } }])
  })

  it('sends every existing session snapshot to legacy clients without a session parameter', async () => {
    const { frames } = await connect()
    expect(frames).toMatchObject(['X', 'Y'].map(processInstanceId => ({
      type: 'live_session_snapshot',
      data: { summary: { processInstanceId } },
    })))
  })

  it('sends no snapshot for a missing requested session', async () => {
    expect((await connect({ session: 'missing' })).frames).toEqual([])
  })

  it('switches snapshots and scopes updates per socket without hiding list changes', async () => {
    const { ws, frames } = await connect({ session: 'Y', compact: '1' })
    const other = await connect({ session: 'Y' })
    frames.length = other.frames.length = 0
    ws.send(JSON.stringify({ type: 'subscribe_session', processInstanceId: 'X' }))
    await drain(ws)
    expect(frames.splice(0)).toMatchObject([{ type: 'live_session_snapshot', data: { summary: { processInstanceId: 'X' }, compact: true } }])
    for (const id of ['X', 'Y']) {
      const detail = registry.get(id)
      registry.emit('event', { processInstanceId: id, event: { type: 'turn_start' } })
      registry.emit('snapshot', detail)
      registry.emit('claim_changed', detail.summary)
      registry.emit('goal_changed', { processInstanceId: id })
    }
    await Promise.all([drain(ws), drain(other.ws)])
    for (const [received, id] of [[frames, 'X'], [other.frames, 'Y']]) {
      expect(received.splice(0)).toMatchObject([
        { type: 'live_session_event', data: { processInstanceId: id } },
        { type: 'live_session_snapshot', data: { summary: { processInstanceId: id } } },
        { type: 'live_session_claim_changed', data: { processInstanceId: id } },
        { type: 'live_session_goal_changed', data: { processInstanceId: id } },
      ])
    }
    ws.send(JSON.stringify({ type: 'unsubscribe_session' }))
    await drain(ws)
    registry.emit('event', { processInstanceId: 'X' })
    const detail = registry.get('X')
    registry.emit('attached', detail)
    registry.emit('detached', { summary: detail.summary })
    await drain(ws)
    expect(frames).toEqual([
      { type: 'live_session_attached', data: { sessions: [detail.summary] } },
      { type: 'live_session_detached', data: { summary: detail.summary } },
    ])
  })

  it('broadcasts a summary once per status change without leaking the timeline', async () => {
    const body = 'private message'.repeat(1000)
    seed([{ type: 'message_end', data: { text: body } }])
    const clients = await Promise.all([connect({ session: 'X' }), connect({ session: 'Y', compact: '1' }), connect(), connect()])
    const listOnly = clients[3].ws
    listOnly.send(JSON.stringify({ type: 'unsubscribe_session' }))
    await drain(listOnly)
    for (const client of clients) client.frames.length = 0
    function start(sequence) {
      expect(registry.applyEvent({ type: 'event', processInstanceId: 'X', sequence, event: { type: 'agent_start' } }, transports.get('X'))).toBe(true)
    }
    start(1)
    const summary = registry.list().find(row => row.processInstanceId === 'X')
    expect(summary.status).toBe('running')
    start(2)
    await Promise.all(clients.map(client => drain(client.ws)))
    for (const [index, { frames }] of clients.entries()) {
      const updates = frames.filter(frame => frame.type === 'live_session_summary_changed')
      expect(updates).toEqual([{ type: 'live_session_summary_changed', data: summary }])
      expect(updates[0].data).not.toHaveProperty('entries')
      expect(Buffer.byteLength(JSON.stringify(updates[0]))).toBeLessThan(1024)
      if (index === 1 || index === 3) expect(frames).toEqual(updates)
    }
  })

  it('compares projected metadata by value, including partial telemetry and clears', async () => {
    const { ws, frames } = await connect({ session: 'Y' })
    frames.length = 0
    let sequence = 0
    for (const [type, data] of [
      ['session_info_changed', { name: 'one' }], ['session_info_changed', { name: null }],
      ['model_select', { model: { provider: 'p', id: 'm' } }], ['thinking_level_select', { level: 'high' }],
      ['summary_update', { status: 'running' }],
      ['summary_update', { contextUsage: { tokens: 1, contextWindow: 100, percent: 1 } }],
      ['summary_update', { compact: { enabled: true, triggerTokens: 90, candidates: [{ source: 'target', tokens: 90 }] } }],
      ['summary_update', { compacting: { since: 1, reason: 'manual', willRetry: false } }],
      ['summary_update', { compacting: null }], ['agent_settled', {}],
    ]) {
      for (let repeat = 0; repeat < 2; repeat++) {
        registry.applyEvent({ type: 'event', processInstanceId: 'X', sequence: ++sequence, event: { type, data } }, transports.get('X'))
      }
      await drain(ws)
      expect(frames.splice(0)).toMatchObject([{ type: 'live_session_summary_changed', data: { eventSequence: sequence - 1 } }])
    }
  })

  function seed(entries) {
    const summary = registry.get('X').summary
    registry.applySnapshot({ type: 'snapshot', processInstanceId: 'X', revision: 2, sequence: 0, summary, entries }, transports.get('X'), base)
  }

  function timeline(count) {
    return Array.from({ length: count }, (_, at) => ({ type: 'turn_start', at }))
  }

  function get(suffix) {
    return fetch(`${origin}/api/live-sessions/${suffix}`, { headers: { cookie } })
  }

  it.each([0, 4, 120, 121, 838])('serves the same recent tail over WS and REST for %i entries', async count => {
    const entries = timeline(count)
    seed(entries)
    const [{ data }] = (await connect({ session: 'X' })).frames
    expect(data.entries).toEqual(entries.slice(-120))
    expect(data.totalEntries).toBe(count)
    if (count > 120) expect(data.entriesTruncated).toBe(true)
    else expect(data).not.toHaveProperty('entriesTruncated')
    expect(await (await get('X')).json()).toEqual(data)
  })

  it('preserves window metadata in compact projections and accepts a REST tail override', async () => {
    const entries = timeline(125)
    seed(entries)
    const [{ data }] = (await connect({ session: 'X', compact: '1' })).frames
    expect(data).toMatchObject({ compact: true, entriesTruncated: true, totalEntries: 125, entries: entries.slice(-120) })
    expect(await (await get('X?compact=1')).json()).toEqual(data)
    expect(await (await get('X?tail=2')).json()).toMatchObject({ entries: entries.slice(-2), entriesTruncated: true, totalEntries: 125 })
    expect((await get('X?tail=-1')).status).toBe(400)
  })

  it('advertises earlier pages even when only the WS byte budget truncates the snapshot', async () => {
    const entries = timeline(10).map(entry => ({ ...entry, text: 'x'.repeat(900_000) }))
    seed(entries)
    const [{ data }] = (await connect({ session: 'X' })).frames
    expect(data.entriesTruncated).toBe(true)
    expect(data.totalEntries).toBe(entries.length)
    expect(data.entries.length).toBeLessThan(entries.length)
    const before = data.totalEntries - data.entries.length
    expect(data.entries[0].at).toBe(before)
    expect((await (await get(`X/entries?before=${before}`)).json()).result.entries).toEqual(entries.slice(0, before))
  })

  it('replaces events outside the visible window and still streams new events', async () => {
    const old = { type: 'message_update', data: { messageId: 'm', text: 'old' } }
    seed([old, ...timeline(120)])
    const { frames, ws } = await connect({ session: 'X' })
    expect(frames.shift().data.entries).not.toContainEqual(old)
    const replacement = { type: 'message_update', data: { messageId: 'm', text: 'new' } }
    const appended = { type: 'turn_start', at: 120 }
    for (const [index, event] of [replacement, appended].entries()) {
      expect(registry.applyEvent({ type: 'event', processInstanceId: 'X', sequence: index + 1, event }, transports.get('X'))).toBe(true)
    }
    await drain(ws)
    expect(frames.map(frame => frame.data.event)).toEqual([replacement, appended])
    expect((await (await get('X/entries?before=1')).json()).result.entries).toEqual([replacement])
    const detail = await (await get('X')).json()
    expect(detail.entries.at(-1)).toEqual(appended)
    expect(detail.totalEntries).toBe(122)
  })

  it('pages backward from the snapshot boundary without overlap; caps each page at 200', async () => {
    const entries = timeline(421)
    seed(entries)
    const detail = await (await get('X')).json()
    const before = detail.totalEntries - detail.entries.length
    const first = await (await get(`X/entries?before=${before}&limit=999`)).json()
    expect(first).toEqual({ ok: true, result: { entries: entries.slice(101, 301), hasMore: true, nextBefore: 101 } })
    const second = await (await get(`X/entries?before=${first.result.nextBefore}`)).json()
    expect(second.result).toEqual({ entries: entries.slice(1, 101), hasMore: true, nextBefore: 1 })
    expect((await (await get('X/entries?before=1&limit=1')).json()).result).toEqual({ entries: entries.slice(0, 1), hasMore: false, nextBefore: null })
    expect((await (await get('X/entries?before=0')).json()).result).toEqual({ entries: [], hasMore: false, nextBefore: null })
    expect((await (await get('X/entries')).json()).result.entries).toEqual(entries.slice(-100))
  })

  it('rejects invalid page bounds, unauthenticated reads and missing sessions', async () => {
    for (const [suffix, error] of [['before=1', 'invalid_before'], ['before=-1', 'invalid_before'], ['before=x', 'invalid_before'], ['limit=1.5', 'invalid_limit'], ['limit=0', 'invalid_limit']]) {
      const res = await get(`X/entries?${suffix}`)
      expect(res.status).toBe(400)
      expect(await res.json()).toEqual({ error })
    }
    expect((await fetch(`${origin}/api/live-sessions/X/entries`)).status).toBe(401)
    const res = await get('missing/entries')
    expect(res.status).toBe(404)
    expect(await res.json()).toEqual(await (await get('missing')).json())
  })

  it('keeps the legacy snapshot window and streams events from every session', async () => {
    const entries = timeline(125)
    seed(entries)
    const { ws, frames } = await connect()
    expect(frames[0].data).toMatchObject({
      entries: entries.slice(-120),
      entriesTruncated: true,
      totalEntries: 125,
    })
    frames.length = 0
    for (const id of ['X', 'Y']) registry.emit('event', { processInstanceId: id })
    await drain(ws)
    expect(frames).toEqual(['X', 'Y'].map(processInstanceId => ({ type: 'live_session_event', data: { processInstanceId } })))
  })
})
