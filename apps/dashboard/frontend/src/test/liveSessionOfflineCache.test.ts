import { describe, expect, it } from 'vitest'
import { IDBFactory as FakeIndexedDBFactory } from 'fake-indexeddb'
import type { LiveSessionSummary } from '@shared/live-sessions'
import {
  createLiveSessionOfflineCache,
  LIVE_SESSION_CACHE_MAX_ENTRIES,
  LIVE_SESSION_CACHE_MAX_SESSIONS,
} from '../features/live-sessions/liveSessionOfflineCache'
import type { LiveSessionDetailState } from '../store/liveSessionsSlice'

function detail(processInstanceId: string, entries: unknown[] = [], sessionId = `session-${processInstanceId}`): LiveSessionDetailState {
  const summary: LiveSessionSummary = {
    processInstanceId,
    sessionId,
    pid: 123,
    cwd: '/tmp/project',
    canonicalCwd: '/tmp/project',
    mode: 'tui',
    status: 'idle',
    claim: { state: 'claimed', leaseId: 'do-not-persist' },
    startedAt: 1,
    lastActivityAt: 2,
    revision: 3,
    eventSequence: 42,
  }
  return { summary, entries, replayEpoch: 'epoch-7' }
}

function records(factory: IDBFactory): Promise<unknown[]> {
  return new Promise((resolve, reject) => {
    const request = factory.open('pi-live-session-offline-cache', 1)
    request.onerror = () => reject(request.error)
    request.onsuccess = () => {
      const db = request.result
      const read = db.transaction('details', 'readonly').objectStore('details').getAll()
      read.onerror = () => reject(read.error)
      read.onsuccess = () => { resolve(read.result); db.close() }
    }
  })
}

