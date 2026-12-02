import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { extensionDependenciesCacheKey } from '../routes/pi-ext-list.js'

let root: string
let agentDir: string
let configPath: string
let previousHome: string | undefined
let previousAgentDir: string | undefined
let previousConfig: string | undefined

beforeEach(() => {
  root = mkdtempSync(join(tmpdir(), 'pi-dash-ext-list-'))
  agentDir = join(root, 'home', '.pi', 'agent')
  configPath = join(root, 'config.json')
  previousHome = process.env['HOME']
  previousAgentDir = process.env['PI_CODING_AGENT_DIR']
  previousConfig = process.env['PITSIEN_CONFIG_FILE']
  process.env['HOME'] = join(root, 'home')
  delete process.env['PI_CODING_AGENT_DIR']
  process.env['PITSIEN_CONFIG_FILE'] = configPath
  mkdirSync(agentDir, { recursive: true })
  writeUnified({ extensions: ['/one.ts'] })
})

afterEach(() => {
  restoreEnv('HOME', previousHome)
  restoreEnv('PI_CODING_AGENT_DIR', previousAgentDir)
  restoreEnv('PITSIEN_CONFIG_FILE', previousConfig)
  rmSync(root, { recursive: true, force: true })
})

describe('extension dependency cache key', () => {
  it('tracks unified settings content instead of legacy settings', () => {
    const initial = extensionDependenciesCacheKey(agentDir)
    writeFileSync(join(agentDir, 'settings.json'), JSON.stringify({ extensions: ['/legacy.ts'] }))
    expect(extensionDependenciesCacheKey(agentDir)).toBe(initial)
    writeUnified({ extensions: ['/two.ts'] })
    expect(extensionDependenciesCacheKey(agentDir)).not.toBe(initial)
  })
})

function writeUnified(settings: Record<string, unknown>): void {
  writeFileSync(configPath, JSON.stringify({ version: 1, pi: { version: 1, settings } }))
}

function restoreEnv(name: string, value: string | undefined): void {
  if (value === undefined) delete process.env[name]
  else process.env[name] = value
}
