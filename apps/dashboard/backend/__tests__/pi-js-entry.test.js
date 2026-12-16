/**
 * Tests for resolving and spawning the JavaScript entry used by PiRpcSession.
 */
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { EventEmitter } from 'events'
import { mkdtempSync, mkdirSync, writeFileSync, rmSync } from 'fs'
import { tmpdir } from 'os'
import { join } from 'path'

vi.mock('child_process', () => ({
  spawn: vi.fn(),
  execSync: vi.fn(() => '/usr/bin/node\n'),
}))

const { spawn } = await import('child_process')

let tempDir
let previousPiScript
let previousPiScriptJs

beforeEach(() => {
  vi.clearAllMocks()
  vi.resetModules()
  tempDir = mkdtempSync(join(tmpdir(), 'pi-js-entry-'))
  previousPiScript = process.env.PI_SCRIPT
  previousPiScriptJs = process.env.PI_SCRIPT_JS
  delete process.env.PI_SCRIPT
  delete process.env.PI_SCRIPT_JS
})

afterEach(() => {
  if (previousPiScript === undefined) delete process.env.PI_SCRIPT
  else process.env.PI_SCRIPT = previousPiScript
  if (previousPiScriptJs === undefined) delete process.env.PI_SCRIPT_JS
  else process.env.PI_SCRIPT_JS = previousPiScriptJs
  rmSync(tempDir, { recursive: true, force: true })
})

function createReleaseLayout({ bundle = true, cli = true } = {}) {
  const root = join(tempDir, 'release')
  const wrapper = join(root, 'bin', 'pi')
  const bundleEntry = join(root, 'runtime', 'dist', 'bundle', 'cli.js')
  const cliEntry = join(root, 'runtime', 'dist', 'cli.js')
  mkdirSync(join(root, 'bin'), { recursive: true })
  mkdirSync(join(root, 'runtime', 'dist', 'bundle'), { recursive: true })
  writeFileSync(wrapper, '#!/bin/sh\nexec node runtime/dist/bundle/cli.js "$@"\n')
  if (bundle) writeFileSync(bundleEntry, 'console.log("bundle")\n')
  if (cli) writeFileSync(cliEntry, 'console.log("cli")\n')
  return { wrapper, bundleEntry, cliEntry }
}

function createMockProc() {
  const proc = new EventEmitter()
  proc.killed = false
  proc.exitCode = null
  proc.stdout = new EventEmitter()
  proc.stderr = new EventEmitter()
  proc.stdin = { writable: true, write: vi.fn() }
  proc.kill = vi.fn()
  return proc
}

describe('resolvePiJsEntry', { timeout: 20_000 }, () => {
  it('resolves an installed shell wrapper to the bundled JavaScript entry', async () => {
    const { wrapper, bundleEntry } = createReleaseLayout()
    process.env.PI_SCRIPT = wrapper
    const { resolvePiJsEntry } = await import('../pi-manager.js')

    expect(resolvePiJsEntry()).toBe(bundleEntry)
  })

  it('falls back to runtime/dist/cli.js when the bundle entry is absent', async () => {
    const { wrapper, cliEntry } = createReleaseLayout({ bundle: false })
    process.env.PI_SCRIPT = wrapper
    const { resolvePiJsEntry } = await import('../pi-manager.js')

    expect(resolvePiJsEntry()).toBe(cliEntry)
  })

  it('uses PI_SCRIPT directly when it points to JavaScript', async () => {
    const directEntry = join(tempDir, 'direct.mjs')
    writeFileSync(directEntry, 'console.log("direct")\n')
    process.env.PI_SCRIPT = directEntry
    const { resolvePiJsEntry } = await import('../pi-manager.js')

    expect(resolvePiJsEntry()).toBe(directEntry)
  })

  it('gives PI_SCRIPT_JS priority over the installed release entry', async () => {
    const { wrapper } = createReleaseLayout()
    const overrideEntry = join(tempDir, 'override.cjs')
    writeFileSync(overrideEntry, 'console.log("override")\n')
    process.env.PI_SCRIPT = wrapper
    process.env.PI_SCRIPT_JS = overrideEntry
    const { resolvePiJsEntry } = await import('../pi-manager.js')

    expect(resolvePiJsEntry()).toBe(overrideEntry)
  })

  it('throws with every attempted path when no JavaScript entry exists', async () => {
    const { wrapper, bundleEntry, cliEntry } = createReleaseLayout({ bundle: false, cli: false })
    const developmentEntry = join(tempDir, 'missing-development', 'cli.js')
    process.env.PI_SCRIPT = wrapper
    const { resolvePiJsEntry } = await import('../pi-manager.js')

    expect(() => resolvePiJsEntry(wrapper, developmentEntry)).toThrow(Error)
    let error
    try {
      resolvePiJsEntry(wrapper, developmentEntry)
    } catch (caught) {
      error = caught
    }
    expect(error.message).toContain(bundleEntry)
    expect(error.message).toContain(cliEntry)
    expect(error.message).toContain(wrapper)
    expect(error.message).toContain(developmentEntry)
  })
})

describe('PiRpcSession JavaScript spawn regression', () => {
  it('passes the release JavaScript entry, not its shell wrapper, to node', async () => {
    const { wrapper, bundleEntry } = createReleaseLayout()
    process.env.PI_SCRIPT = wrapper
    const mockProc = createMockProc()
    spawn.mockReturnValue(mockProc)
    const { PiRpcSession } = await import('../pi-manager.js')
    const pi = new PiRpcSession('js-entry-test', { cwd: tempDir })

    pi.start()

    expect(spawn).toHaveBeenCalledOnce()
    const [nodeBin, args] = spawn.mock.calls[0]
    expect(nodeBin).toBe('/usr/bin/node')
    expect(args.slice(0, 3)).toEqual(['--no-wasm-tier-up', '--liftoff-only', '--wasm-lazy-compilation'])
    expect(args[3]).toBe(bundleEntry)
    expect(args[3]).not.toBe(wrapper)
    expect(args[3]).toMatch(/\.js$/)

    pi.kill()
    mockProc.emit('exit', 0)
  })
})
