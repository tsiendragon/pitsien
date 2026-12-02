/** Shared Pi/Dashboard configuration access. Presence is the opt-in; absence never creates files. */
import { createHash, randomUUID } from 'crypto'
import { existsSync, mkdirSync, readFileSync, renameSync, writeFileSync } from 'fs'
import { dirname, join } from 'path'
import { homedir } from 'os'
import {
  isDefaultPitsienAgentDir,
  readPitsienConfigSection,
  readPitsienConfigSectionSync,
  resolvePitsienConfigPaths,
  updatePitsienConfigSection,
  updatePitsienConfigSectionSync,
} from '../../../packages/coding-agent/src/core/pitsien-config/index.ts'
import { sameJsonValue } from '../../../extensions/scripts/config-sync/index.mjs'

export type ConfigRecord = Record<string, unknown>
export interface DashConfigInput {
  vault?: { path?: string, dirs?: { daily?: string, tasks?: string, meetings?: string, people?: string, recipes?: string } }
  tasks?: unknown
  [key: string]: unknown
}

export function unifiedConfigPath(): string {
  return resolvePitsienConfigPaths().configPath
}

export function hasUnifiedConfig(): boolean {
  return existsSync(unifiedConfigPath())
}

/** Synchronous helpers select the same path on every operation, never at module load. */
export function readUnifiedSection(section: 'pi' | 'dashboard'): ConfigRecord | undefined {
  const settings = readPitsienConfigSectionSync(unifiedConfigPath(), section)?.settings
  return settings === undefined ? undefined : structuredClone(settings)
}

export function writeUnifiedSection(section: 'pi' | 'dashboard', settings: ConfigRecord): void {
  updatePitsienConfigSectionSync(unifiedConfigPath(), section, () => settings)
}

function configError(code: string, message: string): Error & { code: string } {
  const error = new Error(message) as Error & { code: string }
  error.code = code
  return error
}

let writeQueue: Promise<unknown> = Promise.resolve()

/** Serialize async store mutations within Dashboard; the shared lock covers other processes. */
export function queueUnifiedWrite<T>(operation: () => Promise<T>): Promise<T> {
  const result = writeQueue.then(operation, operation)
  writeQueue = result.then(() => undefined, () => undefined)
  return result
}

export async function updateUnifiedSection(
  section: 'pi' | 'dashboard',
  mutate: (current: ConfigRecord | undefined) => ConfigRecord | undefined | Promise<ConfigRecord | undefined>,
): Promise<void> {
  await queueUnifiedWrite(() => updatePitsienConfigSection(section, mutate, { configPath: unifiedConfigPath() }))
}

export async function mutateUnifiedPiSettings(
  agentDir: string,
  expectedFingerprint: string | null | undefined,
  mutate: (current: ConfigRecord) => ConfigRecord | undefined,
): Promise<{ changed: boolean, before: ConfigRecord, after: ConfigRecord, backupPath: string | null, fingerprint: string | null }> {
  const path = unifiedConfigPath()
  assertUnifiedFingerprint(expectedFingerprint, path)
  let before: ConfigRecord = {}
  let after: ConfigRecord = {}
  let backupPath: string | null = null
  await updatePitsienConfigSection('pi', current => {
    assertUnifiedFingerprint(expectedFingerprint, path)
    if (current === undefined) throw configError('invalid-settings', 'Unified Pi settings section is missing')
    before = structuredClone(current)
    after = mutate(structuredClone(current)) ?? current
    if (sameJsonValue(current, after)) return undefined
    backupPath = backupUnifiedPiSettings(agentDir)
    return after
  }, { configPath: path })
  return { changed: backupPath !== null, before, after, backupPath, fingerprint: fingerprint(path) }
}

export async function readUnifiedSectionAsync(section: 'pi' | 'dashboard'): Promise<ConfigRecord | undefined> {
  const settings = (await readPitsienConfigSection(unifiedConfigPath(), section))?.settings
  return settings === undefined ? undefined : structuredClone(settings)
}

