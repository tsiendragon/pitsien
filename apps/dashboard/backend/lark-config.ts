/**
 * Lark channel settings file — one reader/writer for backend + gateway.
 *
 * `channels/lark` reads the same file, so accounts configured in the dashboard
 * take effect without extra plumbing. In "B" mode exactly one account is active
 * at a time (`activeId`), and `enabled` is the dashboard's on/off switch for the
 * gateway process itself (absent = enabled, so older files keep working).
 *
 * appSecret never leaves the machine: reads are masked, and writing a masked
 * value back keeps the stored secret.
 */
import { mkdirSync, readFileSync, renameSync, writeFileSync } from 'fs'
import os from 'os'
import { dirname, join } from 'path'

export const LARK_CONFIG_PATH = join(os.homedir(), '.pi', 'agent', 'run', 'pi-dashboard', 'lark-accounts.json')
export const MASK_PREFIX = '••••'

export interface StoredAccount {
  id: string
  name: string
  appId: string
  appSecret: string
  /** 'feishu' (open.feishu.cn) or 'lark' (open.larksuite.com). Long-connection is domain-isolated. */
  domain?: 'feishu' | 'lark'
  createdAt: string
}

export interface StoredConfig {
  version: 1
  activeId: string | null
  accounts: StoredAccount[]
  /** Users allowed to drive the gateway. Empty / absent = unrestricted. */
  allowedUserIds?: string[]
  /** Gateway on/off switch from the dashboard. Absent = enabled. */
  enabled?: boolean
}

export function readLarkConfig(): StoredConfig {
  try {
    const parsed = JSON.parse(readFileSync(LARK_CONFIG_PATH, 'utf8')) as StoredConfig
    if (parsed?.version === 1 && Array.isArray(parsed.accounts)) {
      return {
        version: 1,
        activeId: parsed.activeId ?? null,
        accounts: parsed.accounts,
        allowedUserIds: Array.isArray(parsed.allowedUserIds) ? parsed.allowedUserIds : [],
        ...(parsed.enabled !== undefined ? { enabled: parsed.enabled !== false } : {}),
      }
    }
  } catch {
    /* missing or invalid -> empty */
  }
  return { version: 1, activeId: null, accounts: [], allowedUserIds: [] }
}

export function writeLarkConfig(config: StoredConfig): void {
  mkdirSync(dirname(LARK_CONFIG_PATH), { recursive: true })
  const tmp = `${LARK_CONFIG_PATH}.tmp`
  writeFileSync(tmp, `${JSON.stringify(config, null, 2)}\n`, { mode: 0o600 })
  renameSync(tmp, LARK_CONFIG_PATH)
}

/** The switch, as the gateway should read it (absent means on). */
export function larkEnabled(config: StoredConfig = readLarkConfig()): boolean {
  return config.enabled !== false
}

/** A configured account the gateway can actually connect with. */
export function activeLarkAccount(config: StoredConfig = readLarkConfig()): StoredAccount | undefined {
  return config.accounts.find(account => account.id === config.activeId)
}

export function maskSecret(secret: string): string {
  if (!secret) return ''
  return secret.length <= 4 ? MASK_PREFIX : `${MASK_PREFIX}${secret.slice(-4)}`
}

export function publicLarkAccount(account: StoredAccount) {
  return {
    id: account.id,
    name: account.name,
    appId: account.appId,
    domain: account.domain || 'feishu',
    appSecretMasked: maskSecret(account.appSecret),
    createdAt: account.createdAt,
  }
}