import type { LiveSessionSummary } from '@shared/live-sessions'
import type { SubagentHistoryWindow } from './subagentHistoryWindow'
import {
  asProjectionRecord, projectStatus, recordList, textValue, workflowTaskList,
  type ProjectionRecord, type ProjectionStatus,
} from './subagentProjection'

export interface SubagentSessionItem {
  id: string
  label: string
  status: string
  bucket: ProjectionStatus
  session?: LiveSessionSummary
  record?: ProjectionRecord
  /** Wall clock when the live child process started; the only honest source for "running for". */
  startedAt?: number
  /** Last update from the workbench record; used when the process is gone. */
  updatedAt?: number
}

/** A transport connection is not a task result. Match only explicit task/session identifiers. */
export function projectSubagentSessions(
  sessions: readonly LiveSessionSummary[],
  feature: unknown,
  taskStatuses: Record<string, string> = {},
): SubagentSessionItem[] {
  const snapshot = asProjectionRecord(feature)
  const jobs = recordList(snapshot.jobs)
  const conversations = recordList(snapshot.conversations)
  const agents = recordList(snapshot.agents)
  const workflows = recordList(snapshot.workflows)
  const workflowTasks = workflows.flatMap(workflowTaskList)
  const workflowSessions = new Set(workflowTasks.map(task => textValue(task.sessionId)).filter(Boolean))
  const workflowWorkIds = new Set(workflows.flatMap(workflow => [textValue(workflow.workId),
    textValue(workflow.id).startsWith('workflow_') ? textValue(workflow.id).slice('workflow_'.length) : '']).filter(Boolean))
  const workflowIds = workflows.map(workflow => textValue(workflow.id)).filter(Boolean)
  const isWorkflow = (item: ProjectionRecord) => !!textValue(item.workflowId)
    || !!textValue(item.parentWorkflowId) || workflowSessions.has(textValue(item.sessionId) || textValue(item.id))
  const records = [...conversations, ...agents].filter(item => !isWorkflow(item))
  const workflowTaskIds = new Set(workflowTasks.map(task => textValue(task.id)).filter(Boolean))
  const remaining = new Set(sessions.filter(session => !workflowTaskIds.has(session.subagentTaskId || '') && !workflowSessions.has(session.sessionId)
    && !workflowWorkIds.has(session.subagentWorkId || '')
    && !workflowIds.some(id => session.subagentWorkId === id || session.subagentWorkId?.startsWith(`${id}:`))))
  const result: SubagentSessionItem[] = []
  const seen = new Set<string>()
  for (const item of records) {
    const recordId = textValue(item.id) || textValue(item.sessionId) || textValue(item.workId)
    if (!recordId) continue
    const job = jobs.find(candidate => candidate.kind !== 'workflow'
      && (candidate.sessionId === recordId || (!!textValue(item.workId) && candidate.workId === item.workId)))
    const workId = textValue(item.workId) || textValue(job?.workId) || recordId
    const live = [...remaining].find(session => session.sessionId === recordId
      || session.subagentWorkId === workId)
    const id = workId || recordId
    if (seen.has(id)) continue
    seen.add(id)
    if (live) remaining.delete(live)
    // Workbench's run result is newer evidence than the launch receipt. A result
    // read by the parent tool fills the gap when live snapshots contain no jobs.
    const status = textValue(item.activeRunId) ? 'running'
      : item.needsAttention === true || item.stalled === true ? 'blocked'
        : textValue(item.latestRunStatus) || textValue(job?.status) || taskStatuses[workId] || textValue(item.status)
    /**
     * A launch leaves `queued`/`running` behind forever when the caller never asks for
     * the result (no `subagent_results`), so a finished agent kept reading as 运行中 —
     * and those rows have no stop and no collapse button, which is exactly how they piled
     * up on the strip. A live process or an explicit active run is the only proof of work
     * in progress; without either the row is history and belongs in a folded group.
     */
    const projected = projectStatus(status)
    // A background launch only acknowledges the tool call. Without a child process,
    // active run, or later task result it is not evidence that work is still running.
    const bucket = !live && !textValue(item.activeRunId) && !taskStatuses[workId]
      && !textValue(item.latestRunStatus) && !textValue(job?.status) && projected === 'active'
      ? 'stopped' : projected
    result.push({ id, label: textValue(item.label) || textValue(item.task) || '子助手',
      status, bucket, session: live, record: item,
      ...(typeof live?.startedAt === 'number' ? { startedAt: live.startedAt } : {}),
      ...(typeof item.updatedAt === 'number' ? { updatedAt: item.updatedAt } : {}) })
  }
  for (const session of remaining) {
    const id = session.subagentWorkId || session.sessionId
    if (seen.has(id)) continue
    seen.add(id)
    const status = taskStatuses[session.subagentWorkId || ''] || (session.status === 'running' ? 'running' : 'unknown')
    result.push({ id, label: session.sessionName || '子助手', status, bucket: projectStatus(status), session,
      ...(typeof session.startedAt === 'number' ? { startedAt: session.startedAt } : {}) })
  }
  return result
}

export function isFailedSubagent(status: string): boolean {
  return ['failed', 'failure', 'error'].includes(status.trim().toLowerCase())
}

/** Only a stalled task or an unavailable referenced session needs human intervention. */
export function needsSubagentHandling(item: SubagentSessionItem): boolean {
  const availability = textValue(item.record?.availability)
  return item.record?.stalled === true || (!!availability && availability !== 'ready')
}

const HISTORY_WINDOW_MS = { '1h': 60 * 60_000, '6h': 6 * 60 * 60_000, '24h': 24 * 60 * 60_000, '7d': 7 * 24 * 60 * 60_000 }

/** Hide only old finished history; live work, true blockers, and missing timestamps always remain visible. */
export function filterSubagentHistory(
  items: readonly SubagentSessionItem[],
  window: SubagentHistoryWindow,
  now = Date.now(),
): { visible: SubagentSessionItem[]; hidden: SubagentSessionItem[] } {
  if (window === 'all') return { visible: [...items], hidden: [] }
  const cutoff = now - HISTORY_WINDOW_MS[window]
  const visible: SubagentSessionItem[] = []
  const hidden: SubagentSessionItem[] = []
  for (const item of items) {
    const status = item.status.trim().toLowerCase()
    const finished = item.bucket === 'completed' || item.bucket === 'stopped'
      || ((isFailedSubagent(status) || status === 'interrupted') && item.bucket !== 'active')
    const old = typeof item.updatedAt === 'number' && item.updatedAt < cutoff
    if (finished && old && item.bucket !== 'active' && !needsSubagentHandling(item)) hidden.push(item)
    else visible.push(item)
  }
  return { visible, hidden }
}

export function subagentGroups(items: readonly SubagentSessionItem[]) {
  return {
    active: items.filter(item => item.bucket === 'active'),
    attention: items.filter(item => item.bucket === 'attention' || item.bucket === 'unknown'),
    completed: items.filter(item => item.bucket === 'completed'),
    stopped: items.filter(item => item.bucket === 'stopped'),
  }
}