export function fingerprint(path: string): string | null {
  try { return createHash('sha256').update(readFileSync(path)).digest('hex') } catch (error) {
    if ((error as NodeJS.ErrnoException).code === 'ENOENT') return null
    throw error
  }
}

/** Refuse an extension-page mutation based on a stale unified file, matching the legacy guard. */
export function assertUnifiedFingerprint(expected: string | null | undefined, path = unifiedConfigPath()): void {
  if (expected === undefined || expected === null) return
  const actual = fingerprint(path)
  if (expected === actual) return
  const error = new Error('unified configuration changed since the caller read it; re-read and retry') as Error & { code: string }
  error.code = 'conflict'
  throw error
}

/** Backups remain plain settings JSON so the existing Dashboard rollback route can restore them. */
export function backupUnifiedPiSettings(agentDir: string, settings = readUnifiedSection('pi')): string {
  const backupsDir = join(agentDir, 'backups')
  mkdirSync(backupsDir, { recursive: true })
  const stamp = new Date().toISOString().replace(/[:.]/g, '-')
  let target = join(backupsDir, `settings-${stamp}.json`)
  for (let counter = 2; existsSync(target); counter += 1) target = join(backupsDir, `settings-${stamp}-${counter}.json`)
  const temporary = `${target}.tmp-${process.pid}-${randomUUID()}`
  writeFileSync(temporary, `${JSON.stringify(settings ?? {}, null, 2)}\n`, { encoding: 'utf8', mode: 0o600 })
  renameSync(temporary, target)
  return target
}

/** Validate and back up unified Pi settings, then release the lock before a package child starts. */
export async function prepareUnifiedPackageOperation(
  agentDir: string,
  expectedFingerprint: string | null | undefined,
): Promise<{ backupPath: string, fingerprint: string | null }> {
  const path = unifiedConfigPath()
  let backupPath: string | null = null
  await updatePitsienConfigSection('pi', current => {
    assertUnifiedFingerprint(expectedFingerprint, path)
    if (current === undefined) throw configError('invalid-settings', 'Unified Pi settings section is missing')
    backupPath = backupUnifiedPiSettings(agentDir, current)
    return undefined
  }, { configPath: path })
  return { backupPath: backupPath!, fingerprint: fingerprint(path) }
}

/** Replace Dashboard's section under its lock, retaining unknown Pi/top-level sections. */
export async function saveUnifiedDashConfig(config: DashConfigInput): Promise<void> {
  await queueUnifiedWrite(() => updatePitsienConfigSection('dashboard', () => config, { configPath: unifiedConfigPath() }))
}

/** Legacy Dashboard write stays intact for installations without the unified file. */
export function writeLegacyJson(path: string, config: ConfigRecord): void {
  mkdirSync(dirname(path), { recursive: true })
  writeFileSync(path, `${JSON.stringify(config, null, 2)}\n`)
}

export function dashConfigPath(): string {
  return join(homedir(), '.pi', 'dashboard.json')
}

export function defaultPiAgentDir(): string {
  return process.env['PI_CODING_AGENT_DIR'] ?? join(homedir(), '.pi', 'agent')
}

export function isDefaultPiAgentDir(agentDir: string): boolean {
  return isDefaultPitsienAgentDir(agentDir)
}

/** Global Pi settings select the unified section only for the default agent and an existing file. */
export function readGlobalPiSettings(agentDir = defaultPiAgentDir()): ConfigRecord | undefined {
  if (isDefaultPiAgentDir(agentDir) && hasUnifiedConfig()) return readUnifiedSection('pi')
  try {
    const parsed: unknown = JSON.parse(readFileSync(join(agentDir, 'settings.json'), 'utf8'))
    return parsed !== null && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed as ConfigRecord : undefined
  } catch {
    return undefined
  }
}

/** The active global Pi preferences path; runtime/package state stays in the agent directory. */
export function globalPiSettingsPath(agentDir = defaultPiAgentDir()): string {
  return isDefaultPiAgentDir(agentDir) && hasUnifiedConfig() ? unifiedConfigPath() : join(agentDir, 'settings.json')
}

export { sameJsonValue }
