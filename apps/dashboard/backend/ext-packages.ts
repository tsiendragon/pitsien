/**
 * Package install / remove / update — one implementation for every caller.
 *
 * The old `/api/pi/packages/*` routes ran `execSync("pi install " + JSON.stringify(source))`, which
 * was unauthenticated, shell-interpolated, unbacked and unlogged. Everything now goes through here:
 *   - the `pi` child runs with **no shell** (the service spawns the argv it was given), so a crafted
 *     source cannot inject commands;
 *   - legacy children run inside the config-sync lock, between a backup and a fingerprint capture;
 *   - unified children write `pi.settings` through Pi's own atomic section lock. The Dashboard releases
 *     that same lock before spawning them, so the child can acquire it without deadlocking;
 *   - an audit record (`ext-audit.ts`) keeps the backup path for rollback.
 *
 * The service does not pretend the two files commit atomically: `pi` writes `settings.json` itself,
 * so the honest report is "these files have these new fingerprints, this backup is from before".
 */
import { appendAuditRecord, type ExtAuditAction, type ExtAuditRecord } from './ext-audit.js'
import type { SettingsStore } from './settings-store.js'
import { installPackage, ConfigSyncError, runPiCommand, type PiRunResult, type PiRunSpec } from './config-sync.js'
import {
  fingerprint,
  hasUnifiedConfig,
  isDefaultPiAgentDir,
  prepareUnifiedPackageOperation,
  queueUnifiedWrite,
  unifiedConfigPath,
} from './unified-config.js'

export type PackageAction = 'install' | 'remove' | 'update'

export interface PackageOperationInput {
  action: PackageAction
  source: string
  store: SettingsStore
  /** Resolved pi executable (never a shell string). */
  piBin: string
  actor?: string | null
  cwd?: string
  timeoutMs?: number
  /** Optional fingerprint of the active unified configuration from an earlier read. */
  expectedFingerprint?: string | null
  /** Test seam matching installPackage; production uses the no-shell Pi subprocess runner. */
  run?: (spec: PiRunSpec) => Promise<PiRunResult>
}
export interface PackageOperationResult {
  ok: boolean
  action: PackageAction
  source: string
  output: string
  error?: string
  /** `conflict` / `locked` / `operation-failed`: the class the UI branches on. */
  code?: string
  before: string[]
  after: string[]
  backupPath: string | null
  /** Files the child actually rewrote, as reported by the service (`settings`, `extensionConfig`). */
  changed?: string[]
  audit: ExtAuditRecord
}

const DEFAULT_TIMEOUT_MS = 120_000

function entryList(settings: Record<string, unknown>): string[] {
  const extensions = settings['extensions']
  const packages = settings['packages']
  const extensionList = Array.isArray(extensions) ? extensions.filter((item): item is string => typeof item === 'string') : []
  
  const packageList = Array.isArray(packages)
    ? packages
        .map((item) =>
          typeof item === 'string'
            ? item
            : item && typeof item === 'object' && typeof (item as { source?: unknown }).source === 'string'
              ? (item as { source: string }).source
              : null,
        )
        .filter((item): item is string => item !== null)
    : []
  return [...packageList.map((source) => `package:${source}`), ...extensionList]
}

/** `pi update self` / `pi update pi` would try to replace the running (patched) pi — refuse. */
export function validatePackageSource(action: PackageAction, source: string): string | null {
  if (!source.trim()) return 'source is required'
  if (/\s/.test(source.trim())) return 'source must not contain whitespace'
  if (action !== 'update') return null
  const normalized = source.trim()
  if (normalized === 'self' || normalized === 'pi') return `refusing to run "pi update ${normalized}" (that would replace the pi binary itself)`
  return null
}

