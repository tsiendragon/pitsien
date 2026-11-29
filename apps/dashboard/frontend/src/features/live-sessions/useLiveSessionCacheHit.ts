import { useEffect, useState } from 'react'
import type { CacheHitStats } from '@shared/usage'
import { liveSessionApi } from './api'

const REFRESH_MS = 30_000
const PARTIAL_RETRY_MS = 1_500
const PARTIAL_RETRY_MAX = 3

/**
 * Prompt-cache hit stats for the sidebar, trimmed server-side to `sessionIds`.
 * Fetch on mount / when the (sorted) id set changes, then every 30s while the
 * page is visible. While the server reports `partial` (first scan, ~1s) re-pull
 * after 1.5s, at most 3 times, then fall back to the 30s poll. Requests never
 * overlap. Purely decorative: failures leave the last good value.
 */
export function useLiveSessionCacheHit(sessionIds: string[] = []): CacheHitStats | undefined {
  const [stats, setStats] = useState<CacheHitStats | undefined>(undefined)
  const idsKey = [...new Set(sessionIds)].sort().join(',')

  useEffect(() => {
    let alive = true
    let inFlight = false
    let retryTimer: ReturnType<typeof setTimeout> | undefined
    let retries = 0
    const ids = idsKey ? idsKey.split(',') : []

    const load = async (fromRetry = false) => {
      if (inFlight) return
      inFlight = true
      let partial = false
      try {
        const next = await liveSessionApi.cacheHit(ids)
        if (alive && next && typeof next === 'object' && next.global && next.sessions) {
          setStats(next)
          partial = next.partial === true
        }
      } catch {
        // silent: the badge just stays hidden / stale
      } finally {
        inFlight = false
      }
      if (!alive) return
      if (!fromRetry) retries = 0
      if (partial && retries < PARTIAL_RETRY_MAX) {
        retries += 1
        clearTimeout(retryTimer)
        retryTimer = setTimeout(() => { void load(true) }, PARTIAL_RETRY_MS)
      }
    }
    void load()
    const timer = setInterval(() => {
      if (document.visibilityState === 'hidden') return
      void load()
    }, REFRESH_MS)
    return () => { alive = false; clearInterval(timer); clearTimeout(retryTimer) }
  }, [idsKey])

  return stats
}
