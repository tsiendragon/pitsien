/**
 * Isolated `git` runner for dashboard backend tests.
 *
 * Problem: `GIT_DIR` beats `-C`. A test that runs `git -C <tmp> config user.name T`
 * in a process that inherited `GIT_DIR` writes the *caller's* repo config, and
 * `git -C <tmp> checkout -qb side` creates the branch there. That is how this
 * checkout ended up with `core.bare=true`, `user.name=T`, `user.email=t@t` and a
 * `side` branch while every test looked hermetic.
 *
 * Fix: every test-side git call goes through `sandbox.git(dir, ...args)`, which
 *
 * - drops the inherited repository-selection variables (`GIT_DIR`, `GIT_WORK_TREE`,
 *   `GIT_INDEX_FILE`, `GIT_OBJECT_DIRECTORY`, `GIT_COMMON_DIR`, ...);
 * - pins `HOME`, `GIT_CONFIG_GLOBAL` and `GIT_CONFIG_NOSYSTEM` to a throwaway HOME,
 *   so no user/system config can redirect anything;
 * - stops repository discovery at the sandbox root with `GIT_CEILING_DIRECTORIES`,
 *   so a missing `.git` can never resolve to the surrounding checkout;
 * - always passes `-C dir` explicitly and never uses `cwd` for selection.
 */
import { execFileSync } from 'node:child_process'
import { mkdirSync, mkdtempSync, realpathSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { gitEnv } from '../../git-env.js'

/** Inherited variables that select a repository or its config, bypassing `-C`. */
export interface GitSandbox {
  /** Sandbox root; every repo and the fake HOME live below it. */
  readonly root: string
  /** Environment for any child process that may run git itself. */
  readonly env: NodeJS.ProcessEnv
  /** Creates (once) an empty directory below `root` and returns its path. */
  dir(name: string): string
  /** Runs `git -C dir ...` in the isolated environment and returns stdout. */
  git(dir: string, ...args: string[]): string
  /** Removes the sandbox; safe to call twice. */
  cleanup(): void
}

/**
 * Creates a sandbox whose HOME sits *inside* it, so `GIT_CONFIG_GLOBAL` and
 * `GIT_CEILING_DIRECTORIES` both point at a path that cannot be the caller's repo.
 */
export function createGitSandbox(): GitSandbox {
  const root = realpathSync(mkdtempSync(join(tmpdir(), 'pidash-git-sandbox-')))
  const home = join(root, 'home')
  mkdirSync(home, { recursive: true })
  const globalConfig = join(home, '.gitconfig')
  writeFileSync(globalConfig, '')
  const env = gitEnv(process.env, {
    HOME: home,
    USERPROFILE: home,
    XDG_CONFIG_HOME: join(home, '.config'),
    GIT_CONFIG_GLOBAL: globalConfig,
    GIT_CONFIG_NOSYSTEM: '1',
    GIT_CEILING_DIRECTORIES: root,
    GIT_TERMINAL_PROMPT: '0',
    GIT_AUTHOR_DATE: '2001-02-03T04:05:06Z',
    GIT_COMMITTER_DATE: '2001-02-03T04:05:06Z',
  })
  const created = new Set<string>()
  return {
    root,
    env,
    dir(name: string): string {
      const path = join(root, name)
      if (!created.has(path)) { mkdirSync(path, { recursive: true }); created.add(path) }
      return path
    },
    git(dir: string, ...args: string[]): string {
      return execFileSync('git', ['-C', dir, ...args], { encoding: 'utf8', env, stdio: ['ignore', 'pipe', 'pipe'] })
    },
    cleanup(): void {
      created.clear()
      rmSync(root, { recursive: true, force: true })
    },
  }
}