describe('liveSessionOfflineCache', () => {
  it('round-trips real entries and the replay cursor without persisting a claim lease', async () => {
    const factory = new FakeIndexedDBFactory()
    const cache = createLiveSessionOfflineCache(factory, () => 10)
    const value = detail('process-a', [{ type: 'message', id: 'entry-1', message: { role: 'assistant', content: 'cached text' } }])
    await cache.save(value)

    const restored = await cache.load('process-a')
    expect(restored).toMatchObject({
      processInstanceId: 'process-a', sessionId: 'session-process-a',
      replayEpoch: 'epoch-7', entries: value.entries,
      summary: { eventSequence: 42, claim: { state: 'unclaimed' } },
    })
    expect(JSON.stringify(await records(factory))).not.toContain('do-not-persist')
  })

  it('bounds each session to the latest 200 real entries', async () => {
    const cache = createLiveSessionOfflineCache(new FakeIndexedDBFactory())
    const entries = Array.from({ length: 205 }, (_, index) => ({ type: 'message', id: `entry-${index}` }))
    await cache.save(detail('process-a', entries))

    const restored = await cache.load('process-a')
    expect(restored?.entries).toHaveLength(LIVE_SESSION_CACHE_MAX_ENTRIES)
    expect(restored?.entries).toEqual(entries.slice(5))
    expect(restored).toMatchObject({ entriesTruncated: true, totalEntries: 205 })
  })

  it('retains only the 50 most recently written sessions, including same-millisecond writes', async () => {
    const factory = new FakeIndexedDBFactory()
    const cache = createLiveSessionOfflineCache(factory, () => 100)
    for (let index = 0; index < 52; index++) await cache.save(detail(`process-${index}`))

    const rows = await records(factory)
    expect(rows).toHaveLength(LIVE_SESSION_CACHE_MAX_SESSIONS)
    expect(await cache.load('process-0')).toBeUndefined()
    expect(await cache.load('process-1')).toBeUndefined()
    expect((await cache.load('process-51'))?.sessionId).toBe('session-process-51')
  })

  it('ignores corrupt JSON and schema-invalid snapshots', async () => {
    const factory = new FakeIndexedDBFactory()
    const cache = createLiveSessionOfflineCache(factory)
    await cache.save(detail('process-a'))
    await new Promise<void>((resolve, reject) => {
      const request = factory.open('pi-live-session-offline-cache', 1)
      request.onerror = () => reject(request.error)
      request.onsuccess = () => {
        const store = request.result.transaction('details', 'readwrite').objectStore('details')
        const row = store.get('process:process-a')
        row.onerror = () => reject(row.error)
        row.onsuccess = () => {
          const envelope = row.result as Record<string, unknown>
          store.put({ ...envelope, json: '{broken' }, 'process:process-a').onsuccess = () => resolve()
        }
      }
    })
    expect(await cache.load('process-a')).toBeUndefined()

    const missing = createLiveSessionOfflineCache(factory)
    expect(await missing.load('unknown')).toBeUndefined()
  })

  it('re-keys a listed sessionId only when the process key holds no usable row', async () => {
    const factory = new FakeIndexedDBFactory()
    const cache = createLiveSessionOfflineCache(factory)
    await cache.save(detail('old-process', [{ type: 'message', id: 'stable-entry' }], 'stable-session'))

    // A restarted session has a new processInstanceId and therefore no row of
    // its own; the server-listed sessionId authorizes borrowing the old row.
    const restored = await cache.load('current-process', 'stable-session')
    expect(restored).toMatchObject({
      processInstanceId: 'current-process', sessionId: 'stable-session',
      summary: { processInstanceId: 'current-process', sessionId: 'stable-session' },
      entries: [{ id: 'stable-entry' }],
    })

    // The same request while the key holds a different session is a conflict:
    // the stored identity wins and nothing is borrowed.
    await cache.save(detail('other-process', [{ type: 'message', id: 'own-entry' }], 'own-session'))
    expect(await cache.load('other-process', 'stable-session')).toBeUndefined()
    expect(await cache.load('other-process')).toMatchObject({ sessionId: 'own-session', entries: [{ id: 'own-entry' }] })
  })

  it('never restores pending approval dialogs, only readable transcript text', async () => {
    const factory = new FakeIndexedDBFactory()
    const cache = createLiveSessionOfflineCache(factory)
    const value = detail('process-a', [{ type: 'message', id: 'entry-1', message: { role: 'assistant', content: 'still readable' } }])
    value.pendingUi = [{
      id: 'ui-1', method: 'confirm', title: 'Run rm -rf build?', message: 'already answered before reload', options: ['yes', 'no'],
    }]
    await cache.save(value)

    const restored = await cache.load('process-a')
    expect(restored?.entries).toEqual(value.entries)
    expect(restored && 'pendingUi' in restored).toBe(false)
    expect(JSON.stringify(await records(factory))).not.toContain('already answered before reload')
  })

  it('drops pending dialogs left in rows written by older versions', async () => {
    const factory = new FakeIndexedDBFactory()
    const cache = createLiveSessionOfflineCache(factory)
    await cache.save(detail('process-a', [{ type: 'message', id: 'entry-1' }]))
    await new Promise<void>((resolve, reject) => {
      const request = factory.open('pi-live-session-offline-cache', 1)
      request.onerror = () => reject(request.error)
      request.onsuccess = () => {
        const store = request.result.transaction('details', 'readwrite').objectStore('details')
        const row = store.get('process:process-a')
        row.onerror = () => reject(row.error)
        row.onsuccess = () => {
          const envelope = row.result as Record<string, unknown>
          const legacy = { ...JSON.parse(String(envelope.json)) as Record<string, unknown> }
          legacy.pendingUi = [{ id: 'legacy-ui', method: 'sudo', title: 'stale prompt' }]
          store.put({ ...envelope, json: JSON.stringify(legacy) }, 'process:process-a').onsuccess = () => resolve()
        }
      }
    })

    const restored = await cache.load('process-a')
    expect(restored?.entries).toEqual([{ type: 'message', id: 'entry-1' }])
    expect(restored && 'pendingUi' in restored).toBe(false)
  })

  it('degrades to an empty read and a no-op write when IndexedDB is unavailable', async () => {
    const cache = createLiveSessionOfflineCache(undefined)
    await expect(cache.save(detail('process-a'))).resolves.toBeUndefined()
    await expect(cache.load('process-a')).resolves.toBeUndefined()

    const unavailable = { open: () => { throw new Error('denied') } } as unknown as IDBFactory
    const denied = createLiveSessionOfflineCache(unavailable)
    await expect(denied.save(detail('process-a'))).resolves.toBeUndefined()
    await expect(denied.load('process-a')).resolves.toBeUndefined()
    const restricted = createLiveSessionOfflineCache(() => { throw new Error('security error') })
    await expect(restricted.save(detail('process-a'))).resolves.toBeUndefined()
    await expect(restricted.load('process-a')).resolves.toBeUndefined()
  })

  it('uses a server-confirmed sessionId fallback only when the process key has no valid match', async () => {
    const factory = new FakeIndexedDBFactory()
    const cache = createLiveSessionOfflineCache(factory)
    await cache.save(detail('old-process', [{ type: 'message', id: 'same-session' }], 'stable-session'))
    await cache.save(detail('other-process', [{ type: 'message', id: 'other-session' }], 'different-session'))

    expect(await records(factory)).toMatchObject([
      { processInstanceId: 'old-process', sessionId: 'stable-session' },
      { processInstanceId: 'other-process', sessionId: 'different-session' },
    ])
    const restored = await cache.load('new-process', 'stable-session')
    expect(restored).toMatchObject({
      processInstanceId: 'new-process', sessionId: 'stable-session',
      summary: { processInstanceId: 'new-process', sessionId: 'stable-session' },
      entries: [{ id: 'same-session' }],
    })
    expect(await cache.load('new-process', 'unrelated-session')).toBeUndefined()
    expect(await cache.load('other-process')).toMatchObject({ sessionId: 'different-session' })
    // Exact key + same sessionId is a hit, never a re-key.
    expect(await cache.load('other-process', 'different-session')).toMatchObject({
      processInstanceId: 'other-process', sessionId: 'different-session', entries: [{ id: 'other-session' }],
    })
    // Exact key + wrong sessionId is a conflict: the process key already has a
    // session, so the index must not override it.
    expect(await cache.load('other-process', 'stable-session')).toBeUndefined()
    await cache.save(detail('old-process', [{ type: 'message', id: 'same-session' }], 'different-session'))
    // One live process per session: the newer write retires the older row for
    // that sessionId instead of leaving two owners behind.
    expect((await records(factory)).filter(row => (row as { sessionId?: string }).sessionId === 'different-session')).toHaveLength(1)
    expect(await cache.load('other-process', 'stable-session')).toBeUndefined()
  })
})
