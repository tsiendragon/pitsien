import { spawn } from 'node:child_process'
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { updatePitsienConfigSection } from '../../../../packages/coding-agent/src/core/pitsien-config/index.ts'
import { runPackageOperation } from '../ext-packages.js'
import { SettingsStore } from '../settings-store.js'
import { fingerprint, readUnifiedSection } from '../unified-config.js'

const typescriptRegister = fileURLToPath(new URL('../../../../packages/coding-agent/test/fixtures/typescript-register.mjs', import.meta.url))
const packageFixture = fileURLToPath(new URL('fixtures/pitsien-package-process.ts', import.meta.url))
const temporaryDirectories: string[] = []
let home: string
let agentDir: string
let configPath: string
let previousEnvironment: Record<string, string | undefined>

beforeEach(() => {
  previousEnvironment = Object.fromEntries(environmentNames.map(name => [name, process.env[name]]))
  const root = mkdtempSync(join(tmpdir(), 'pi-dash-packages-'))
  temporaryDirectories.push(root)
  home = join(root, 'home')
  agentDir = join(home, '.pi', 'agent')
  configPath = join(root, 'config', 'pitsien', 'config.json')
  mkdirSync(agentDir, { recursive: true })
  writeUnified({ defaultModel: 'initial', packages: ['fixture:existing'], nested: { retained: true } })
  process.env['HOME'] = home
  process.env['PITSIEN_CONFIG_FILE'] = configPath
  process.env['PI_CODING_AGENT_DIR'] = agentDir
  delete process.env['PACKAGE_FIXTURE_LEGACY']
})

afterEach(() => {
  for (const name of environmentNames) {
    const previous = previousEnvironment[name]
    if (previous === undefined) delete process.env[name]
    else process.env[name] = previous
  }
  for (const directory of temporaryDirectories.splice(0)) rmSync(directory, { recursive: true, force: true })
})

describe('unified package operations', () => {
  it('runs a real child against the explicit-default unified file without a legacy package write', async () => {
    const result = await runPackageOperation(operation())
    expect(result, result.error).toMatchObject({ ok: true, action: 'install', source: 'fixture:added', changed: ['settings'] })
    expect(readUnifiedSection('pi')).toMatchObject({
      defaultModel: 'initial',
      packages: ['fixture:existing', 'fixture:added'],
      nested: { retained: true },
    })
    expect(existsSync(join(agentDir, 'settings.json'))).toBe(false)
    expect(readJson(result.backupPath!)).toMatchObject({ defaultModel: 'initial', packages: ['fixture:existing'] })
    expect(result.audit.ok).toBe(true)
  })

  it('releases the unified lock while the child runs and preserves concurrent writers', async () => {
    const readyPath = join(dirname(configPath), 'child-ready')
    const releasePath = join(dirname(configPath), 'child-release')
    process.env['PACKAGE_FIXTURE_READY'] = readyPath
    process.env['PACKAGE_FIXTURE_RELEASE'] = releasePath
    const operationPending = runPackageOperation(operation())
    await waitForFile(readyPath)
    const writerPending = updatePitsienConfigSection('pi', current => ({
      ...current,
      fromConcurrentWriter: true,
    }), { configPath, timeoutMs: 1_000 })
    await expect(writerPending).resolves.toBeDefined()
    writeFileSync(releasePath, 'release')
    expect((await operationPending).ok).toBe(true)
    expect(readUnifiedSection('pi')).toMatchObject({
      fromConcurrentWriter: true,
      packages: ['fixture:existing', 'fixture:added'],
    })
  }, 10_000)

  it('serializes Dashboard writers and package children from concurrent callers', async () => {
    const store = new SettingsStore(() => agentDir)
    await Promise.all([
      runPackageOperation(operation({ source: 'fixture:one', store })),
      runPackageOperation(operation({ action: 'remove', source: 'fixture:existing', store })),
      store.mutate((settings, save) => { save({ ...settings, fromDashboard: true }) }),
      updatePitsienConfigSection('pi', current => ({ ...current, fromOtherProcess: true }), { configPath }),
    ])
    expect(readUnifiedSection('pi')).toMatchObject({
      packages: ['fixture:one'],
      fromDashboard: true,
      fromOtherProcess: true,
      defaultModel: 'initial',
    })
  }, 10_000)

  it('rejects a stale unified fingerprint before spawning a child or writing a backup', async () => {
    const before = fingerprint(configPath)
    await updatePitsienConfigSection('pi', current => ({ ...current, defaultModel: 'newer' }), { configPath })
    let spawned = false
    const result = await runPackageOperation(operation({
      expectedFingerprint: before,
      run: async () => { spawned = true; return { code: 0, stdout: '', stderr: '' } },
    }))
    expect(result).toMatchObject({ ok: false, code: 'conflict' })
    expect(spawned).toBe(false)
    expect(existsSync(join(agentDir, 'backups'))).toBe(false)
    expect(readUnifiedSection('pi')).toMatchObject({ defaultModel: 'newer', packages: ['fixture:existing'] })
  })

  it('does not spawn a child when unified Pi settings are missing', async () => {
    writeJson(configPath, { version: 1, dashboard: { version: 1, settings: { retained: true } } })
    let spawned = false
    const result = await runPackageOperation(operation({
      run: async () => { spawned = true; return { code: 0, stdout: '', stderr: '' } },
    }))
    expect(result).toMatchObject({ ok: false, code: 'invalid-settings' })
    expect(spawned).toBe(false)
    expect(existsSync(join(agentDir, 'backups'))).toBe(false)
    expect(readJson(configPath).dashboard).toEqual({ version: 1, settings: { retained: true } })
  })

  it('preserves the custom-agent and absent-unified package fallback', async () => {
    const customAgent = join(home, 'custom-agent')
    mkdirSync(customAgent)
    writeJson(join(customAgent, 'settings.json'), { packages: [] })
    process.env['PACKAGE_FIXTURE_LEGACY'] = '1'
    const customStore = new SettingsStore(() => customAgent)
    const custom = await runPackageOperation(operation({ store: customStore }))
    expect(custom.ok, custom.error).toBe(true)
    expect(readJson(join(customAgent, 'settings.json')).packages).toEqual(['fixture:added'])
    expect(readUnifiedSection('pi')).toMatchObject({ packages: ['fixture:existing'] })

    rmSync(configPath)
    writeJson(join(agentDir, 'settings.json'), { packages: [] })
    const fallback = await runPackageOperation(operation())
    expect(fallback.ok, fallback.error).toBe(true)
    expect(readJson(join(agentDir, 'settings.json')).packages).toEqual(['fixture:added'])
    expect(existsSync(configPath)).toBe(false)
  })
})

