/**
 * Serialized writer for the pi agent directory's `settings.json`.
 *
 * Why a single module: `settings.json` has more than one writer — the full-document
 * `PUT /api/pi/settings`, the Extensions page's enable/disable and reorder, `pi install`, and the
 * config-sync CLI in another process. Two of them reading and rewriting the whole document
 * concurrently lose each other's changes. So the sequence is not implemented here: it comes from the
 * config-sync service (`extensions/scripts/config-sync/service.mjs`), which takes a cross-process
 * lock file, fingerprints both documents, refuses a stale `expectedFingerprint` with `conflict`,
 * copies the current file to `<agent dir>/backups/settings-<stamp>.json`, writes through a temp file
 * plus `rename`, and re-checks the fingerprint immediately before the rename. That is the same
 * sequence the CLI runs, which is the point — one implementation, two entry points.
 *
 * This class keeps the shape its callers already use (`mutate(settings, save)`, `read()`,
 * `snapshot()`, `backupsDir`) so the routes did not have to change; only the writer did.
 */
import { readFileSync } from 'fs'
import { join } from 'path'
import os from 'os'
import { backupSettings, mutateSettings } from './config-sync.js'
import {
  backupUnifiedPiSettings,
  mutateUnifiedPiSettings,
  fingerprint,
  hasUnifiedConfig,
  isDefaultPiAgentDir,
  queueUnifiedWrite,
  readUnifiedSection,
  unifiedConfigPath,
} from './unified-config.js'

export interface SettingsMutationResult<T> {
  result: T
  /** Backup written before the mutation; null when nothing changed (no write happened). */
  backupPath: string | null
  changed: boolean
  before: Record<string, unknown>
  after: Record<string, unknown>
  /** Fingerprint of the file as written; the next caller should pass it back as `expectedFingerprint`. */
  fingerprint: string | null
}

export interface SettingsMutateOptions {
  /**
   * Fingerprint of `settings.json` from an earlier read. When it no longer matches, the write is
   * refused with `conflict` and nothing changes — the Extensions page passes the one it rendered.
   */
  expectedFingerprint?: string | null
  /** Audit label recorded in the lock file (`toggle`, `order`, `settings-put`, ...). */
  operation?: string
  /**
   * Treat a malformed document as empty instead of failing, and rewrite it.
   *
   * Only the whole-document `PUT /api/pi/settings` sets this: the user is replacing the file anyway,
   * and the malformed bytes still land in the backup. Toggles and reorders keep failing loudly.
   */
  allowMalformedSettings?: boolean
}

export class SettingsStore {
  /**
   * `resolveAgentDir` is called per operation (not captured) so a later `PI_CODING_AGENT_DIR`
   * injection still applies.
   */
  constructor(private readonly resolveAgentDir: () => string) {}

  get agentDir(): string {
    return this.resolveAgentDir()
  }

  get settingsPath(): string {
    return this.usesUnifiedConfig ? unifiedConfigPath() : join(this.agentDir, 'settings.json')
  }

  private get usesUnifiedConfig(): boolean {
    return isDefaultPiAgentDir(this.agentDir) && hasUnifiedConfig()
  }

  /** Backups directory, as the rollback route validates paths against. */
  get backupsDir(): string {
    return join(this.agentDir, 'backups')
  }

  /** Current settings (empty object when the file is missing or malformed, never throws). */
  read(): Record<string, unknown> {
    if (this.usesUnifiedConfig) {
      try { return readUnifiedSection('pi') ?? {} } catch { return {} }
    }
    try {
      const parsed: unknown = JSON.parse(readFileSync(this.settingsPath, 'utf-8'))
      return parsed !== null && typeof parsed === 'object' && !Array.isArray(parsed) ? (parsed as Record<string, unknown>) : {}
    } catch {
      return {}
    }
  }

  /**
   * Copy the current documents into `backups/` without modifying them. Returns the settings backup path.
   *
   * Uses the service's own backup step (under the lock), so a snapshot has exactly the shape and name
   * the rollback route accepts and cannot race a writer that is mid-operation.
   */
  async snapshot(): Promise<string> {
    if (this.usesUnifiedConfig) return queueUnifiedWrite(async () => backupUnifiedPiSettings(this.agentDir))
    const backup = await backupSettings({ agentDir: this.agentDir, operation: 'snapshot' })
    return backup.settingsPath
  }

  /**
   * Run `mutator` against the current settings with the cross-process lock held.
   *
   * Returning `undefined` from the mutator means "no change" and skips the write entirely (no backup).
   * The mutator runs *inside* the lock, so what it read is still what the write replaces.
   */
  async mutate<T>(
    mutator: (settings: Record<string, unknown>, save: (next: Record<string, unknown>) => void) => T | undefined,
    options: SettingsMutateOptions = {},
  ): Promise<SettingsMutationResult<T | undefined>> {
    let result: T | undefined
    let before: Record<string, unknown> = {}
    let next: Record<string, unknown> | null = null

    if (this.usesUnifiedConfig) {
      return queueUnifiedWrite(async () => {
        const outcome = await mutateUnifiedPiSettings(this.agentDir, options.expectedFingerprint, current => {
          before = current
          result = mutator(current, updated => { next = updated })
          return next ?? undefined
        })
        return { result, ...outcome }
      })
    }

    const outcome = await mutateSettings({
      agentDir: this.agentDir,
      ...(options.expectedFingerprint === undefined ? {} : { expectedFingerprint: options.expectedFingerprint }),
      ...(options.operation === undefined ? {} : { operation: options.operation }),
      ...(options.allowMalformedSettings === undefined ? {} : { allowMalformedSettings: options.allowMalformedSettings }),
      mutate: (settings) => {
        before = settings
        result = mutator(settings, (updated) => {
          next = updated
        })
        return next ?? undefined
      },
    })

    return {
      result,
      backupPath: outcome.backup?.settingsPath ?? null,
      changed: outcome.changed,
      before,
      after: outcome.settings,
      fingerprint: outcome.fingerprint,
    }
  }
}

/** The agent directory Pi itself uses. */
export function defaultAgentDir(): string {
  return process.env['PI_CODING_AGENT_DIR'] ?? join(os.homedir(), '.pi', 'agent')
}

/**
 * Process-wide store: every writer of `settings.json` must share this instance for the serialization
 * to mean anything (`PUT /api/pi/settings`, extension toggle/order, future writers).
 */
export const settingsStore = new SettingsStore(defaultAgentDir)