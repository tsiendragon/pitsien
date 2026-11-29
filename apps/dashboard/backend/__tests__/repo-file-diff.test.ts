import { execFileSync } from 'child_process'
import { mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'fs'
import os from 'os'
import path from 'path'
import { afterEach, describe, expect, it } from 'vitest'
import { repoCommit, repoFileDiff } from '../repos/git.js'

const dirs: string[] = []

afterEach(() => {
  for (const dir of dirs.splice(0)) rmSync(dir, { recursive: true, force: true })
})

function makeRepo(): string {
  const dir = mkdtempSync(path.join(os.tmpdir(), 'repo-file-diff-'))
  dirs.push(dir)
  execFileSync('git', ['init', '-q', dir])
  execFileSync('git', ['-C', dir, 'config', 'user.name', 'Test'])
  execFileSync('git', ['-C', dir, 'config', 'user.email', 'test@example.com'])
  return dir
}

function commit(dir: string, message: string): string {
  execFileSync('git', ['-C', dir, 'add', '.'])
  execFileSync('git', ['-C', dir, 'commit', '-qm', message])
  return execFileSync('git', ['-C', dir, 'rev-parse', 'HEAD'], { encoding: 'utf8' }).trim()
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
    execFileSync('git', ['-C', dir, 'rm', '-q', 'gone.txt'])
    const sha = commit(dir, 'delete')

    await expect(repoFileDiff(dir, sha, 'gone.txt')).resolves.toEqual({
      oldContent: 'old line', newContent: '', isBinary: false,
    })
  })

  it('uses the first parent for a two-parent merge', async () => {
    const dir = makeRepo()
    writeFileSync(path.join(dir, 'base.txt'), 'base\n')
    commit(dir, 'base')
    execFileSync('git', ['-C', dir, 'checkout', '-qb', 'side'])
    writeFileSync(path.join(dir, 'side.txt'), 'side\n')
    commit(dir, 'side change')
    execFileSync('git', ['-C', dir, 'checkout', '-q', '-'])
    writeFileSync(path.join(dir, 'main.txt'), 'main\n')
    commit(dir, 'main change')
    execFileSync('git', ['-C', dir, 'merge', '-q', '--no-ff', 'side', '-m', 'merge'])
    const sha = execFileSync('git', ['-C', dir, 'rev-parse', 'HEAD'], { encoding: 'utf8' }).trim()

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
    execFileSync('git', ['-C', dir, 'mv', 'before.txt', 'after.txt'])
    const sha = commit(dir, 'rename')

    await expect(repoFileDiff(dir, sha, 'before.txt')).resolves.toEqual({
      oldContent: 'same content', newContent: '', isBinary: false,
    })
    await expect(repoFileDiff(dir, sha, 'after.txt')).resolves.toEqual({
      oldContent: '', newContent: 'same content', isBinary: false,
    })
  })
})
