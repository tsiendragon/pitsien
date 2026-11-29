/**
 * Start / stop the `channels/lark` gateway process from the dashboard.
 *
 * The gateway is a separate process: it holds the Lark long connection and the
 * dashboard WebSocket. `run.sh` starts it at boot and `scripts/lark-watchdog.sh`
 * keeps it alive, but both of them skip it when the settings file says
 * `enabled: false` — so this module is the only place that starts it on demand
 * (the dashboard switch) without waiting for a restart.
 */
import { spawn } from 'child_process'
import { closeSync, openSync, readFileSync, unlinkSync } from 'fs'
import os from 'os'
import { dirname, join } from 'path'
import { fileURLToPath } from 'url'

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..')
const RUN_DIR = join(os.homedir(), '.pi', 'agent', 'run', 'pi-dashboard')
const LOCK_PATH = join(RUN_DIR, 'lark-gateway.lock')
const LOG_PATH = process.env.LARK_GW_LOG || join(os.homedir(), '.pi', 'logs', 'lark-gateway.log')
const ENTRY = 'channels/lark/src/index.ts'

export interface LarkGatewayStatus {
  running: boolean
  /** pid of the running gateway, from the single-instance lock. */
  pid: number | null
}

function isAlive(pid: number): boolean {
  try {
    process.kill(pid, 0)
    return true
  } catch {
    return false
  }
}

function lockPid(): number | null {
  try {
    const pid = Number.parseInt(readFileSync(LOCK_PATH, 'utf8').trim(), 10)
    return Number.isFinite(pid) && pid > 0 ? pid : null
  } catch {
    return null
  }
}

/** Last lines of the gateway log: the only useful detail when a start fails. */
function logTail(lines = 3): string {
  try {
    return readFileSync(LOG_PATH, 'utf8').trimEnd().split('\n').slice(-lines).join(' | ').slice(-300)
  } catch {
    return ''
  }
}

export function larkGatewayStatus(): LarkGatewayStatus {
  const pid = lockPid()
  if (pid !== null && isAlive(pid)) return { running: true, pid }
  return { running: false, pid: null }
}

const sleep = (ms: number) => new Promise<void>(resolve => setTimeout(resolve, ms))

export interface LarkGatewayResult extends LarkGatewayStatus {
  ok: boolean
  /** Human-readable reason when `ok` is false. */
  error?: string
}

/**
 * Start the gateway, taking over from a previous instance if one is alive.
 * Resolves once the single-instance lock names a live process.
 */
export async function startLarkGateway(options: { timeoutMs?: number } = {}): Promise<LarkGatewayResult> {
  const timeoutMs = options.timeoutMs ?? 15_000
  const existing = larkGatewayStatus()
  if (existing.running) return { ok: true, ...existing }

  // A stale lock (dead pid) would make the child refuse to start.
  if (lockPid() !== null) {
    try {
      unlinkSync(LOCK_PATH)
    } catch {
      /* already gone */
    }
  }

  let fd: number
  try {
    fd = openSync(LOG_PATH, 'a')
  } catch (error) {
    return { ok: false, running: false, pid: null, error: `log_not_writable: ${(error as Error).message}` }
  }

  let child: ReturnType<typeof spawn>
  try {
    child = spawn(join(ROOT, 'node_modules', '.bin', 'tsx'), [ENTRY], {
      cwd: ROOT,
      detached: true,
      stdio: ['ignore', fd, fd],
      env: {
        ...process.env,
        // No session bus here: keep child CLIs from autolaunching (and leaking) one.
        DBUS_SESSION_BUS_ADDRESS: process.env.DBUS_SESSION_BUS_ADDRESS || 'disabled:',
      },
    })
  } catch (error) {
    closeSync(fd)
    return { ok: false, running: false, pid: null, error: (error as Error).message }
  }
  closeSync(fd)
  child.unref()

  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    await sleep(250)
    const status = larkGatewayStatus()
    if (status.running) return { ok: true, ...status }
    if (child.exitCode !== null) {
      const tail = logTail()
      return { ok: false, running: false, pid: null, error: `exited(${child.exitCode})${tail ? `: ${tail}` : ''}` }
    }
  }
  return { ok: false, running: false, pid: null, error: `timeout_${timeoutMs}ms${logTail() ? `: ${logTail()}` : ''}` }
}

/** Stop the gateway (SIGTERM, then SIGKILL) and clear its lock. */
export async function stopLarkGateway(options: { timeoutMs?: number } = {}): Promise<LarkGatewayResult> {
  const timeoutMs = options.timeoutMs ?? 6_000
  const pid = lockPid()
  if (pid === null || !isAlive(pid)) {
    try {
      unlinkSync(LOCK_PATH)
    } catch {
      /* nothing to clear */
    }
    return { ok: true, running: false, pid: null }
  }

  try {
    process.kill(pid, 'SIGTERM')
  } catch (error) {
    return { ok: false, running: isAlive(pid), pid, error: (error as Error).message }
  }

  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    await sleep(200)
    if (!isAlive(pid)) break
  }
  if (isAlive(pid)) {
    try {
      process.kill(pid, 'SIGKILL')
    } catch {
      /* gone already */
    }
    await sleep(500)
  }

  const stillRunning = isAlive(pid)
  if (!stillRunning) {
    try {
      unlinkSync(LOCK_PATH)
    } catch {
      /* the gateway removes its own lock */
    }
  }
  return stillRunning
    ? { ok: false, running: true, pid, error: 'still_running_after_sigkill' }
    : { ok: true, running: false, pid: null }
}