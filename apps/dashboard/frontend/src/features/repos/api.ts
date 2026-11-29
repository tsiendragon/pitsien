import type { RepoCommitDetail, RepoEntry, RepoFileDiff, RepoGitStatus, RepoGraphPage, RepoView } from '@shared/repos'

export class RepoApiError extends Error {
  constructor(readonly status: number, readonly code: string, message: string) {
    super(message)
    this.name = 'RepoApiError'
  }
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const response = await fetch(path, { credentials: 'same-origin', ...init, headers: { 'Content-Type': 'application/json', ...init?.headers } })
  const body = await response.json().catch(() => ({})) as Record<string, unknown>
  if (!response.ok) {
    const text = typeof body.message === 'string' ? body.message : typeof body.hint === 'string' ? body.hint : `HTTP ${response.status}`
    throw new RepoApiError(response.status, typeof body.error === 'string' ? body.error : 'repo_request_failed', text)
  }
  return body as T
}

export type RepoInputBody = Partial<Pick<RepoEntry, 'id' | 'path' | 'name' | 'tags' | 'pinned' | 'defaultBranch'>>
export interface RepoGraphResponse extends RepoGraphPage {
  repo: { id: string; name: string; path: string }
  /** null while the background status read is still running. */
  status: RepoGitStatus | null
}

export const repoApi = {
  /** `refresh` recomputes every status in the background; poll again until `refreshing` clears. */
  list: (refresh = false) => request<{ repos: RepoView[] }>(`/api/dash/repos${refresh ? '?refresh=1' : ''}`).then(r => r.repos),
  add: (body: RepoInputBody) => request<{ repo: RepoView }>('/api/dash/repos', { method: 'POST', body: JSON.stringify(body) }).then(r => r.repo),
  update: (id: string, body: RepoInputBody) => request<{ repo: RepoView }>(`/api/dash/repos/${encodeURIComponent(id)}`, { method: 'PATCH', body: JSON.stringify(body) }).then(r => r.repo),
  remove: (id: string) => request<{ ok: true }>(`/api/dash/repos/${encodeURIComponent(id)}`, { method: 'DELETE' }),
  fetch: (id: string) => request<{ repo: RepoView }>(`/api/dash/repos/${encodeURIComponent(id)}/fetch`, { method: 'POST', body: '{}' }).then(r => r.repo),
  graph: (id: string, scope: 'all' | 'head', cursor: number) =>
    request<RepoGraphResponse>(`/api/dash/repos/${encodeURIComponent(id)}/graph?scope=${scope}&cursor=${cursor}`),
  commit: (id: string, sha: string) =>
    request<{ commit: RepoCommitDetail }>(`/api/dash/repos/${encodeURIComponent(id)}/commit/${encodeURIComponent(sha)}`).then(r => r.commit),
  fileDiff: (id: string, sha: string, filePath: string) =>
    request<{ diff: RepoFileDiff }>(`/api/dash/repos/${encodeURIComponent(id)}/commit/${encodeURIComponent(sha)}/diff?path=${encodeURIComponent(filePath)}`).then(r => r.diff),
}

export function relativeTime(seconds: number, now = Date.now()): string {
  const diff = Math.max(0, Math.floor(now / 1000) - seconds)
  if (diff < 60) return '刚刚'
  if (diff < 3600) return `${Math.floor(diff / 60)} 分钟前`
  if (diff < 86400) return `${Math.floor(diff / 3600)} 小时前`
  if (diff < 86400 * 30) return `${Math.floor(diff / 86400)} 天前`
  if (diff < 86400 * 365) return `${Math.floor(diff / (86400 * 30))} 个月前`
  return `${Math.floor(diff / (86400 * 365))} 年前`
}

/** Remotes may embed credentials (`https://user:token@host/...`); never render them verbatim. */
export function scrubRemote(remote: string): string {
  return remote
    .replace(/\/\/[^/@]+@/, '//***@')
    .replace(/(?:github_pat_|ghp_|gho_|ghu_|ghs_|ghr_)[A-Za-z0-9_]+/g, '***')
}

/** SSH and HTTPS forms of one remote, so either can be copied without editing the URL by hand. */
export interface RemoteForms { ssh: string | null; https: string | null }

const NO_FORMS: RemoteForms = { ssh: null, https: null }

function remotePath(raw: string): string | null {
  const path = raw.replace(/^\/+/, '').replace(/\/+$/, '').replace(/\.git$/, '')
  return path.includes('/') ? path : null
}

export function remoteForms(remote: string): RemoteForms {
  const text = remote.trim()
  if (!text) return NO_FORMS
  if (text.includes('://')) {
    const url = /^(?:https?|ssh|git):\/\/(?:[^@/]+@)?([^/:]+)(?::(\d+))?\/(.+)$/.exec(text)
    if (!url) return NO_FORMS
    const [, host, port, raw] = url
    const path = remotePath(raw ?? '')
    if (!host || !path) return NO_FORMS
    return {
      ssh: port ? `ssh://git@${host}:${port}/${path}.git` : `git@${host}:${path}.git`,
      https: `https://${host}/${path}.git`,
    }
  }
  const scp = /^(?:[\w.-]+@)?([\w.-]+):(.+)$/.exec(text)
  if (!scp) return NO_FORMS
  const [, host, raw] = scp
  const path = remotePath(raw ?? '')
  if (!host || !path) return NO_FORMS
  return { ssh: `git@${host}:${path}.git`, https: `https://${host}/${path}.git` }
}

/** Reasons a repo deserves a look; the "需要处理" filter is simply "any reason". */
export function attentionReasons(repo: RepoView): string[] {
  if (!repo.exists) return ['路径不存在']
  const s = repo.status
  if (!s || !s.isGit) return []
  const reasons: string[] = []
  if (s.conflicted) reasons.push('有冲突')
  if (s.detached) reasons.push('游离 HEAD')
  if (!s.identity) reasons.push('缺提交身份')
  if (s.ahead) reasons.push(`未推送 ${s.ahead}`)
  if (s.behind) reasons.push(`落后 ${s.behind}`)
  if (repo.defaultBranch && s.branch && s.branch !== repo.defaultBranch) reasons.push(`不在 ${repo.defaultBranch}`)
  return reasons
}
