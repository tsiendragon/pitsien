/**
 * Tests for the tmux *server* cgroup escape hatch.
 *
 * `pi-dashboard.service` runs with `KillMode=control-group`: a restart kills
 * everything left in its cgroup. tmux 3.6 moves each pane into its own
 * `tmux-spawn-*.scope`, but the tmux **server** stays where it was started — so
 * a server started by the dashboard dies with it and takes all panes along.
 * `createTmuxSession` therefore creates new servers through
 * `systemd-run --user --scope --unit=tmux-pi-live`.
 *
 * Nothing here starts a real tmux or systemd-run: `child_process` is mocked.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const { execFileSync } = vi.hoisted(() => ({ execFileSync: vi.fn() }))

vi.mock('child_process', () => ({
  execFileSync,
  execSync: vi.fn(() => '/usr/local/bin/pi\n'),
}))

import {
  TMUX_SCOPE_UNIT,
  createTmuxSession,
  serverCgroupRisk,
  tmuxServerRunning,
} from '../tmux-sessions.js'

const SESSION = 'pi-dash-live-scope01'

/** Wire the mock: `has-session` misses, `show-options` is empty, scope is configurable. */
function wire({ scopeOk = true, hasSession = false, scopeError = 'Failed to connect to user scope bus via local transport: Connection refused' } = {}) {
  execFileSync.mockImplementation((cmd, argv) => {
    if (cmd === 'systemd-run') {
      if (scopeOk) return ''
      const error = new Error('Command failed: systemd-run')
      error.stderr = Buffer.from(scopeError)
      throw error
    }
    if (cmd === 'tmux' && argv[0] === 'has-session') {
      if (hasSession) return ''
      throw new Error('no such session')
    }
    return ''
  })
}

const callsTo = binary => execFileSync.mock.calls.filter(call => call[0] === binary)
const tmuxCalls = () => callsTo('tmux').map(call => call[1])

const baseOptions = {
  command: '/usr/local/bin/pi',
  args: ['--append-system-prompt', 'be brief'],
  cwd: '/tmp/work',
  env: { PI_MODEL: 'x' },
  passthroughEnv: [],
}

beforeEach(() => {
  execFileSync.mockReset()
  vi.unstubAllEnvs()
})

afterEach(() => {
  vi.restoreAllMocks()
  vi.unstubAllEnvs()
})

