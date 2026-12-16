/**
 * OpenAI Codex subscription OAuth, exposed as a browser-authenticated polling API.
 * ModelRuntime owns auth.json; attempts contain only public progress and prompts.
 */
import type { Express, Request, Response } from 'express'
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'fs'
import { join } from 'path'
import { randomUUID } from 'crypto'
import { getAgentDir, ModelRuntime } from '@earendil-works/pi-coding-agent'
import type { AuthEvent, AuthInteraction, AuthPrompt } from '@earendil-works/pi-ai'
import type { LiveSessionBrowserAuth } from '../live-sessions/auth.js'
import { requireBrowserAuth } from './require-browser-auth.js'

export interface CodexAuthRouteOptions {
  app: Express
  auth: LiveSessionBrowserAuth
}

type LoginMethod = 'device_code' | 'browser'
type AttemptStatus = 'working' | 'needs_code' | 'done' | 'failed' | 'cancelled'
type PendingPrompt = { id: string; message: string; placeholder?: string; resolve: (value: string) => void }
type Attempt = {
  method: LoginMethod
  status: AttemptStatus
  events: AuthEvent[]
  prompt?: Omit<PendingPrompt, 'resolve'>
  pending?: PendingPrompt
  error?: string
  controller: AbortController
  expiresAt: number
  cleanup: ReturnType<typeof setTimeout>
}

const ATTEMPT_TTL_MS = 15 * 60 * 1000
const FINISHED_RETENTION_MS = 60 * 1000
const MAX_ATTEMPTS = 8
const MAX_EVENTS = 100
const MAX_ANSWER_LENGTH = 16 * 1024
const attempts = new Map<string, Attempt>()

function object(value: unknown): Record<string, unknown> | undefined {
  return value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : undefined
}

function publicAttempt(attempt: Attempt): Record<string, unknown> {
  return {
    status: attempt.status,
    events: attempt.events,
    ...(attempt.prompt ? { prompt: attempt.prompt } : {}),
    ...(attempt.error ? { error: attempt.error } : {}),
  }
}

function runtime(signal?: AbortSignal): Promise<ModelRuntime> {
  return ModelRuntime.create({
    authPath: join(getAgentDir(), 'auth.json'),
    allowModelNetwork: false,
    refreshOnCreate: false,
    signal,
  })
}

function stableDeviceId(): string {
  const settings = object(readJson(join(getAgentDir(), 'settings.json')))
  if (typeof settings?.deviceId === 'string' && settings.deviceId.trim()) return settings.deviceId.trim()
  const path = join(getAgentDir(), 'dashboard-device-id')
  if (existsSync(path)) {
    const saved = readFileSync(path, 'utf8').trim()
    if (saved) return saved
  }
  mkdirSync(getAgentDir(), { recursive: true, mode: 0o700 })
  const value = randomUUID()
  try {
    writeFileSync(path, `${value}\n`, { encoding: 'utf8', mode: 0o600, flag: 'wx' })
    return value
  } catch (error) {
    if (object(error)?.code !== 'EEXIST') throw error
    return readFileSync(path, 'utf8').trim()
  }
}

function readJson(path: string): unknown {
  try {
    return JSON.parse(readFileSync(path, 'utf8'))
  } catch {
    return undefined
  }
}

function scheduleCleanup(id: string, attempt: Attempt, delay: number): void {
  clearTimeout(attempt.cleanup)
  attempt.expiresAt = Date.now() + delay
  attempt.cleanup = setTimeout(() => {
    if (attempts.get(id) === attempt) attempts.delete(id)
  }, delay)
  attempt.cleanup.unref()
}

function discardAttempt(id: string, attempt: Attempt): void {
  if (attempts.get(id) !== attempt) return
  attempt.controller.abort()
  attempts.delete(id)
  clearTimeout(attempt.cleanup)
}

function makeRoom(): void {
  if (attempts.size < MAX_ATTEMPTS) return
  const oldestFinished = [...attempts].find(([, attempt]) => attempt.status !== 'working' && attempt.status !== 'needs_code')
  const oldest = oldestFinished ?? attempts.entries().next().value
  if (oldest) discardAttempt(oldest[0], oldest[1])
}

function settle(attempt: Attempt, status: AttemptStatus, error?: string): void {
  if (attempt.status === 'done' || attempt.status === 'failed' || attempt.status === 'cancelled') return
  attempt.status = status
  attempt.prompt = undefined
  attempt.pending = undefined
  attempt.error = error
}

function interactionFor(id: string, attempt: Attempt): AuthInteraction {
  return {
    signal: attempt.controller.signal,
    async prompt(prompt: AuthPrompt): Promise<string> {
      if (prompt.type === 'select') {
        if (!prompt.options.some(option => option.id === attempt.method)) throw new Error('Unsupported login method')
        return attempt.method
      }
      if (prompt.type !== 'manual_code') throw new Error('Unsupported login prompt')
      if (attempt.controller.signal.aborted) throw new Error('Login cancelled')
      const pendingId = randomUUID()
      const signal = prompt.signal ? AbortSignal.any([attempt.controller.signal, prompt.signal]) : attempt.controller.signal
      return new Promise<string>((resolve, reject) => {
        const abort = () => {
          if (attempt.pending?.id === pendingId) {
            attempt.pending = undefined
            attempt.prompt = undefined
            if (attempt.status === 'needs_code') attempt.status = 'working'
          }
          reject(new Error('Login cancelled'))
        }
        const finish = (value: string) => {
          signal.removeEventListener('abort', abort)
          resolve(value)
        }
        attempt.pending = { id: pendingId, message: prompt.message, ...(prompt.placeholder !== undefined ? { placeholder: prompt.placeholder } : {}), resolve: finish }
        attempt.prompt = { id: pendingId, message: prompt.message, ...(prompt.placeholder !== undefined ? { placeholder: prompt.placeholder } : {}) }
        attempt.status = 'needs_code'
        signal.addEventListener('abort', abort, { once: true })
        if (signal.aborted) abort()
      })
    },
    notify(event: AuthEvent): void {
      if (attempt.status === 'cancelled' || attempt.status === 'failed' || attempt.status === 'done') return
      attempt.events.push(event)
      if (attempt.events.length > MAX_EVENTS) attempt.events.splice(0, attempt.events.length - MAX_EVENTS)
    },
  }
}

