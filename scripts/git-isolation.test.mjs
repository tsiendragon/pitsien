/**
 * Regression test for the git isolation helper (`scripts/test/git-isolation.mjs`).
 *
 * The bug it guards: git hooks of a linked worktree export `GIT_DIR` (and `GIT_INDEX_FILE`), and
 * `GIT_DIR` outranks both `cwd` and `-C`. A test that runs `git init` / `git config` in its own
 * temp directory therefore rewrites the *outer* checkout's `.git/config` (`core.bare = true` and
 * the test's user identity) while its own directory ends up without a repository — and every
 * assertion that only reads `git rev-parse` still passes.
 *
 * Everything here happens in `os.tmpdir()`: a throwaway outer repository, a linked worktree, and a
 * fake HOME next to them, so no real checkout, `$HOME` or `~/.pi` is touched.
 */
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { createHash } from "node:crypto";
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, realpathSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import {
	installProcessGitEnv,
	isolatedGitEnv,
	repositorySelectionVariables,
	runGit,
} from "./test/git-isolation.mjs";

const sha256 = (path) => createHash("sha256").update(readFileSync(path)).digest("hex");

/**
 * Outer repository at `<sandbox>/outer` with one commit and a linked worktree at
 * `<sandbox>/worktree`, plus a fake HOME at `<sandbox>/home` (a sibling, so the helper's default
 * `GIT_CEILING_DIRECTORIES` is the sandbox itself).
 */
function sandboxWithWorktree(t) {
	const sandbox = realpathSync(mkdtempSync(join(tmpdir(), "pi-git-isolation-")));
	t.after(() => rmSync(sandbox, { recursive: true, force: true }));
	const env = isolatedGitEnv({ home: join(sandbox, "home") });
	const outer = join(sandbox, "outer");
	const worktree = join(sandbox, "worktree");

	runGit(sandbox, ["init", "--quiet", "--initial-branch=main", outer], env);
	runGit(outer, ["config", "user.email", "outer@example.com"], env);
	runGit(outer, ["config", "user.name", "Outer"], env);
	runGit(outer, ["commit", "--quiet", "--allow-empty", "-m", "fixture"], env);
	runGit(outer, ["worktree", "add", "--quiet", "-b", "hook", worktree], env);

	const worktreesDir = join(outer, ".git", "worktrees");
	const [worktreeName] = readdirSync(worktreesDir);
	const worktreeGitDir = join(worktreesDir, worktreeName);
	assert.ok(existsSync(join(worktreeGitDir, "HEAD")), `expected a worktree git dir at ${worktreeGitDir}`);

	return {
		sandbox,
		env,
		outer,
		worktree,
		worktreeGitDir,
		outerConfig: join(outer, ".git", "config"),
		outerConfigSha: sha256(join(outer, ".git", "config")),
		worktreeHead: runGit(worktree, ["rev-parse", "HEAD"], env),
		/** Environment a pre-commit / pre-push hook of the linked worktree exports. */
		hookEnv: {
			...env,
			GIT_DIR: worktreeGitDir,
			GIT_INDEX_FILE: join(worktreeGitDir, "index"),
		},
	};
}

/** Runs `git <args>` in `cwd` like a test that never heard of the helper, returning exit code + stderr. */
function plainGit(cwd, args, env) {
	const result = spawnSync("git", args, { cwd, encoding: "utf8", env, stdio: ["ignore", "pipe", "pipe"] });
	return { status: result.status, stderr: result.stderr };
}

test("a hook-style GIT_DIR redirects plain git calls into the outer checkout", (t) => {
	const box = sandboxWithWorktree(t);
	const target = join(box.sandbox, "leaky");
	mkdirSync(target);

	const init = plainGit(target, ["init", "--quiet"], box.hookEnv);
	assert.equal(init.status, 0, `git init failed: ${init.stderr}`);
	const config = plainGit(target, ["config", "user.name", "Hooked"], box.hookEnv);
	assert.equal(config.status, 0, `git config failed: ${config.stderr}`);

	// The whole point: the temp directory gets no repository, the outer checkout gets rewritten.
	assert.equal(existsSync(join(target, ".git")), false);
	const after = sha256(box.outerConfig);
	assert.notEqual(after, box.outerConfigSha, "leaked GIT_DIR no longer rewrites the outer .git/config");
	assert.match(readFileSync(box.outerConfig, "utf8"), /^\s*bare = true$/m);
	assert.match(readFileSync(box.outerConfig, "utf8"), /name = Hooked/);
	// The worktree itself was left alone, so a HEAD-only assertion would still pass.
	assert.equal(runGit(box.worktree, ["rev-parse", "HEAD"], box.env), box.worktreeHead);
});