describe('createTmuxSession — server cgroup scope', () => {
  it('starts a brand-new server through systemd-run --user --scope with the full tmux argv', () => {
    wire()
    const fullName = createTmuxSession(SESSION, { ...baseOptions, serverRunning: () => false })

    expect(fullName).toBe(SESSION)
    expect(callsTo('systemd-run')).toHaveLength(1)

    const tmuxArgv = [
      'new-session', '-d', '-s', SESSION,
      '-c', '/tmp/work',
      '-e', 'PI_RUNTIME=live',
      '-e', 'PI_SLOT_KEY=',
      '-e', 'PI_DASH_BRIDGE_SOCKET=',
      '-e', 'PI_DASH_BRIDGE_TOKEN=',
      '-e', 'PI_MODEL=x',
      '/usr/local/bin/pi', '--append-system-prompt', 'be brief',
    ]
    expect(callsTo('systemd-run')[0][1]).toEqual([
      '--user', '--scope', `--unit=${TMUX_SCOPE_UNIT}`, '-q', 'tmux', ...tmuxArgv,
    ])
    // The scoped launch is the only creation attempt: no second, unscoped spawn.
    expect(tmuxCalls()).toEqual([['has-session', '-t', SESSION]])
  })

  it('falls back to a direct tmux spawn and warns loudly when the scope is unusable', () => {
    wire({ scopeOk: false })
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})

    createTmuxSession(SESSION, { ...baseOptions, serverRunning: () => false })

    const scoped = callsTo('systemd-run')
    expect(scoped).toHaveLength(1)
    const direct = callsTo('tmux').find(call => call[1][0] === 'new-session')
    expect(direct).toBeDefined()
    expect(direct[1].slice(0, 4)).toEqual(['new-session', '-d', '-s', SESSION])
    expect(direct[1].at(-1)).toBe('be brief')
    expect(warn).toHaveBeenCalledTimes(1)
    expect(warn.mock.calls[0][0]).toContain('同 cgroup')
    expect(warn.mock.calls[0][0]).toContain('Connection refused')
  })

  it('skips systemd-run entirely with PI_TMUX_SCOPE=0', () => {
    wire()
    vi.stubEnv('PI_TMUX_SCOPE', '0')
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})

    createTmuxSession(SESSION, { ...baseOptions, serverRunning: () => false })

    expect(callsTo('systemd-run')).toHaveLength(0)
    expect(tmuxCalls().some(argv => argv[0] === 'new-session')).toBe(true)
    expect(warn).not.toHaveBeenCalled()
  })

  it('throws instead of silently degrading with PI_TMUX_SCOPE=1', () => {
    wire({ scopeOk: false })
    vi.stubEnv('PI_TMUX_SCOPE', '1')

    expect(() => createTmuxSession(SESSION, { ...baseOptions, serverRunning: () => false }))
      .toThrow(/PI_TMUX_SCOPE=1/)
    expect(tmuxCalls().some(argv => argv[0] === 'new-session')).toBe(false)
  })

  it('does not touch the server when one is already running', () => {
    wire()
    createTmuxSession(SESSION, { ...baseOptions, serverRunning: () => true })

    expect(callsTo('systemd-run')).toHaveLength(0)
    // Creating the *session* is still required; only the server start is skipped.
    const created = tmuxCalls().filter(argv => argv[0] === 'new-session')
    expect(created).toHaveLength(1)
    expect(created[0].slice(0, 4)).toEqual(['new-session', '-d', '-s', SESSION])
  })

  it('probes the live server unless the caller injects a probe', () => {
    wire({ hasSession: false })
    createTmuxSession(SESSION, { ...baseOptions })

    // Default probe: `tmux list-sessions`; an empty (mocked) answer counts as running.
    expect(tmuxCalls()).toContainEqual(['list-sessions'])
    expect(callsTo('systemd-run')).toHaveLength(0)
  })

  it('hands systemd-run a usable XDG_RUNTIME_DIR', () => {
    wire()
    vi.stubEnv('XDG_RUNTIME_DIR', '/run/user/4242')
    createTmuxSession(SESSION, { ...baseOptions, serverRunning: () => false })
    expect(callsTo('systemd-run')[0][2].env.XDG_RUNTIME_DIR).toBe('/run/user/4242')
  })

  it('derives XDG_RUNTIME_DIR when the unit did not set one', () => {
    wire()
    vi.stubEnv('XDG_RUNTIME_DIR', '')
    createTmuxSession(SESSION, { ...baseOptions, serverRunning: () => false })
    const env = callsTo('systemd-run')[0][2].env
    // Either the well-known per-uid dir (when it exists) or nothing — never a bogus path.
    const uid = typeof process.getuid === 'function' ? process.getuid() : undefined
    if (env.XDG_RUNTIME_DIR !== undefined) expect(env.XDG_RUNTIME_DIR).toBe(`/run/user/${uid}`)
  })
})

describe('serverCgroupRisk', () => {
  it('flags a dashboard-launched server inside a .service cgroup', () => {
    const risk = serverCgroupRisk(
      () => '0::/system.slice/pi-dashboard.service\n',
      () => true,
    )
    expect(risk).toEqual({
      cgroup: '/system.slice/pi-dashboard.service',
      inServiceCgroup: true,
      serverRunning: true,
      atRisk: true,
    })
  })

  it('is quiet when the server lives in its own transient scope', () => {
    const risk = serverCgroupRisk(
      () => '0::/user.slice/user-1000.slice/user@1000.service/app.slice/tmux-pi-live.scope\n',
      () => true,
    )
    expect(risk.inServiceCgroup).toBe(false)
    expect(risk.atRisk).toBe(false)
  })

  it('is quiet when no server is running yet', () => {
    expect(serverCgroupRisk(() => '0::/system.slice/pi-dashboard.service', () => false).atRisk).toBe(false)
  })

  it('survives an unreadable /proc/self/cgroup', () => {
    const risk = serverCgroupRisk(() => {
      throw new Error('ENOENT')
    }, () => true)
    expect(risk).toEqual({ cgroup: '', inServiceCgroup: false, serverRunning: true, atRisk: false })
  })
})

describe('tmuxServerRunning', () => {
  it('treats a successful list-sessions as "server up"', () => {
    execFileSync.mockReset()
    execFileSync.mockReturnValue('pi-dash-live-a\n')
    expect(tmuxServerRunning()).toBe(true)
    execFileSync.mockImplementation(() => {
      throw new Error('no server running on /tmp/tmux-1000/default')
    })
    expect(tmuxServerRunning()).toBe(false)
  })
})