async function runLogin(id: string, attempt: Attempt): Promise<void> {
  try {
    const modelRuntime = await runtime(attempt.controller.signal)
    await modelRuntime.login('openai-codex', 'oauth', interactionFor(id, attempt), { getDeviceId: stableDeviceId })
    if (attempt.controller.signal.aborted) {
      settle(attempt, attempt.status === 'cancelled' ? 'cancelled' : 'failed', attempt.status === 'cancelled' ? undefined : 'Login timed out')
    } else {
      settle(attempt, 'done')
    }
  } catch {
    settle(attempt, attempt.controller.signal.aborted && attempt.status === 'cancelled' ? 'cancelled' : 'failed',
      attempt.controller.signal.aborted && attempt.status === 'cancelled' ? undefined : 'OpenAI Codex login failed')
  } finally {
    const current = attempts.get(id)
    if (current === attempt) scheduleCleanup(id, attempt, Math.max(0, attempt.expiresAt - Date.now()))
  }
}

function readStatus(): { signedIn: boolean; accountId?: string } {
  const credential = object(object(readJson(join(getAgentDir(), 'auth.json')))?.['openai-codex'])
  if (!credential || credential.type !== 'oauth') return { signedIn: false }
  return {
    signedIn: true,
    ...(typeof credential.accountId === 'string' && credential.accountId ? { accountId: credential.accountId } : {}),
  }
}

export function registerCodexAuthRoutes({ app, auth }: CodexAuthRouteOptions): void {
  app.use('/api/codex-auth', requireBrowserAuth(auth), (_req, res, next) => {
    res.setHeader('Cache-Control', 'no-store')
    next()
  })

  app.post('/api/codex-auth/attempts', (req: Request, res: Response) => {
    const method = object(req.body)?.method
    if (method !== 'device_code' && method !== 'browser') {
      res.status(400).json({ error: 'method must be device_code or browser' })
      return
    }
    makeRoom()
    const id = randomUUID()
    const controller = new AbortController()
    const attempt: Attempt = {
      method,
      status: 'working',
      events: [],
      controller,
      expiresAt: Date.now() + ATTEMPT_TTL_MS,
      cleanup: setTimeout(() => {
        if (attempts.get(id) !== attempt) return
        settle(attempt, 'failed', 'OpenAI Codex login timed out')
        controller.abort()
        scheduleCleanup(id, attempt, FINISHED_RETENTION_MS)
      }, ATTEMPT_TTL_MS),
    }
    attempt.cleanup.unref()
    attempts.set(id, attempt)
    req.once('aborted', () => discardAttempt(id, attempt))
    res.once('close', () => {
      if (!res.writableEnded) discardAttempt(id, attempt)
    })
    void runLogin(id, attempt)
    res.status(202).json({ attempt: id, method })
  })

  app.get('/api/codex-auth/attempts/:id', (req: Request, res: Response) => {
    const attempt = attempts.get(String(req.params.id))
    if (!attempt) {
      res.status(404).json({ error: 'Attempt not found' })
      return
    }
    res.json(publicAttempt(attempt))
  })

  app.post('/api/codex-auth/attempts/:id/answer', (req: Request, res: Response) => {
    const attempt = attempts.get(String(req.params.id))
    if (!attempt) {
      res.status(404).json({ error: 'Attempt not found' })
      return
    }
    const value = object(req.body)?.value
    if (typeof value !== 'string' || !value.trim() || value.length > MAX_ANSWER_LENGTH) {
      res.status(400).json({ error: 'A non-empty value is required' })
      return
    }
    const pending = attempt.pending
    if (!pending || attempt.status !== 'needs_code') {
      res.status(409).json({ error: 'No manual code prompt is pending' })
      return
    }
    attempt.pending = undefined
    attempt.prompt = undefined
    attempt.status = 'working'
    pending.resolve(value.trim())
    res.json({ status: attempt.status })
  })

  app.post('/api/codex-auth/attempts/:id/cancel', (req: Request, res: Response) => {
    const id = String(req.params.id)
    const attempt = attempts.get(id)
    if (!attempt) {
      res.status(404).json({ error: 'Attempt not found' })
      return
    }
    if (attempt.status !== 'done' && attempt.status !== 'failed' && attempt.status !== 'cancelled') {
      settle(attempt, 'cancelled')
      attempt.controller.abort()
      scheduleCleanup(id, attempt, FINISHED_RETENTION_MS)
    }
    res.json({ status: attempt.status })
  })

  app.get('/api/codex-auth/status', (_req: Request, res: Response) => {
    res.json(readStatus())
  })

  app.delete('/api/codex-auth', async (req: Request, res: Response) => {
    const controller = new AbortController()
    req.once('aborted', () => controller.abort())
    res.once('close', () => {
      if (!res.writableEnded) controller.abort()
    })
    try {
      const modelRuntime = await runtime(controller.signal)
      await modelRuntime.logout('openai-codex', { signal: controller.signal })
      res.json({ signedIn: false })
    } catch {
      res.status(500).json({ error: 'OpenAI Codex logout failed' })
    }
  })
}
