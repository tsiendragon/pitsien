import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { chmodSync, cpSync, existsSync, mkdirSync, mkdtempSync, readFileSync, renameSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";

import { isolatedGitEnv, runGit } from "../../../../scripts/test/git-isolation.mjs";
import { repoHookScript } from "../src/hook-shim.ts";

const repoRoot = resolve(dirname(fileURLToPath(import.meta.url)), "../../../..");
const hookPath = join(repoRoot, ".husky", "pre-push");
const ZERO_SHA = "0".repeat(40);
/** 40 位以上、混合字符类的高熵串：规则层的 high_entropy 必然命中；本行为测试假数据。 */
const SUSPICIOUS = "Zx8Qw3Er7Ty1Ui5Op9As2Df4Gh6Jk0Lm3Nb7Vc1Xz5Qw9Er2"; // secret-guard:allow

interface Sandbox {
  root: string;
  repo: string;
  env: NodeJS.ProcessEnv;
  cleanup: () => void;
}

/**
 * 临时仓库按真实布局搭：`.husky/pre-push` 从本仓库原样复制，
 * CLI 放在 `extensions/packages/pi-tsien-secret-guard/src/cli.ts`，
 * `extensions/node_modules` 指向本仓库已安装的依赖（模拟 npm install 之后的状态）。
 * 这样钩子里的相对路径必须是完整的、能自己找到运行的。
 */
function makeSandbox(options: { installRunner: boolean }): Sandbox {
  const root = mkdtempSync(join(tmpdir(), "secret-guard-hook-"));
  const repo = join(root, "repo");
  const home = join(root, "home");
  mkdirSync(repo, { recursive: true });
  mkdirSync(join(repo, ".husky"), { recursive: true });
  cpSync(hookPath, join(repo, ".husky", "pre-push"));
  chmodSync(join(repo, ".husky", "pre-push"), 0o755);
  const pkgDir = join(repo, "extensions", "packages", "pi-tsien-secret-guard");
  mkdirSync(pkgDir, { recursive: true });
  cpSync(join(repoRoot, "extensions", "packages", "pi-tsien-secret-guard", "src"), join(pkgDir, "src"), {
    recursive: true,
  });
  cpSync(join(repoRoot, "extensions", "packages", "pi-tsien-secret-guard", "package.json"), join(pkgDir, "package.json"));
  if (options.installRunner) {
    const installed = join(repoRoot, "extensions", "node_modules");
    assert.ok(existsSync(installed), "跑本测试前提：extensions/node_modules 已安装（tsx）");
    symlinkSync(installed, join(repo, "extensions", "node_modules"), "dir");
  }
  const env = isolatedGitEnv({ home });
  runGit(repo, ["init", "-q", "--initial-branch=main"], env);
  runGit(repo, ["config", "user.email", "test@example.com"], env);
  runGit(repo, ["config", "user.name", "Test"], env);
  // 只留规则层，避开 AI 复核的随机性：高熵串必然阻断。
  writeFileSync(join(repo, ".secret-guard.json"), `${JSON.stringify({ aiReview: false }, null, 2)}\n`);
  return { root, repo, env, cleanup: () => rmSync(root, { recursive: true, force: true }) };
}

function runHook(sandbox: Sandbox, stdin: string, extraEnv: NodeJS.ProcessEnv = {}) {
  try {
    const stdout = execFileSync(join(sandbox.repo, ".husky", "pre-push"), [], {
      cwd: sandbox.repo,
      env: { ...sandbox.env, ...extraEnv },
      input: stdin,
      encoding: "utf8",
      stdio: ["pipe", "pipe", "pipe"],
    });
    return { code: 0, stdout, stderr: "" };
  } catch (error: unknown) {
    const err = error as { status?: number; stdout?: string; stderr?: string };
    return { code: err.status ?? -1, stdout: err.stdout ?? "", stderr: err.stderr ?? "" };
  }
}

/** 造一个提交并返回它的 sha。 */
function commit(sandbox: Sandbox, path: string, content: string): string {
  writeFileSync(join(sandbox.repo, path), content);
  runGit(sandbox.repo, ["add", "--", path], sandbox.env);
  runGit(sandbox.repo, ["commit", "-qm", `add ${path}`], sandbox.env);
  return runGit(sandbox.repo, ["rev-parse", "HEAD"], sandbox.env).trim();
}

function pushRange(sha: string, localRef = "refs/heads/main"): string {
  return `${localRef} ${sha} ${localRef} ${ZERO_SHA}\n`;
}

test("受版本管理的 .husky/pre-push 与生成器一致、可执行、不含绝对路径", () => {
  assert.equal(readFileSync(hookPath, "utf8"), repoHookScript("pre-push"), "改了生成器就要重新生成 .husky/pre-push");
  runGit(repoRoot, ["ls-files", "--error-unmatch", ".husky/pre-push"], process.env);
  const mode = runGit(repoRoot, ["ls-files", "-s", "--", ".husky/pre-push"], process.env).split(" ")[0];
  assert.equal(mode, "100755", ".husky/pre-push 必须以可执行位入库");
  const content = readFileSync(hookPath, "utf8");
  for (const absolute of ["/home/", "/Users/", "/root/", "/opt/", "/mnt/", "C:\\Users", "monorepo-migration"]) {
    assert.ok(!content.includes(absolute), `.husky/pre-push 不得包含 ${absolute}`);
  }
  // CLI 必须相对仓库根解析，而不是写死某个 worktree
  assert.match(content, /extensions\/packages\/pi-tsien-secret-guard\/src\/cli\.ts/);
  // 逃生口只能来自显式环境变量，不能在脚本里无条件跳过
  assert.equal(content.match(/^if \[ "\$SECRET_GUARD_DISABLE" = "1" \]; then$/gm)?.length, 1);
});

test("受版本管理的 .husky/pre-commit 以生成器为闸门并保留原检查", () => {
  const path = join(repoRoot, ".husky", "pre-commit");
  const content = readFileSync(path, "utf8");
  const gate = repoHookScript("pre-commit");
  const original = runGit(repoRoot, ["show", "HEAD:.husky/pre-commit"], process.env);
  // 闸门本身可能已入库（HEAD 版本以闸门开头），此时先剥离再比较，避免「闸门 + 闸门 + 正文」的期望值。
  const tail = original.startsWith(gate) ? original.slice(gate.length) : original.slice("#!/bin/sh\n\n".length);
  assert.equal(content, gate + tail, ".husky/pre-commit 必须是生成器闸门加原检查正文");
  runGit(repoRoot, ["ls-files", "--error-unmatch", ".husky/pre-commit"], process.env);
  const mode = runGit(repoRoot, ["ls-files", "-s", "--", ".husky/pre-commit"], process.env).split(" ")[0];
  assert.equal(mode, "100755", ".husky/pre-commit 必须以可执行位入库");
  for (const absolute of ["/home/", "/Users/", "/root/", "/opt/", "/mnt/", "C:\\Users"]) {
    assert.ok(!content.includes(absolute), `.husky/pre-commit 不得包含 ${absolute}`);
  }
  assert.match(content, /npm run check/);
  assert.equal(content.match(/^if \[ "\$SECRET_GUARD_DISABLE" = "1" \]; then$/gm)?.length, 1);
  assert.equal(content.match(/SECRET_GUARD_DISABLE/g)?.length, 1, "变量名只出现在唯一的逃生口");
});

test("干净推送范围：无绝对路径也能找到运行器并 exit 0", () => {
  const sandbox = makeSandbox({ installRunner: true });
  try {
    const sha = commit(sandbox, "ok.txt", "nothing secret here\n");
    const result = runHook(sandbox, pushRange(sha));
    assert.equal(result.code, 0, `stderr: ${result.stderr}`);
  } finally {
    sandbox.cleanup();
  }
});

test("含高熵串的推送 ref 被拦下 exit 1", () => {
  const sandbox = makeSandbox({ installRunner: true });
  try {
    const sha = commit(sandbox, "leak.js", `export const apiKey = "${SUSPICIOUS}";\n`);
    const result = runHook(sandbox, pushRange(sha));
    assert.equal(result.code, 1, `stdout: ${result.stdout}\nstderr: ${result.stderr}`);
    assert.match(result.stderr, /已阻止推送|敏感信息/);
  } finally {
    sandbox.cleanup();
  }
});

test("找不到运行器时 exit 1 并说明修法", () => {
  const sandbox = makeSandbox({ installRunner: false });
  try {
    const sha = commit(sandbox, "ok.txt", "nothing secret here\n");
    const result = runHook(sandbox, pushRange(sha), {
      // 强制走「用户指定的运行器不存在」这一支，避免依赖本机 node 是否支持 TS。
      SECRET_GUARD_RUNNER: join(sandbox.root, "no-such-runner"),
    });
    assert.equal(result.code, 1);
    assert.match(result.stderr, /SECRET_GUARD_RUNNER/);
  } finally {
    sandbox.cleanup();
  }
});

test("仅显式 SECRET_GUARD_DISABLE=1 才放行", () => {
  const sandbox = makeSandbox({ installRunner: true });
  try {
    const sha = commit(sandbox, "leak.js", `export const apiKey = "${SUSPICIOUS}";\n`);
    assert.equal(runHook(sandbox, pushRange(sha)).code, 1);
    const disabled = runHook(sandbox, pushRange(sha), { SECRET_GUARD_DISABLE: "1" });
    assert.equal(disabled.code, 0);
    // 其它取值不算逃生口
    assert.equal(runHook(sandbox, pushRange(sha), { SECRET_GUARD_DISABLE: "true" }).code, 1);
  } finally {
    sandbox.cleanup();
  }
});

test("真实 git push 会走到 .husky/pre-push（core.hooksPath=.husky）", () => {
  const sandbox = makeSandbox({ installRunner: true });
  try {
    const remote = join(sandbox.root, "remote.git");
    execFileSync("git", ["init", "-q", "--bare", remote], { env: sandbox.env, stdio: "ignore" });
    runGit(sandbox.repo, ["remote", "add", "origin", remote], sandbox.env);
    runGit(sandbox.repo, ["config", "core.hooksPath", ".husky"], sandbox.env);

    const clean = commit(sandbox, "ok.txt", "nothing secret here\n");
    runGit(sandbox.repo, ["push", "-q", "--dry-run", "origin", `${clean}:refs/heads/main`], sandbox.env);

    const leaky = commit(sandbox, "leak.js", `export const apiKey = "${SUSPICIOUS}";\n`);
    assert.throws(
      () => runGit(sandbox.repo, ["push", "--dry-run", "origin", `${leaky}:refs/heads/leaky`], sandbox.env),
      (error: unknown) => {
        const err = error as { status?: number; stderr?: string };
        assert.equal(err.status, 1);
        assert.match(String(err.stderr), /已阻止推送|敏感信息/);
        return true;
      },
      "推送含高熵串的提交必须被 pre-push 拦下",
    );

    // 反面证据：移走 .husky/pre-push 后同样的推送直接通过，说明拦住它的正是这个钩子。
    renameSync(join(sandbox.repo, ".husky", "pre-push"), join(sandbox.repo, ".husky", "pre-push.off"));
    runGit(sandbox.repo, ["push", "-q", "--dry-run", "origin", `${leaky}:refs/heads/leaky`], sandbox.env);
  } finally {
    sandbox.cleanup();
  }
});

test("install-hooks --repo：无 core.hooksPath 时装到 .git/hooks 且能自己找到 CLI", () => {
  const sandbox = makeSandbox({ installRunner: true });
  try {
    // 先在没装钩子时造出提交（否则 pre-commit 也会拦住这个高熵串，导致测不到 pre-push）
    const leaky = commit(sandbox, "leak.js", `export const apiKey = "${SUSPICIOUS}";\n`);
    // 再跑一遍仓库里的真实 CLI 安装（非 husky 仓库走 .git/hooks 分支）
    const cli = join(sandbox.repo, "extensions", "packages", "pi-tsien-secret-guard", "src", "cli.ts");
    const stdout = execFileSync(join(sandbox.repo, "extensions", "node_modules", ".bin", "tsx"), [cli, "install-hooks", "--repo"], {
      cwd: sandbox.repo,
      env: sandbox.env,
      encoding: "utf8",
      stdio: ["ignore", "pipe", "pipe"],
    });
    assert.match(stdout, /\.git\/hooks\/pre-push/);
    const installed = readFileSync(join(sandbox.repo, ".git", "hooks", "pre-push"), "utf8");
    // 装出来的钩子优先用仓库内相对路径，安装期绝对路径只是兼容全局安装的兜底
    assert.match(installed, /\$REPO_ROOT\/extensions\/packages\/pi-tsien-secret-guard\/src\/cli\.ts/);

    const result = runHook(sandbox, pushRange(leaky));
    assert.equal(result.code, 1, `stderr: ${result.stderr}`);
  } finally {
    sandbox.cleanup();
  }
});

test("install-hooks --repo 在 husky 仓库里不覆盖受版本管理的钩子", () => {
  const sandbox = makeSandbox({ installRunner: true });
  try {
    runGit(sandbox.repo, ["config", "core.hooksPath", ".husky"], sandbox.env);
    const before = readFileSync(join(sandbox.repo, ".husky", "pre-push"), "utf8");
    const cli = join(sandbox.repo, "extensions", "packages", "pi-tsien-secret-guard", "src", "cli.ts");
    const stdout = execFileSync(join(sandbox.repo, "extensions", "node_modules", ".bin", "tsx"), [cli, "install-hooks", "--repo"], {
      cwd: sandbox.repo,
      env: sandbox.env,
      encoding: "utf8",
      stdio: ["ignore", "pipe", "pipe"],
    });
    assert.match(stdout, /core\.hooksPath=\.husky/);
    assert.match(stdout, /hook-template/);
    assert.equal(readFileSync(join(sandbox.repo, ".husky", "pre-push"), "utf8"), before);
  } finally {
    sandbox.cleanup();
  }
});