export async function runPackageOperation(input: PackageOperationInput): Promise<PackageOperationResult> {
  const { action, source, store, piBin } = input
  const invalid = validatePackageSource(action, source)
  const before = entryList(store.read())

  const finish = (
    ok: boolean,
    output: string,
    error: string | undefined,
    backupPath: string | null,
    after: string[],
    extra: { code?: string; changed?: string[] } = {},
  ): PackageOperationResult => {
    const audit = appendAuditRecord(store.agentDir, {
      action: action as ExtAuditAction,
      target: source,
      actor: input.actor ?? null,
      ok,
      backupPath,
      before,
      after,
      output,
      ...(error === undefined ? {} : { error }),
    })
    return {
      ok,
      action,
      source,
      output,
      ...(error === undefined ? {} : { error }),
      ...(extra.code === undefined ? {} : { code: extra.code }),
      before,
      after,
      backupPath,
      ...(extra.changed === undefined ? {} : { changed: extra.changed }),
      audit,
    }
  }

  if (invalid) return finish(false, '', invalid, null, before, { code: 'invalid-request' })

  // The service owns the lock, the backup and the child; a failure here already kept the backup, so
  // the caller can see what a half-finished command did.
  let outcome: { stdout: string, stderr: string, changed: string[], backupPath: string }
  try {
    if (isDefaultPiAgentDir(store.agentDir) && hasUnifiedConfig()) {
      outcome = await runUnifiedPackageOperation(input)
    } else {
      const legacy = await installPackage({
        agentDir: store.agentDir,
        action,
        source,
        command: piBin,
        childTimeoutMs: input.timeoutMs ?? DEFAULT_TIMEOUT_MS,
        ...(input.run === undefined ? {} : { run: input.run }),
      })
      outcome = { ...legacy, backupPath: legacy.backup.settingsPath }
    }
  } catch (error) {
    const errorCode = typeof error === 'object' && error !== null && 'code' in error && typeof error.code === 'string'
      ? error.code
      : undefined
    const code = errorCode ?? 'operation-failed'
    const details = error instanceof ConfigSyncError ? error.details : {}
    const backupPath = typeof details['backup'] === 'object' && details['backup'] !== null
      ? String((details['backup'] as { settingsPath?: unknown }).settingsPath ?? '') || null
      : null
    const changed = Array.isArray(details['changed']) ? (details['changed'] as string[]) : undefined
    const output = typeof details['stderr'] === 'string' ? details['stderr'] : ''
    const message = error instanceof Error ? error.message : String(error)
    return finish(false, output, message, backupPath, entryList(store.read()), {
      code,
      ...(changed === undefined ? {} : { changed }),
    })
  }

  const output = [outcome.stdout, outcome.stderr].filter((part) => part.length > 0).join('\n')
  return finish(true, output, undefined, outcome.backupPath, entryList(store.read()), {
    changed: outcome.changed,
  })
}

/** Backup under the unified lock, release it, then let Pi acquire that lock for its atomic write. */
async function runUnifiedPackageOperation(
  input: PackageOperationInput,
): Promise<{ stdout: string, stderr: string, changed: string[], backupPath: string }> {
  const { action, source, store, piBin } = input
  return queueUnifiedWrite(async () => {
    const configPath = unifiedConfigPath()
    const prepared = await prepareUnifiedPackageOperation(store.agentDir, input.expectedFingerprint)
    const run = input.run ?? runPiCommand
    const child = await run({
      command: piBin,
      args: [action, source],
      env: { ...process.env, PI_CODING_AGENT_DIR: store.agentDir, PITSIEN_CONFIG_FILE: configPath },
      cwd: input.cwd ?? store.agentDir,
      timeoutMs: input.timeoutMs ?? DEFAULT_TIMEOUT_MS,
    })
    const changed = fingerprint(configPath) === prepared.fingerprint ? [] : ['settings']
    if (child.code !== 0) {
      throw new ConfigSyncError('operation-failed', `pi ${action} ${source} failed with code ${String(child.code)}: ${child.stderr.trim()}`, {
        backup: { settingsPath: prepared.backupPath },
        changed,
        stderr: child.stderr.trim(),
      })
    }
    return { ...child, changed, backupPath: prepared.backupPath }
  })
}