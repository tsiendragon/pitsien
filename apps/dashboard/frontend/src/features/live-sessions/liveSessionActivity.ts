import type { LiveSessionActivity, LiveSessionStatus } from '@shared/live-sessions'

const BUSY_STUCK_MS = 10 * 60_000
const IDLE_RUNNING_STUCK_MS = 30 * 60_000

function activityAge(at: number, now: number): string {
  const elapsed = Math.max(0, now - at)
  if (elapsed < 60_000) return `${Math.floor(elapsed / 1_000)} 秒前`
  if (elapsed < 3_600_000) return `${Math.floor(elapsed / 60_000)} 分钟前`
  if (elapsed < 86_400_000) return `${Math.floor(elapsed / 3_600_000)} 小时前`
  return `${Math.floor(elapsed / 86_400_000)} 天前`
}

/** Format one row's latest activity and flag only the two documented stall heuristics. */
export function formatLiveSessionActivity(
  activity: LiveSessionActivity | undefined,
  status: LiveSessionStatus,
  now: number = Date.now(),
): string {
  if (!activity) return '最近活动：暂无'
  const elapsed = Math.max(0, now - activity.at)
  const waitingForSubagents = status === 'idle' && activity.waitingOn > 0
  const stuck = !waitingForSubagents && (activity.busy
    ? elapsed > BUSY_STUCK_MS
    : status === 'running' && elapsed > IDLE_RUNNING_STUCK_MS)
  const waiting = activity.waitingOn > 0 ? `（等 ${activity.waitingOn} 个子代理）` : ''
  return `最近活动：${activity.label}${waiting} · ${activityAge(activity.at, now)}${stuck ? ' · 可能卡住' : ''}`
}
