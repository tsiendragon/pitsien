import { useEffect, useState } from 'react'
import type { LiveSessionActivity } from '@shared/live-sessions'
import { liveSessionApi } from './api'

const REFRESH_MS = 30_000

/**
 * Latest observable activity for every live session. sessionIds only signals
 * list additions/removals that should refresh immediately; the endpoint always
 * returns all live sessions. Then refresh every 30s while visible. Requests
 * never overlap; failures are decorative-only and leave the last good snapshots.
 */
export function useLiveSessionActivity(sessionIds: string[] = []): Record<string, LiveSessionActivity> | undefined {
  const [activities, setActivities] = useState<Record<string, LiveSessionActivity> | undefined>(undefined)
  const idsKey = [...new Set(sessionIds)].sort().join(',')

  useEffect(() => {
    let alive = true
    let inFlight = false

    const load = async () => {
      if (inFlight) return
      inFlight = true
      try {
        const next = await liveSessionApi.activity()
        if (alive && next && typeof next === 'object' && next.sessions) setActivities(next.sessions)
      } catch {
        // The activity line is optional; the session list remains usable offline.
      } finally {
        inFlight = false
      }
    }
    void load()
    const timer = setInterval(() => {
      if (document.visibilityState === 'hidden') return
      void load()
    }, REFRESH_MS)
    return () => { alive = false; clearInterval(timer) }
  }, [idsKey])

  return activities
}
