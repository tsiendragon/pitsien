import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'fs'
import { join } from 'path'
import { tmpdir } from 'os'
import { SettingsStore } from '../settings-store.js'
import { getDashConfig, saveDashConfig, updateDashConfig } from '../pi-env.js'
import { RepoStore } from '../repos/store.js'
import { dashboardRepoConfigIo } from '../repos/config-io.js'
import { createPitsienConfigStore, updatePitsienConfigSection } from '../../../../packages/coding-agent/src/core/pitsien-config/index.ts'
import { fingerprint } from '../unified-config.js'

let root: string
let agentDir: string
let configPath: string
let legacyPath: string
let previousConfig: string | undefined
let previousAgentDir: string | undefined
let previousHome: string | undefined

beforeEach(() => {
  root = mkdtempSync(join(tmpdir(), 'pi-dash-unified-'))
  agentDir = join(root, 'home', '.pi', 'agent')
  legacyPath = join(root, 'home', '.pi', 'dashboard.json')
  configPath = join(root, 'config', 'pitsien', 'config.json')
  previousConfig = process.env['PITSIEN_CONFIG_FILE']
  previousAgentDir = process.env['PI_CODING_AGENT_DIR']
  previousHome = process.env['HOME']
  process.env['PITSIEN_CONFIG_FILE'] = configPath
  process.env['HOME'] = join(root, 'home')
  delete process.env['PI_CODING_AGENT_DIR']
  mkdirSync(agentDir, { recursive: true })
  writeUnified({ pi: { defaultModel: 'initial', theme: 'dark' }, dashboard: { liveSessions: { roots: ['/fixture'] } } })
})

afterEach(() => {
  restoreEnv('PITSIEN_CONFIG_FILE', previousConfig)
  restoreEnv('PI_CODING_AGENT_DIR', previousAgentDir)
  restoreEnv('HOME', previousHome)
  rmSync(root, { recursive: true, force: true })
})

