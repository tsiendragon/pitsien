import express, { type Express } from 'express'
import { createServer } from 'http'
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'fs'
import { tmpdir } from 'os'
import { join } from 'path'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { AuthInteraction, AuthPrompt } from '@earendil-works/pi-ai'
import { registerCodexAuthRoutes } from '../routes/codex-auth.js'

type LoginCall = {
  interaction: AuthInteraction
  options: { getDeviceId?: () => string }
  finish: (error?: Error) => void
}
type MockState = {
  calls: LoginCall[]
  loginDelay: number
  createOptions: Array<Record<string, unknown>>
  logout: ReturnType<typeof vi.fn>
}

const mock = vi.hoisted((): MockState => ({ calls: [], loginDelay: 0, createOptions: [], logout: vi.fn() }))
vi.mock('@earendil-works/pi-coding-agent', () => ({
  getAgentDir: () => process.env.PI_CODING_AGENT_DIR!,
  ModelRuntime: {
    create: async (options: Record<string, unknown>) => {
      mock.createOptions.push(options)
      return {
      login: async (_provider: string, _type: string, interaction: AuthInteraction, options: LoginCall['options']) => {
        const signal = interaction.signal
        if (signal?.aborted) throw new Error('Login cancelled')
        await new Promise<void>((resolve, reject) => {
          const timer = setTimeout(resolve, mock.loginDelay)
          signal?.addEventListener('abort', () => { clearTimeout(timer); reject(new Error('Login cancelled')) }, { once: true })
        })
        return new Promise<{ type: 'oauth'; access: string; refresh: string; expires: number }>((resolve, reject) => {
          const call: LoginCall = { interaction, options, finish: error => {
            if (error) reject(error)
            else resolve({ type: 'oauth', access: 'secret-access', refresh: 'secret-refresh', expires: Date.now() + 1000 })
          } }
          signal?.addEventListener('abort', () => reject(new Error('Login cancelled')), { once: true })
          mock.calls.push(call)
        })
      },
      logout: mock.logout,
      }
    },
  },
}))

