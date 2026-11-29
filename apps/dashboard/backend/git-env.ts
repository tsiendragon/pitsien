/**
 * Environment for every `git` child process the dashboard spawns.
 *
 * `GIT_DIR`, `GIT_WORK_TREE` and friends override both `-C` and an explicit path
 * argument, so a dashboard started from a git hook (`pre-commit`, `pre-push`) would
 * otherwise answer every repository query for the hook's repo: `repoStatus(<tmp>)`
 * reports the wrong branch, and `git -C <tmp> config x y` (tests) writes into the
 * hook's config. Dropping the variables makes `-C` the only selector.
 */

/** Inherited variables that pick a repository or its config ahead of `-C`. */
const REPOSITORY_SELECTION_VARS = [
  'GIT_DIR',
  'GIT_WORK_TREE',
  'GIT_COMMON_DIR',
  'GIT_INDEX_FILE',
  'GIT_OBJECT_DIRECTORY',
  'GIT_ALTERNATE_OBJECT_DIRECTORIES',
  'GIT_NAMESPACE',
  'GIT_PREFIX',
  'GIT_CONFIG',
  'GIT_CONFIG_PARAMETERS',
]

/** Copy of `env` without the repository-selection variables, plus `overrides`. */
export function gitEnv(env: NodeJS.ProcessEnv = process.env, overrides: NodeJS.ProcessEnv = {}): NodeJS.ProcessEnv {
  const result: NodeJS.ProcessEnv = { ...env }
  for (const name of REPOSITORY_SELECTION_VARS) delete result[name]
  return Object.assign(result, overrides)
}