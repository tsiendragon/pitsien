// Bounded, versioned IndexedDB snapshots of real live-session details.
import type { LiveSessionDetail, LiveSessionSummary } from '@shared/live-sessions'
import type { LiveSessionDetailState } from '../../store/liveSessionsSlice'

export const LIVE_SESSION_CACHE_MAX_SESSIONS = 50
export const LIVE_SESSION_CACHE_MAX_ENTRIES = 200

const DATABASE_NAME = 'pi-live-session-offline-cache'
const DATABASE_VERSION = 1
const SNAPSHOT_VERSION = 1
const STORE_NAME = 'details'
const SESSION_INDEX = 'sessionId'
const KEY_PREFIX = 'process:'

interface CacheEnvelope {
  version: typeof SNAPSHOT_VERSION
  processInstanceId: string
  sessionId: string
  savedAt: number
  json: string
}

/**
 * A snapshot contains only renderable detail data; auth tickets, leases and
 * unanswered dialogs are excluded. A restored approval must never reappear:
 * the server re-asks live prompts, disk must not replay an answered one.
 */
export interface LiveSessionOfflineSnapshot {
  version: typeof SNAPSHOT_VERSION
  processInstanceId: string
  sessionId: string
  summary: LiveSessionSummary
  entries: unknown[]
  replayEpoch?: string
  goal?: LiveSessionDetail['goal']
  entriesTruncated?: boolean
  totalEntries?: number
  snapshotStartIndex?: number
  earlierPage?: LiveSessionDetailState['earlierPage']
}

/** Cache dependencies are injectable so browser storage failures can be tested without altering the network path. */
export interface LiveSessionOfflineCache {
  load(processInstanceId: string, sessionId?: string): Promise<LiveSessionOfflineSnapshot | undefined>
  save(detail: LiveSessionDetailState): Promise<void>
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return !!value && typeof value === 'object' && !Array.isArray(value)
}

function optionalNumber(value: unknown): value is number | undefined {
  return value === undefined || (typeof value === 'number' && Number.isFinite(value))
}

function parseSnapshot(envelope: unknown): LiveSessionOfflineSnapshot | undefined {
  // IndexedDB is a persistence trust boundary: reject malformed or old-format rows.
  if (!isRecord(envelope) || envelope.version !== SNAPSHOT_VERSION
    || typeof envelope.processInstanceId !== 'string' || typeof envelope.sessionId !== 'string'
    || typeof envelope.json !== 'string') return undefined
  try {
    const value: unknown = JSON.parse(envelope.json)
    if (!isRecord(value) || value.version !== SNAPSHOT_VERSION
      || value.processInstanceId !== envelope.processInstanceId || value.sessionId !== envelope.sessionId
      || !isRecord(value.summary) || !Array.isArray(value.entries) || value.entries.length > LIVE_SESSION_CACHE_MAX_ENTRIES) return undefined
    const summary = value.summary
    if (summary.processInstanceId !== envelope.processInstanceId || summary.sessionId !== envelope.sessionId
      || typeof summary.eventSequence !== 'number' || !Number.isSafeInteger(summary.eventSequence)
      || typeof summary.revision !== 'number' || !Number.isSafeInteger(summary.revision)
      || (value.replayEpoch !== undefined && typeof value.replayEpoch !== 'string')
      || !optionalNumber(value.snapshotStartIndex) || !optionalNumber(value.totalEntries)) return undefined
    // Rows written before dialogs were excluded still carry `pendingUi`; drop
    // it here so a stale approval cannot be revived by a page reload.
    const snapshot = { ...(value as Record<string, unknown>) }
    delete snapshot.pendingUi
    return snapshot as unknown as LiveSessionOfflineSnapshot
  } catch {
    return undefined
  }
}

function recordKey(processInstanceId: string): string {
  return KEY_PREFIX + processInstanceId
}

function toSnapshot(detail: LiveSessionDetailState): LiveSessionOfflineSnapshot {
  const truncated = detail.entriesTruncated || detail.entries.length > LIVE_SESSION_CACHE_MAX_ENTRIES
  const removed = truncated ? Math.max(0, detail.entries.length - LIVE_SESSION_CACHE_MAX_ENTRIES) : 0
  const earlierPage = detail.earlierPage
    ? {
        nextBefore: detail.earlierPage.nextBefore,
        rawPrefixCount: Math.max(0, detail.earlierPage.rawPrefixCount - removed),
        visiblePrefixCount: Math.max(0, detail.earlierPage.visiblePrefixCount - removed),
      }
    : undefined
  return {
    version: SNAPSHOT_VERSION,
    processInstanceId: detail.summary.processInstanceId,
    sessionId: detail.summary.sessionId,
    summary: { ...detail.summary, claim: { state: 'unclaimed' } },
    entries: removed > 0 ? detail.entries.slice(removed) : detail.entries,
    ...(detail.replayEpoch ? { replayEpoch: detail.replayEpoch } : {}),
    ...(detail.goal ? { goal: detail.goal } : {}),
    ...(truncated ? { entriesTruncated: true, totalEntries: detail.totalEntries ?? detail.entries.length } : {}),
    ...(detail.snapshotStartIndex !== undefined ? { snapshotStartIndex: Math.max(0, detail.snapshotStartIndex - removed) } : {}),
    ...(earlierPage ? { earlierPage } : {}),
  }
}

function requestResult<T>(request: IDBRequest<T>): Promise<T> {
  return new Promise((resolve, reject) => {
    request.onsuccess = () => resolve(request.result)
    request.onerror = () => reject(request.error ?? new Error('IndexedDB request failed'))
  })
}

