import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { resolveDefaultThinkingLevel } from '../thinking-level.js'

let root: string
let home: string
let agentDir: string
let project: string
let configPath: string
let previousHome: string | undefined
let previousAgentDir: string | undefined
let previousConfig: string | undefined

beforeEach(() => {
  root = mkdtempSync(join(tmpdir(), 'pi-dash-thinking-'))
  home = join(root, 'home')
  agentDir = join(home, '.pi', 'agent')
  project = join(root, 'project')
  configPath = join(root, 'config.json')
  previousHome = process.env['HOME']
  previousAgentDir = process.env['PI_CODING_AGENT_DIR']
  previousConfig = process.env['PITSIEN_CONFIG_FILE']
  process.env['HOME'] = home
  delete process.env['PI_CODING_AGENT_DIR']
  process.env['PITSIEN_CONFIG_FILE'] = configPath
  mkdirSync(agentDir, { recursive: true })
  mkdirSync(project, { recursive: true })
  writeUnified({ defaultThinkingLevel: 'high' })
})

afterEach(() => {
  restoreEnv('HOME', previousHome)
  restoreEnv('PI_CODING_AGENT_DIR', previousAgentDir)
  restoreEnv('PITSIEN_CONFIG_FILE', previousConfig)
  rmSync(root, { recursive: true, force: true })
})

describe('resolveDefaultThinkingLevel', () => {
  it('reads the default agent thinking level from unified settings', () => {
    expect(resolveDefaultThinkingLevel()).toBe('high')
    writeUnified({ defaultThinkingLevel: 'low' })
    expect(resolveDefaultThinkingLevel()).toBe('low')
  })

  it('keeps project settings above unified global settings', () => {
    mkdirSync(join(project, '.pi'), { recursive: true })
    writeFileSync(join(project, '.pi', 'settings.json'), JSON.stringify({ defaultThinkingLevel: 'minimal' }))
    expect(resolveDefaultThinkingLevel(project)).toBe('minimal')
  })

  it('keeps a custom agent on legacy settings', () => {
    const custom = join(root, 'custom-agent')
    mkdirSync(custom)
    writeFileSync(join(custom, 'settings.json'), JSON.stringify({ defaultThinkingLevel: 'xhigh' }))
    process.env['PI_CODING_AGENT_DIR'] = custom
    expect(resolveDefaultThinkingLevel()).toBe('xhigh')
  })

  it('uses legacy settings when the unified file is absent', () => {
    rmSync(configPath)
    writeFileSync(join(agentDir, 'settings.json'), JSON.stringify({ defaultThinkingLevel: 'medium' }))
    expect(resolveDefaultThinkingLevel()).toBe('medium')
  })
})

function writeUnified(settings: Record<string, unknown>): void {
  mkdirSync(join(configPath, '..'), { recursive: true })
  writeFileSync(configPath, JSON.stringify({ version: 1, pi: { version: 1, settings } }))
}

function restoreEnv(name: string, value: string | undefined): void {
  if (value === undefined) delete process.env[name]
  else process.env[name] = value
}