describe('Codex auth routes', () => {
  let dir: string
  let server: ReturnType<typeof createServer>
  let base: string
  let identity = true
  let originAllowed = true
  let app: Express

  beforeEach(async () => {
    dir = mkdtempSync(join(tmpdir(), 'pi-codex-auth-'))
    process.env.PI_CODING_AGENT_DIR = dir
    mock.calls = []
    mock.loginDelay = 0
    mock.createOptions = []
    mock.logout = vi.fn(async () => {})
    identity = true
    originAllowed = true
    app = express()
    app.use(express.json())
    const auth = {
      isOriginAllowed: () => originAllowed,
      getIdentity: () => identity ? { browserClientId: 'test-client' } : undefined,
    }
    registerCodexAuthRoutes({ app, auth: auth as never })
    await new Promise<void>(resolve => { server = createServer(app); server.listen(0, '127.0.0.1', resolve) })
    const address = server.address()
    if (!address || typeof address === 'string') throw new Error('no address')
    base = `http://127.0.0.1:${address.port}`
  })

  afterEach(async () => {
    await new Promise<void>(resolve => server.close(() => resolve()))
    delete process.env.PI_CODING_AGENT_DIR
    rmSync(dir, { recursive: true, force: true })
  })

  async function start(method: 'device_code' | 'browser' = 'device_code'): Promise<string> {
    const response = await fetch(`${base}/api/codex-auth/attempts`, {
      method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ method }),
    })
    expect(response.status).toBe(202)
    const body = await response.json() as { attempt: string; method: string }
    expect(body.method).toBe(method)
    expect(mock.createOptions[0]).toMatchObject({ authPath: join(dir, 'auth.json'), allowModelNetwork: false, refreshOnCreate: false })
    await vi.waitFor(() => expect(mock.calls.length).toBeGreaterThan(0))
    return body.attempt
  }

  async function getAttempt(id: string): Promise<Record<string, unknown>> {
    const response = await fetch(`${base}/api/codex-auth/attempts/${id}`)
    expect(response.status).toBe(200)
    return response.json() as Promise<Record<string, unknown>>
  }

  function selectPrompt(): AuthPrompt {
    return { type: 'select', message: 'Choose a method', options: [{ id: 'browser', label: 'Browser' }, { id: 'device_code', label: 'Device' }] }
  }

  it('protects all endpoints from unauthenticated and cross-origin writes', async () => {
    identity = false
    for (const path of ['/api/codex-auth/status', '/api/codex-auth/attempts/missing']) {
      const response = await fetch(`${base}${path}`)
      expect(response.status).toBe(401)
    }
    for (const [path, method] of [
      ['/api/codex-auth/attempts', 'POST'],
      ['/api/codex-auth/attempts/missing/answer', 'POST'],
      ['/api/codex-auth/attempts/missing/cancel', 'POST'],
      ['/api/codex-auth', 'DELETE'],
    ] as const) {
      const response = await fetch(`${base}${path}`, { method, headers: { 'content-type': 'application/json' }, body: '{}' })
      expect(response.status).toBe(401)
    }
    originAllowed = false
    identity = true
    const invalid = await fetch(`${base}/api/codex-auth/attempts`, {
      method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ method: 'other' }),
    })
    expect(invalid.status).toBe(403)
    originAllowed = true
    const invalidMethod = await fetch(`${base}/api/codex-auth/attempts`, {
      method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ method: 'other' }),
    })
    expect(invalidMethod.status).toBe(400)
  })

  it('selects device_code, forwards events, finishes, and never exposes credentials', async () => {
    const id = await start()
    const call = mock.calls[0]!
    expect(await call.interaction.prompt(selectPrompt())).toBe('device_code')
    call.interaction.notify({ type: 'device_code', userCode: 'ABCD-1234', verificationUri: 'https://auth.openai.com/codex/device', intervalSeconds: 5 })
    call.interaction.notify({ type: 'progress', message: 'Waiting for authorization' })
    expect(await getAttempt(id)).toEqual({
      status: 'working',
      events: [
        { type: 'device_code', userCode: 'ABCD-1234', verificationUri: 'https://auth.openai.com/codex/device', intervalSeconds: 5 },
        { type: 'progress', message: 'Waiting for authorization' },
      ],
    })
    call.finish()
    await vi.waitFor(async () => expect((await getAttempt(id)).status).toBe('done'))
    expect(JSON.stringify(await getAttempt(id))).not.toMatch(/access|refresh|secret|token/i)
  })

  it('starts browser login, publishes auth_url, and answers manual_code', async () => {
    const id = await start('browser')
    const call = mock.calls[0]!
    expect(await call.interaction.prompt(selectPrompt())).toBe('browser')
    call.interaction.notify({ type: 'auth_url', url: 'https://auth.openai.com/authorize?state=test', instructions: 'Open this URL' })
    const promptPromise = call.interaction.prompt({ type: 'manual_code', message: 'Paste the redirect URL', placeholder: 'http://localhost:1455/...' })
    expect(await getAttempt(id)).toMatchObject({
      status: 'needs_code',
      prompt: { message: 'Paste the redirect URL', placeholder: 'http://localhost:1455/...' },
    })
    const answer = await fetch(`${base}/api/codex-auth/attempts/${id}/answer`, {
      method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ value: '  auth-code#state  ' }),
    })
    expect(answer.status).toBe(200)
    await expect(promptPromise).resolves.toBe('auth-code#state')
    call.finish()
    await vi.waitFor(async () => expect((await getAttempt(id)).status).toBe('done'))
    expect(JSON.stringify(await getAttempt(id))).not.toContain('auth-code')
  })

  it('cancels the provider interaction and exposes only cancelled state', async () => {
    const id = await start()
    const call = mock.calls[0]!
    const response = await fetch(`${base}/api/codex-auth/attempts/${id}/cancel`, { method: 'POST' })
    expect(response.status).toBe(200)
    expect(call.interaction.signal?.aborted).toBe(true)
    expect(await response.json()).toEqual({ status: 'cancelled' })
    expect(await getAttempt(id)).toEqual({ status: 'cancelled', events: [] })
    const repeated = await fetch(`${base}/api/codex-auth/attempts/${id}/cancel`, { method: 'POST' })
    expect(repeated.status).toBe(200)
    expect(await repeated.json()).toEqual({ status: 'cancelled' })
    const answered = await fetch(`${base}/api/codex-auth/attempts/${id}/answer`, {
      method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ value: 'code' }),
    })
    expect(answered.status).toBe(409)
  })

  it('returns the real terminal state when cancel arrives after completion', async () => {
    const id = await start()
    mock.calls[0]!.finish()
    await vi.waitFor(async () => expect((await getAttempt(id)).status).toBe('done'))
    const response = await fetch(`${base}/api/codex-auth/attempts/${id}/cancel`, { method: 'POST' })
    expect(response.status).toBe(200)
    expect(await response.json()).toEqual({ status: 'done' })
    expect((await getAttempt(id)).status).toBe('done')
  })

  it('reports failure without reflecting upstream error or token content', async () => {
    const id = await start()
    mock.calls[0]!.finish(new Error('OAuth rejected secret-access and secret-refresh'))
    await vi.waitFor(async () => expect((await getAttempt(id)).status).toBe('failed'))
    const body = await getAttempt(id)
    expect(body).toMatchObject({ error: 'OpenAI Codex login failed' })
    expect(JSON.stringify(body)).not.toMatch(/secret|access|refresh|token/i)
  })

  it('times out an attempt after fifteen minutes and aborts its login', async () => {
    vi.useFakeTimers()
    try {
      const id = await start()
      const call = mock.calls[0]!
      await vi.advanceTimersByTimeAsync(15 * 60 * 1000)
      expect(call.interaction.signal?.aborted).toBe(true)
      expect(await getAttempt(id)).toMatchObject({ status: 'failed', error: 'OpenAI Codex login timed out' })
      await vi.advanceTimersByTimeAsync(60 * 1000)
      const response = await fetch(`${base}/api/codex-auth/attempts/${id}`)
      expect(response.status).toBe(404)
    } finally {
      vi.useRealTimers()
    }
  })

  it('reads only signed-in metadata and logs out through ModelRuntime', async () => {
    const signedOut = await fetch(`${base}/api/codex-auth/status`)
    expect(await signedOut.json()).toEqual({ signedIn: false })
    writeFileSync(join(dir, 'auth.json'), JSON.stringify({
      'openai-codex': { type: 'oauth', access: 'secret-access', refresh: 'secret-refresh', expires: 123, accountId: 'account-123' },
    }))
    const status = await fetch(`${base}/api/codex-auth/status`)
    expect(await status.json()).toEqual({ signedIn: true, accountId: 'account-123' })
    writeFileSync(join(dir, 'auth.json'), JSON.stringify({
      'openai-codex': { type: 'api-key', access: 'not-an-oauth-credential' },
    }))
    const nonOauth = await fetch(`${base}/api/codex-auth/status`)
    expect(await nonOauth.json()).toEqual({ signedIn: false })
    const logout = await fetch(`${base}/api/codex-auth`, { method: 'DELETE' })
    expect(logout.status).toBe(200)
    expect(await logout.json()).toEqual({ signedIn: false })
    expect(mock.logout).toHaveBeenCalledWith('openai-codex', expect.objectContaining({ signal: expect.any(AbortSignal) }))
  })

  it('persists one stable device id in the isolated agent directory', async () => {
    await start()
    const first = mock.calls[0]!.options.getDeviceId!()
    const firstOnDisk = readFileSync(join(dir, 'dashboard-device-id'), 'utf8').trim()
    mock.calls[0]!.finish()
    await start()
    await vi.waitFor(() => expect(mock.calls.length).toBe(2))
    expect(mock.calls[1]!.options.getDeviceId!()).toBe(first)
    expect(firstOnDisk).toBe(first)
    expect(mock.calls[0]!.options.getDeviceId!()).toBe(first)
  })
})
