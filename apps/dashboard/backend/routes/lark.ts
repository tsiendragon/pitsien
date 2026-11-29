/**
 * Lark channel account settings + gateway process switch.
 *
 * The `channels/lark` gateway reads the same settings file (see lark-config.ts),
 * so accounts configured here take effect without any extra plumbing: switching
 * the active account is hot-reloaded, and `enabled` decides whether the gateway
 * process should be running at all.
 *
 * appSecret is never returned to the browser: reads are masked, and writing a
 * masked value keeps the stored secret.
 */
import { randomUUID } from 'crypto'
import type { Express, Request, Response } from 'express'
import {
  MASK_PREFIX,
  activeLarkAccount,
  larkEnabled,
  publicLarkAccount,
  readLarkConfig,
  writeLarkConfig,
} from '../lark-config.js'
import { larkGatewayStatus, startLarkGateway, stopLarkGateway } from '../lark-gateway.js'

export function registerLarkRoutes(app: Express): void {
  app.get('/api/lark/accounts', (_req: Request, res: Response) => {
    const config = readLarkConfig()
    res.json({
      activeId: config.activeId,
      accounts: config.accounts.map(publicLarkAccount),
      allowedUserIds: config.allowedUserIds ?? [],
      enabled: larkEnabled(config),
    })
  })

  /** Whether the gateway process is running, next to the switch that asks for it. */
  app.get('/api/lark/status', (_req: Request, res: Response) => {
    res.json({ ...larkGatewayStatus(), enabled: larkEnabled() })
  })

  /**
   * Flip the gateway on/off. This is the switch the dashboard shows: it starts or
   * stops the background process right away (no dashboard restart), and writes
   * `enabled` so run.sh / the watchdog honour it on the next boot.
   */
  app.put('/api/lark/enabled', async (req: Request, res: Response) => {
    const body = (req.body || {}) as { enabled?: unknown }
    if (typeof body.enabled !== 'boolean') return res.status(400).json({ error: 'enabled_required' })
    const wanted = body.enabled

    const config = readLarkConfig()
    config.enabled = wanted
    writeLarkConfig(config)

    if (!wanted) {
      const result = await stopLarkGateway()
      return res.json({ ok: result.ok, enabled: false, running: result.running, pid: result.pid, ...(result.error ? { error: result.error } : {}) })
    }

    // "On" without credentials would only fall back to the stdio dev transport.
    const account = activeLarkAccount(config)
    if (!account?.appId || !account.appSecret) {
      return res
        .status(400)
        .json({ ok: false, enabled: true, running: larkGatewayStatus().running, pid: null, error: 'no_active_account' })
    }

    const result = await startLarkGateway()
    return res.json({ ok: result.ok, enabled: true, running: result.running, pid: result.pid, ...(result.error ? { error: result.error } : {}) })
  })

  /** Set the allow-list of users permitted to drive the gateway (empty = unrestricted). */
  app.put('/api/lark/allowed-users', (req: Request, res: Response) => {
    const raw = (req.body || {}).allowedUserIds
    const list = (Array.isArray(raw) ? raw : typeof raw === 'string' ? raw.split(/[\s,]+/) : [])
      .map(value => String(value).trim())
      .filter(Boolean)
    const allowedUserIds = [...new Set(list)]
    const config = readLarkConfig()
    config.allowedUserIds = allowedUserIds
    writeLarkConfig(config)
    res.json({ ok: true, allowedUserIds })
  })

  app.put('/api/lark/accounts', (req: Request, res: Response) => {
    const body = req.body || {}
    const name = typeof body.name === 'string' ? body.name.trim() : ''
    const appId = typeof body.appId === 'string' ? body.appId.trim() : ''
    if (!appId) return res.status(400).json({ error: 'appId_required' })

    const config = readLarkConfig()
    const id = typeof body.id === 'string' && body.id ? body.id : randomUUID()
    const existing = config.accounts.find(account => account.id === id)

    const incomingSecret = typeof body.appSecret === 'string' ? body.appSecret : ''
    const keepExistingSecret = incomingSecret === '' || incomingSecret.startsWith(MASK_PREFIX)
    const appSecret = keepExistingSecret ? existing?.appSecret ?? '' : incomingSecret
    if (!appSecret) return res.status(400).json({ error: 'appSecret_required' })
    const domain: 'feishu' | 'lark' = body.domain === 'lark' ? 'lark' : 'feishu'

    if (existing) {
      existing.name = name || existing.name
      existing.appId = appId
      existing.domain = domain
      existing.appSecret = appSecret
    } else {
      config.accounts.push({ id, name: name || appId, appId, domain, appSecret, createdAt: new Date().toISOString() })
    }
    if (!config.activeId) config.activeId = id
    writeLarkConfig(config)
    res.json({ ok: true, id, activeId: config.activeId })
  })

  app.delete('/api/lark/accounts/:id', (req: Request, res: Response) => {
    const config = readLarkConfig()
    const before = config.accounts.length
    config.accounts = config.accounts.filter(account => account.id !== req.params.id)
    if (config.accounts.length === before) return res.status(404).json({ error: 'not_found' })
    if (config.activeId === req.params.id) config.activeId = config.accounts[0]?.id ?? null
    writeLarkConfig(config)
    res.json({ ok: true, activeId: config.activeId })
  })

  /** Switch which account the gateway uses (B mode). */
  app.post('/api/lark/accounts/:id/activate', (req: Request, res: Response) => {
    const config = readLarkConfig()
    const account = config.accounts.find(candidate => candidate.id === req.params.id)
    if (!account) return res.status(404).json({ error: 'not_found' })
    config.activeId = account.id
    writeLarkConfig(config)
    res.json({ ok: true, activeId: config.activeId })
  })

  /** Verify credentials by requesting a tenant access token from Lark. */
  app.post('/api/lark/accounts/:id/verify', async (req: Request, res: Response) => {
    const config = readLarkConfig()
    const account = config.accounts.find(candidate => candidate.id === req.params.id)
    if (!account) return res.status(404).json({ error: 'not_found' })
    try {
      const endpoint =
        account.domain === 'lark'
          ? 'https://open.larksuite.com/open-apis/auth/v3/tenant_access_token/internal'
          : 'https://open.feishu.cn/open-apis/auth/v3/tenant_access_token/internal'
      const response = await fetch(endpoint, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ app_id: account.appId, app_secret: account.appSecret }),
      })
      const data = (await response.json()) as { code?: number; msg?: string }
      if (data.code === 0) return res.json({ ok: true })
      return res.status(400).json({ ok: false, error: data.msg || `code_${data.code}` })
    } catch (error) {
      return res.status(500).json({ ok: false, error: error instanceof Error ? error.message : String(error) })
    }
  })
}