function operation(overrides: Partial<Parameters<typeof runPackageOperation>[0]> = {}): Parameters<typeof runPackageOperation>[0] {
  return {
    action: 'install',
    source: 'fixture:added',
    store: new SettingsStore(() => agentDir),
    piBin: process.execPath,
    cwd: agentDir,
    timeoutMs: 10_000,
    run: spec => runFixture(spec),
    ...overrides,
  }
}

function runFixture(spec: { command: string, args: string[], env: Record<string, string | undefined>, cwd: string }): Promise<{ code: number | null, stdout: string, stderr: string }> {
  return new Promise((resolve, reject) => {
    const child = spawn(spec.command, ['--import', typescriptRegister, packageFixture, ...spec.args], {
      cwd: spec.cwd,
      env: spec.env,
      stdio: ['ignore', 'pipe', 'pipe'],
    })
    let stdout = ''
    let stderr = ''
    child.stdout.on('data', chunk => { stdout += String(chunk) })
    child.stderr.on('data', chunk => { stderr += String(chunk) })
    child.once('error', reject)
    child.once('close', code => resolve({ code, stdout, stderr }))
  })
}

function writeUnified(settings: Record<string, unknown>): void {
  writeJson(configPath, { version: 1, pi: { version: 1, settings }, dashboard: { version: 1, settings: { retained: true } } })
}

function writeJson(path: string, value: Record<string, unknown>): void {
  mkdirSync(dirname(path), { recursive: true })
  writeFileSync(path, `${JSON.stringify(value, null, 2)}\n`)
}

function readJson(path: string): Record<string, unknown> {
  return JSON.parse(readFileSync(path, 'utf8')) as Record<string, unknown>
}

async function waitForFile(path: string): Promise<void> {
  for (let attempt = 0; attempt < 500; attempt += 1) {
    if (existsSync(path)) return
    await new Promise(resolve => setTimeout(resolve, 10))
  }
  throw new Error('package fixture did not become ready')
}

const environmentNames = ['HOME', 'PITSIEN_CONFIG_FILE', 'PI_CODING_AGENT_DIR', 'PACKAGE_FIXTURE_LEGACY', 'PACKAGE_FIXTURE_READY', 'PACKAGE_FIXTURE_RELEASE']