function transactionDone(transaction: IDBTransaction): Promise<void> {
  return new Promise((resolve, reject) => {
    transaction.oncomplete = () => resolve()
    transaction.onabort = () => reject(transaction.error ?? new Error('IndexedDB transaction aborted'))
    transaction.onerror = () => reject(transaction.error ?? new Error('IndexedDB transaction failed'))
  })
}

function openDatabase(factory: IDBFactory): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const request = factory.open(DATABASE_NAME, DATABASE_VERSION)
    request.onupgradeneeded = () => {
      const database = request.result
      const store = database.objectStoreNames.contains(STORE_NAME)
        ? request.transaction!.objectStore(STORE_NAME)
        : database.createObjectStore(STORE_NAME)
      if (!store.indexNames.contains(SESSION_INDEX)) store.createIndex(SESSION_INDEX, 'sessionId', { unique: false })
    }
    request.onsuccess = () => {
      request.result.onversionchange = () => request.result.close()
      resolve(request.result)
    }
    request.onerror = () => reject(request.error ?? new Error('IndexedDB is unavailable'))
    request.onblocked = () => reject(new Error('IndexedDB upgrade is blocked'))
  })
}

/** Create a cache that keeps the most recently written 50 sessions in one object store. */
export function createLiveSessionOfflineCache(
  storage?: IDBFactory | (() => IDBFactory | undefined),
  now: () => number = Date.now,
): LiveSessionOfflineCache {
  const factory = (): IDBFactory | undefined => {
    // Accessing the property itself can throw in privacy-restricted frames.
    if (storage) return typeof storage === 'function' ? storage() : storage
    try { return globalThis.indexedDB } catch { return undefined }
  }
  let database: Promise<IDBDatabase> | undefined
  let lastSavedAt = 0
  const open = (): Promise<IDBDatabase> => {
    const indexedDB = factory()
    if (!indexedDB) return Promise.reject(new Error('IndexedDB is unavailable'))
    database ??= openDatabase(indexedDB).catch(error => {
      database = undefined
      throw error
    })
    return database
  }

  return {
    async load(processInstanceId, sessionId) {
      if (!processInstanceId) return undefined
      try {
        if (!factory()) return undefined
        const db = await open()
        const transaction = db.transaction(STORE_NAME, 'readonly')
        const done = transactionDone(transaction)
        const store = transaction.objectStore(STORE_NAME)
        const envelope = await requestResult<unknown>(store.get(recordKey(processInstanceId)))
        let snapshot = parseSnapshot(envelope)
        if (snapshot?.processInstanceId !== processInstanceId) snapshot = undefined
        const directKeyMissing = envelope === undefined || !snapshot
        if (snapshot && sessionId && snapshot.sessionId !== sessionId) snapshot = undefined
        // A row stored under this exact key is the answer for this process: if it
        // names another session that is a conflict, not a migration. Only a
        // process with no usable row of its own may be re-keyed, and only by a
        // sessionId the server already listed for it.
        if (!snapshot && directKeyMissing && sessionId) {
          // A restart may change processInstanceId. Only the server-listed sessionId authorizes this re-keying.
          const matches = await requestResult<unknown[]>(store.index(SESSION_INDEX).getAll(sessionId))
          const candidates = matches.map(row => ({ row, snapshot: parseSnapshot(row) }))
            .filter((row): row is { row: CacheEnvelope; snapshot: LiveSessionOfflineSnapshot } =>
              isRecord(row.row) && typeof row.row.savedAt === 'number' && row.snapshot?.sessionId === sessionId)
            .sort((left, right) => right.row.savedAt - left.row.savedAt)
          const cached = candidates[0]?.snapshot
          if (cached) snapshot = { ...cached, processInstanceId,
            summary: { ...cached.summary, processInstanceId, claim: { state: 'unclaimed' } } }
        }
        await done
        return snapshot
      } catch {
        return undefined
      }
    },

    async save(detail) {
      if (detail.needsResync) return
      const savedAt = Math.max(now(), lastSavedAt + 1)
      lastSavedAt = savedAt
      try {
        if (!factory()) return
        const db = await open()
        const transaction = db.transaction(STORE_NAME, 'readwrite')
        const done = transactionDone(transaction)
        const store = transaction.objectStore(STORE_NAME)
        const envelope: CacheEnvelope = {
          version: SNAPSHOT_VERSION,
          processInstanceId: detail.summary.processInstanceId,
          sessionId: detail.summary.sessionId,
          savedAt,
          json: JSON.stringify(toSnapshot(detail)),
        }
        store.put(envelope, recordKey(detail.summary.processInstanceId))
        const rows = await requestResult<unknown[]>(store.getAll())
        const valid = rows.filter((row): row is CacheEnvelope => isRecord(row)
          && typeof row.processInstanceId === 'string' && typeof row.sessionId === 'string'
          && typeof row.savedAt === 'number')
        const kept = new Set(valid.filter(row => row.processInstanceId !== detail.summary.processInstanceId
          && row.sessionId !== detail.summary.sessionId)
          .sort((left, right) => right.savedAt - left.savedAt)
          .slice(0, LIVE_SESSION_CACHE_MAX_SESSIONS - 1)
          .map(row => recordKey(row.processInstanceId)))
        kept.add(recordKey(detail.summary.processInstanceId))
        await new Promise<void>((resolve, reject) => {
          const cursor = store.openKeyCursor()
          cursor.onerror = () => reject(cursor.error)
          cursor.onsuccess = () => {
            const current = cursor.result
            if (!current) { resolve(); return }
            // The current value was inserted above, so no read can invalidate it during this transaction.
            if (!kept.has(String(current.key))) store.delete(current.key)
            current.continue()
          }
        })
        await done
      } catch {
        // Persistence is optional: never surface storage failures as live-session errors.
      }
    },
  }
}
