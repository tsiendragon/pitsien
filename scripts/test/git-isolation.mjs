/**
 * Isolated `git` environment for tests that create repositories in temp directories.
 *
 * Problem: `GIT_DIR` wins over both `-C` and the working directory. When the suite runs from a
 * git hook (`pre-commit`, `pre-push`) inside a linked worktree, the hook exports
 * `GIT_DIR=<main checkout>/.git/worktrees/<name>` (plus `GIT_INDEX_FILE`). A test that then runs
 * `git init` or `git config user.name T` in its own temp directory writes the *main checkout's*
 * `.git/config` instead (`core.bare=true`, the test's user identity), and the temp directory ends
 * up with no repository at all while every assertion that reads `git rev-parse` still passes.
 *
 * Fix: test-side git calls run through `runGit(dir, args, env)` with an environment from
 * `isolatedGitEnv({ home })`, which
 *
 * - drops the inherited repository-selection variables (`GIT_DIR`, `GIT_WORK_TREE`, ...);
 * - pins `HOME`, `GIT_CONFIG_GLOBAL` and `GIT_CONFIG_NOSYSTEM` to a throwaway HOME below the
 *   sandbox, so no user or system config can redirect anything;
 * - stops repository discovery at the sandbox root with `GIT_CEILING_DIRECTORIES`, so a missing
 *   `.git` can never resolve to the surrounding checkout;
 * - passes `-C dir` explicitly and never selects a repository through `cwd`.
 *
 * Tests whose subject spawns git itself (a package manager, a CLI script) install the same
 * isolation into `process.env` with `installProcessGitEnv(env)`, because those children read the
 * process environment rather than the arguments the test passed to git.
 */
import { execFileSync } from "node:child_process";
import { existsSync, mkdirSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";

/** Inherited variables that select a repository, its config or its object store ahead of `-C`. */
export const repositorySelectionVariables = [
	"GIT_DIR",
	"GIT_WORK_TREE",
	"GIT_COMMON_DIR",
	"GIT_INDEX_FILE",
	"GIT_OBJECT_DIRECTORY",
	"GIT_ALTERNATE_OBJECT_DIRECTORIES",
	"GIT_NAMESPACE",
	"GIT_PREFIX",
	"GIT_CONFIG",
	"GIT_CONFIG_PARAMETERS",
];

/** Keys `isolatedGitEnv` pins; `installProcessGitEnv` restores exactly these. */
const pinnedVariables = [
	"HOME",
	"USERPROFILE",
	"XDG_CONFIG_HOME",
	"GIT_CONFIG_GLOBAL",
	"GIT_CONFIG_NOSYSTEM",
	"GIT_CEILING_DIRECTORIES",
	"GIT_TERMINAL_PROMPT",
];

/**
 * Environment for a git child process that may only see the sandbox below `home`.
 *
 * `home` is created when missing and holds the empty global config. Repository discovery stops at
 * `ceiling`, which defaults to the parent of `home`, so callers keep tmp repo directories next to
 * the fake HOME (`<sandbox>/home`, `<sandbox>/repo`).
 */
export function isolatedGitEnv({ home, baseEnv = process.env, ceiling = dirname(home) }) {
	const env = { ...baseEnv };
	for (const name of repositorySelectionVariables) delete env[name];
	mkdirSync(home, { recursive: true });
	const globalConfig = join(home, ".gitconfig");
	if (!existsSync(globalConfig)) writeFileSync(globalConfig, "");
	return Object.assign(env, {
		HOME: home,
		USERPROFILE: home,
		XDG_CONFIG_HOME: join(home, ".config"),
		GIT_CONFIG_GLOBAL: globalConfig,
		GIT_CONFIG_NOSYSTEM: "1",
		GIT_CEILING_DIRECTORIES: ceiling,
		GIT_TERMINAL_PROMPT: "0",
	});
}

/** Runs `git -C directory args` in `env` and returns stdout unchanged. Throws on a non-zero exit. */
export function runGit(directory, args, env) {
	return execFileSync("git", ["-C", directory, ...args], {
		encoding: "utf8",
		env,
		stdio: ["ignore", "pipe", "pipe"],
	});
}

/**
 * Applies the isolation in `env` to `process.env`, for tests whose subject spawns git itself.
 * Returns a function that restores every touched key.
 */
export function installProcessGitEnv(env) {
	const touched = [...repositorySelectionVariables, ...pinnedVariables];
	const saved = new Map(touched.filter((name) => name in process.env).map((name) => [name, process.env[name]]));
	for (const name of repositorySelectionVariables) delete process.env[name];
	for (const name of pinnedVariables) {
		if (env[name] === undefined) delete process.env[name];
		else process.env[name] = env[name];
	}
	return () => {
		for (const name of touched) {
			const value = saved.get(name);
			if (value === undefined) delete process.env[name];
			else process.env[name] = value;
		}
	};
}