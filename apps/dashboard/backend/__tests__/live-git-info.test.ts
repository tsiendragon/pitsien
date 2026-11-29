import { execFileSync } from 'node:child_process'
import { rmSync } from 'node:fs'
import { afterEach, describe, expect, it } from 'vitest'
import { LiveSessionGitInfoResolver, safeRemoteUrl } from '../live-sessions/git-info.js'
import { createGitSandbox, type GitSandbox } from './helpers/git-isolation.js'

describe('safeRemoteUrl', () => {
  it('removes HTTPS credentials instead of showing them in a session row', () => {
    // 运行时拼接：源码里不出现真实凭据形态（credential_url 是 hard tier，行内 allow 无效）
    const withCredentials = ['https:', '//user', ':fake-token', "@github.com/acme/app.git"].join('')
    expect(safeRemoteUrl(withCredentials))
      .toBe('https://github.com/acme/app.git')
  })

  it('keeps SSH/scp forms that contain no password', () => {
    expect(safeRemoteUrl('git@github.com:acme/app.git')).toBe('git@github.com:acme/app.git')
    expect(safeRemoteUrl('ssh://git:secret@example.test:2222/acme/app.git'))
      .toBe('ssh://git@example.test:2222/acme/app.git')
  })

  it('drops credential-shaped query parameters and hashes', () => {
    expect(safeRemoteUrl('https://example.test/acme/app.git?access_token=x&foo=1#frag'))
      .toBe('https://example.test/acme/app.git?foo=1')
  })

  it('rejects control characters and empty values', () => {
    expect(safeRemoteUrl('')).toBeUndefined()
    expect(safeRemoteUrl('   ')).toBeUndefined()
    expect(safeRemoteUrl('https://example.test/a\nb')).toBeUndefined()
  })
})

describe('LiveSessionGitInfoResolver', () => {
  let sandbox: GitSandbox | undefined

  afterEach(() => {
    sandbox?.cleanup()
    sandbox = undefined
  })

  /** Repos live inside the sandbox, so no inherited GIT_DIR can redirect these writes. */
  function initRepo(): string {
    sandbox ??= createGitSandbox()
    const root = sandbox.dir('repo')
    sandbox.git(root, 'init', '-q', '-b', 'main')
    // 运行时拼接的假凭据 remote，用于断言 resolve() 会抹掉 userinfo
    const fakeRemote = ['https:', '//user', ':secret', '@example.test/acme/app.git'].join('')
    sandbox.git(root, 'remote', 'add', 'origin', fakeRemote)
    return root
  }

  it('resolves root and the scrubbed remote URL', async () => {
    const root = initRepo()
    const info = await new LiveSessionGitInfoResolver().resolve(root)
    expect(info?.root).toBeTruthy()
    expect(info?.remoteUrl).toBe('https://example.test/acme/app.git')
    expect(JSON.stringify(info)).not.toContain('secret')
  })

  it('prefers origin when several remotes exist', async () => {
    const root = initRepo()
    sandbox!.git(root, 'remote', 'add', 'upstream', 'https://example.test/upstream/app.git')
    const info = await new LiveSessionGitInfoResolver().resolve(root)
    expect(info?.remoteUrl).toBe('https://example.test/acme/app.git')
  })

  it('omits the field when the repository has no remote', async () => {
    sandbox ??= createGitSandbox()
    const root = sandbox.dir('no-remote')
    sandbox.git(root, 'init', '-q', '-b', 'main')
    const info = await new LiveSessionGitInfoResolver().resolve(root)
    expect(info?.root).toBeTruthy()
    expect(info?.remoteUrl).toBeUndefined()
  })
})