test("isolatedGitEnv drops inherited repository selection variables", (t) => {
	const box = sandboxWithWorktree(t);
	const saved = new Map();
	for (const name of repositorySelectionVariables) {
		saved.set(name, process.env[name]);
		process.env[name] = `/should/be/dropped/${name}`;
	}
	try {
		const env = isolatedGitEnv({ home: join(box.sandbox, "home2") });
		for (const name of repositorySelectionVariables) {
			assert.equal(env[name], undefined, `${name} must not survive into the isolated environment`);
			assert.equal(process.env[name], `/should/be/dropped/${name}`, "isolatedGitEnv must not mutate process.env");
		}
		assert.equal(env.GIT_CEILING_DIRECTORIES, box.sandbox);
		assert.equal(env.GIT_CONFIG_NOSYSTEM, "1");
	} finally {
		for (const [name, value] of saved) {
			if (value === undefined) delete process.env[name];
			else process.env[name] = value;
		}
	}
});

test("with a leaked GIT_DIR in the process environment, the helper only touches its own sandbox", (t) => {
	const box = sandboxWithWorktree(t);
	const saved = new Map(["GIT_DIR", "GIT_INDEX_FILE"].map((name) => [name, process.env[name]]));
	process.env.GIT_DIR = box.worktreeGitDir;
	process.env.GIT_INDEX_FILE = join(box.worktreeGitDir, "index");
	try {
		const env = isolatedGitEnv({ home: join(box.sandbox, "home") });
		const target = join(box.sandbox, "isolated");
		mkdirSync(target);

		runGit(target, ["init", "--quiet", "--initial-branch=main"], env);
		runGit(target, ["config", "user.email", "isolated@example.com"], env);
		runGit(target, ["config", "user.name", "Isolated"], env);
		runGit(target, ["commit", "--quiet", "--allow-empty", "-m", "isolated"], env);

		assert.equal(sha256(box.outerConfig), box.outerConfigSha, "outer .git/config must stay byte-identical");
		assert.equal(runGit(box.worktree, ["rev-parse", "HEAD"], env), box.worktreeHead);
		assert.equal(runGit(target, ["rev-parse", "--show-toplevel"], env).trim(), target);
		assert.match(readFileSync(join(target, ".git", "config"), "utf8"), /name = Isolated/);
	} finally {
		for (const [name, value] of saved) {
			if (value === undefined) delete process.env[name];
			else process.env[name] = value;
		}
	}
});

test("installProcessGitEnv isolates git children that read process.env, and restores it", (t) => {
	const box = sandboxWithWorktree(t);
	const target = join(box.sandbox, "child");
	mkdirSync(target);
	const env = isolatedGitEnv({ home: join(box.sandbox, "home") });

	process.env.GIT_DIR = box.worktreeGitDir;
	const restore = installProcessGitEnv(env);
	try {
		assert.equal(process.env.GIT_DIR, undefined);
		// A child that inherits process.env must now create its repository in `target`.
		const init = spawnSync("git", ["init", "--quiet"], { cwd: target, encoding: "utf8" });
		assert.equal(init.status, 0, init.stderr);
		spawnSync("git", ["config", "user.name", "Child"], { cwd: target, encoding: "utf8" });
		assert.match(readFileSync(join(target, ".git", "config"), "utf8"), /name = Child/);
	} finally {
		restore();
	}

	assert.equal(process.env.GIT_DIR, box.worktreeGitDir, "installProcessGitEnv must restore GIT_DIR");
	assert.equal(sha256(box.outerConfig), box.outerConfigSha);
	assert.equal(runGit(box.worktree, ["rev-parse", "HEAD"], box.env), box.worktreeHead);
});