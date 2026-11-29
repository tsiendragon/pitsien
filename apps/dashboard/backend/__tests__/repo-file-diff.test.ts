import { mkdirSync, writeFileSync } from 'fs'
import path from 'path'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { repoCommit, repoFileDiff } from '../repos/git.js'
import { createGitSandbox, type GitSandbox } from './helpers/git-isolation.js'

// Every git call goes through the sandbox: an inherited GIT_DIR would otherwise redirect
// `git -C <tmp>` into the caller's repo (config writes, `side` branch, commits).
let sandbox: GitSandbox
let repos = 0

beforeEach(() => { sandbox = createGitSandbox() })
afterEach(() => { sandbox.cleanup() })

function makeRepo(): string {
  const dir = sandbox.dir(`repo-${++repos}`)
  sandbox.git(dir, 'init', '-q', '-b', 'main')
  sandbox.git(dir, 'config', 'user.name', 'Test')
  sandbox.git(dir, 'config', 'user.email', 'test@example.com')
  return dir
}

function commit(dir: string, message: string): string {
  sandbox.git(dir, 'add', '.')
  sandbox.git(dir, 'commit', '-qm', message)
  return sandbox.git(dir, 'rev-parse', 'HEAD').trim()
}

describe('repoFileDiff', () => {
  it('returns added content for a root commit', async () => {
    const dir = makeRepo()
    writeFileSync(path.join(dir, 'root.txt'), 'root line\n')
    const sha = commit(dir, 'root')

    await expect(repoFileDiff(dir, sha, 'root.txt')).resolves.toEqual({
      oldContent: '', newContent: 'root line', isBinary: false,
    })
  })

  it('returns deleted content for a later commit', async () => {
    const dir = makeRepo()
    writeFileSync(path.join(dir, 'gone.txt'), 'old line\n')
    commit(dir, 'add')
    sandbox.git(dir, 'rm', '-q', 'gone.txt')
    const sha = commit(dir, 'delete')

    await expect(repoFileDiff(dir, sha, 'gone.txt')).resolves.toEqual({
      oldContent: 'old line', newContent: '', isBinary: false,
    })
  })

  it('uses the first parent for a two-parent merge', async () => {
    const dir = makeRepo()
    writeFileSync(path.join(dir, 'base.txt'), 'base\n')
    commit(dir, 'base')
    sandbox.git(dir, 'checkout', '-qb', 'side')
    writeFileSync(path.join(dir, 'side.txt'), 'side\n')
    commit(dir, 'side change')
    sandbox.git(dir, 'checkout', '-q', '-')
    writeFileSync(path.join(dir, 'main.txt'), 'main\n')
    commit(dir, 'main change')
    sandbox.git(dir, 'merge', '-q', '--no-ff', 'side', '-m', 'merge')
    const sha = sandbox.git(dir, 'rev-parse', 'HEAD').trim()

    await expect(repoFileDiff(dir, sha, 'side.txt')).resolves.toEqual({
      oldContent: '', newContent: 'side', isBinary: false,
    })
    await expect(repoFileDiff(dir, sha, 'main.txt')).resolves.toEqual({
      oldContent: '', newContent: '', isBinary: false,
    })
    const detail = await repoCommit(dir, sha)
    expect(detail.parents).toHaveLength(2)
    expect(detail.files.map(file => file.path)).toEqual(['side.txt'])
  })

  it('reconstructs modified text, rejects unsafe paths, and identifies binary content', async () => {
    const dir = makeRepo()
    mkdirSync(path.join(dir, 'nested'))
    writeFileSync(path.join(dir, 'nested', 'sample.txt'), 'one\ntwo\nthree\n')
    commit(dir, 'before')
    writeFileSync(path.join(dir, 'nested', 'sample.txt'), 'one\nTWO\nthree\n')
    const textSha = commit(dir, 'after')

    await expect(repoFileDiff(dir, textSha, 'nested/sample.txt')).resolves.toEqual({
      oldContent: 'one\ntwo\nthree', newContent: 'one\nTWO\nthree', isBinary: false,
    })
    await expect(repoFileDiff(dir, textSha, '../outside')).rejects.toThrow('invalid_path')
    await expect(repoFileDiff(dir, textSha, 'nested/../sample.txt')).rejects.toThrow('invalid_path')
    await expect(repoFileDiff(dir, textSha, 'nested/\0sample.txt')).rejects.toThrow('invalid_path')

    writeFileSync(path.join(dir, 'binary.dat'), Buffer.from([0, 1, 2, 255]))
    const binarySha = commit(dir, 'binary')
    await expect(repoFileDiff(dir, binarySha, 'binary.dat')).resolves.toEqual({
      oldContent: '', newContent: '', isBinary: true,
    })
  })

  it('treats a rename as a deletion and an addition with --no-renames', async () => {
    const dir = makeRepo()
    writeFileSync(path.join(dir, 'before.txt'), 'same content\n')
    commit(dir, 'before rename')
    sandbox.git(dir, 'mv', 'before.txt', 'after.txt')
    const sha = commit(dir, 'rename')

    await expect(repoFileDiff(dir, sha, 'before.txt')).resolves.toEqual({
      oldContent: 'same content', newContent: '', isBinary: false,
    })
    await expect(repoFileDiff(dir, sha, 'after.txt')).resolves.toEqual({
      oldContent: '', newContent: 'same content', isBinary: false,
    })
  })
})