describe('unified Dashboard settings', () => {
  it('shares Pi writes both ways and preserves Dashboard configuration', async () => {
    const store = new SettingsStore(() => agentDir)
    expect(store.read()).toMatchObject({ defaultModel: 'initial' })
    const outcome = await store.mutate((settings, save) => { save({ ...settings, defaultModel: 'from-dashboard' }) })
    expect(outcome.changed).toBe(true)
    expect(outcome.backupPath).toBeTruthy()
    expect(readJson(outcome.backupPath!)).toMatchObject({ defaultModel: 'initial', theme: 'dark' })
    expect(readUnified().pi).toMatchObject({ defaultModel: 'from-dashboard' })
    expect(readUnified().dashboard).toMatchObject({ liveSessions: { roots: ['/fixture'] } })
    expect(existsSync(join(agentDir, 'settings.json'))).toBe(false)

    await updatePitsienConfigSection('pi', current => ({ ...current, defaultModel: 'from-cli' }), { configPath })
    expect(store.read()).toMatchObject({ defaultModel: 'from-cli', theme: 'dark' })
    expect(store.settingsPath).toBe(configPath)
  })

  it('retains stale fingerprint conflicts and skips no-op backups', async () => {
    const store = new SettingsStore(() => agentDir)
    const before = fingerprint(configPath)
    await updatePitsienConfigSection('pi', current => ({ ...current, theme: 'light' }), { configPath })
    await expect(store.mutate((settings, save) => { save({ ...settings, defaultModel: 'stale' }) }, { expectedFingerprint: before }))
      .rejects.toMatchObject({ code: 'conflict' })
    expect(readUnified().pi).toMatchObject({ defaultModel: 'initial', theme: 'light' })
    const outcome = await store.mutate(() => undefined)
    expect(outcome.changed).toBe(false)
    expect(outcome.backupPath).toBeNull()
  })

  it('keeps concurrent Pi and Dashboard section updates', async () => {
    const store = new SettingsStore(() => agentDir)
    const shared = createPitsienConfigStore({ configPath })
    await Promise.all([
      store.mutate((settings, save) => { save({ ...settings, fromDashboard: true }) }),
      shared.updateSection('pi', current => ({ ...current, fromCli: true })),
      saveDashConfig({ ...getDashConfig(), marker: 'saved' }),
      updateDashConfig({ fromDashboard: true }),
    ])
    expect(readUnified().pi).toMatchObject({ fromDashboard: true, fromCli: true })
    expect(readUnified().dashboard).toMatchObject({ fromDashboard: true, marker: 'saved' })
  })

  it('falls back to legacy files when no unified file exists', async () => {
    rmSync(configPath)
    const settingsPath = join(agentDir, 'settings.json')
    writeJson(settingsPath, { defaultModel: 'legacy' })
    writeJson(legacyPath, { marker: 'legacy-dashboard', vault: { path: '/fixture/vault' } })
    const store = new SettingsStore(() => agentDir)
    expect(store.read()).toEqual({ defaultModel: 'legacy' })
    expect(getDashConfig()).toMatchObject({ marker: 'legacy-dashboard', vault: { path: '/fixture/vault' } })
    await store.mutate((settings, save) => { save({ ...settings, theme: 'light' }) })
    await saveDashConfig({ ...getDashConfig(), marker: 'legacy-saved' })
    expect(readJson(settingsPath)).toMatchObject({ defaultModel: 'legacy', theme: 'light' })
    expect(readJson(legacyPath)).toMatchObject({ marker: 'legacy-saved' })
    expect(existsSync(configPath)).toBe(false)
  })

  it('holds one shared section lock across a unified repo mutation', async () => {
    const repoDir = join(root, 'repo')
    mkdirSync(repoDir)
    const store = new RepoStore(dashboardRepoConfigIo)
    let releaseMutation!: () => void
    let markMutationStarted!: () => void
    const mutationStarted = new Promise<void>(resolve => { markMutationStarted = resolve })
    const mutationRelease = new Promise<void>(resolve => { releaseMutation = resolve })
    const isolated = new RepoStore({
      ...dashboardRepoConfigIo,
      mutate: operation => dashboardRepoConfigIo.mutate!(async entries => {
        markMutationStarted()
        await mutationRelease
        return operation(entries)
      }),
    })
    const added = isolated.add({ path: repoDir, id: 'fixture' })
    await mutationStarted
    let concurrentFinished = false
    const concurrent = updatePitsienConfigSection('pi', current => ({ ...current, concurrent: true }), { configPath })
      .then(value => { concurrentFinished = true; return value })
    await new Promise(resolve => setTimeout(resolve, 25))
    expect(concurrentFinished).toBe(false)
    releaseMutation()
    expect((await added).id).toBe('fixture')
    await concurrent
    expect(readUnified().pi).toMatchObject({ concurrent: true })
    expect(store.list()).toEqual([{ id: 'fixture', path: repoDir }])
  })

  it('uses legacy repo fallback without creating a unified file', async () => {
    rmSync(configPath)
    const repoDir = join(root, 'repo')
    mkdirSync(repoDir)
    const store = new RepoStore(dashboardRepoConfigIo)
    await store.add({ path: repoDir, id: 'legacy' })
    expect(readJson(legacyPath)['repos']).toEqual([{ id: 'legacy', path: repoDir }])
    expect(existsSync(configPath)).toBe(false)
  })

  it('uses unified Pi settings when PI_CODING_AGENT_DIR explicitly names the canonical default', async () => {
    process.env['PI_CODING_AGENT_DIR'] = agentDir
    const store = new SettingsStore(() => process.env['PI_CODING_AGENT_DIR']!)
    expect(store.read()).toMatchObject({ defaultModel: 'initial' })
    await store.mutate((settings, save) => { save({ ...settings, defaultModel: 'explicit-default' }) })
    expect(readUnified().pi).toMatchObject({ defaultModel: 'explicit-default' })
    expect(existsSync(join(agentDir, 'settings.json'))).toBe(false)
  })

  it('uses an isolated custom agent directory instead of unified Pi settings', async () => {
    const custom = join(root, 'custom-agent')
    mkdirSync(custom, { recursive: true })
    writeJson(join(custom, 'settings.json'), { defaultModel: 'custom' })
    process.env['PI_CODING_AGENT_DIR'] = custom
    const store = new SettingsStore(() => custom)
    expect(store.read()).toEqual({ defaultModel: 'custom' })
  })
})

function writeUnified(settings: { pi?: Record<string, unknown>, dashboard?: Record<string, unknown> }): void {
  writeJson(configPath, {
    version: 1,
    ...(settings.pi ? { pi: { version: 1, settings: settings.pi } } : {}),
    ...(settings.dashboard ? { dashboard: { version: 1, settings: settings.dashboard } } : {}),
  })
}

function readUnified(): { pi: Record<string, unknown>, dashboard: Record<string, unknown> } {
  const document = readJson(configPath)
  return {
    pi: (document['pi'] as { settings: Record<string, unknown> }).settings,
    dashboard: (document['dashboard'] as { settings: Record<string, unknown> }).settings,
  }
}

function writeJson(path: string, value: Record<string, unknown>): void {
  mkdirSync(join(path, '..'), { recursive: true })
  writeFileSync(path, `${JSON.stringify(value, null, 2)}\n`)
}

function readJson(path: string): Record<string, unknown> {
  return JSON.parse(readFileSync(path, 'utf8')) as Record<string, unknown>
}

function restoreEnv(name: string, value: string | undefined): void {
  if (value === undefined) delete process.env[name]
  else process.env[name] = value
}
