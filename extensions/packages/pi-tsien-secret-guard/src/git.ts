import { execFileSync } from "node:child_process";

/**
 * 会把 git 指向"另一个仓库"的环境变量。
 *
 * 产品级修复：hook 里扫的是调用方给的 cwd，不能因为外层 hook 导出的 GIT_DIR 而改变。
 * 在 linked worktree 里跑 pre-commit / pre-push 时，git 会导出
 * GIT_DIR=<主仓>/.git/worktrees/<名字>（以及 GIT_INDEX_FILE 等），这些变量的优先级高于 cwd，
 * 于是本进程的 git 子进程会去操作主仓而不是我们要扫的目录。
 * 具体后果实测过：hook 里的测试代码 `git init` 一个临时仓库，实际改的是主仓 .git/config
 * （core.bare=true、user.name=t），临时目录根本没有仓库——而断言读 rev-parse 还全都通过。
 * 所以凡是选择仓库/索引/对象库/配置的变量，一律不往下传。
 */
export const REPOSITORY_SELECTION_VARS = [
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
] as const;

/** 子进程要用的环境：去掉上面那些会改写仓库选择的变量，其余保持原样（PATH、SSH_* 等照旧）。 */
export function gitChildEnv(env: NodeJS.ProcessEnv = process.env): NodeJS.ProcessEnv {
  const childEnv: NodeJS.ProcessEnv = { ...env };
  for (const name of REPOSITORY_SELECTION_VARS) delete childEnv[name];
  return childEnv;
}

export interface DiffScope {
  /** 描述这次扫描的范围，仅用于日志 */
  label: string;
  diff: string;
}

/** 多 ref 场景的扫描范围：每个 ref 一份 diff，按需产出，不拼接。 */
export interface DiffScopeChunks {
  label: string;
  /** 惰性产出每一份 diff，调用方扫完一份即可丢弃，堆占用只与单份大小相关 */
  chunks: () => Iterable<string>;
  /** 区间数量，用于日志（不生成 diff 就能知道有几个 ref） */
  count: number;
}

/** patch = 带内容的完整 diff；names = 只要改动的文件名（配置层守护用） */
export type DiffMode = "patch" | "names";

/**
 * 读 diff 失败时必须让调用方知道：静默返回空字符串会让「没读到」看起来像「没命中」，
 * 一次推送里只要有一个 ref 读失败，就等于悄悄漏扫了那个 ref。
 */
export class GitReadError extends Error {
  constructor(
    readonly args: string[],
    readonly cause?: unknown,
  ) {
    const reason = cause instanceof Error ? cause.message : String(cause ?? "未知原因");
    super(`读取 git 内容失败（git ${args.join(" ")}）：${reason}`);
    this.name = "GitReadError";
  }
}

/** 单份 patch 的缓冲区上限。最大的 legacy ref 实测约 57MB，留足余量。 */
const PATCH_MAX_BUFFER = 256 * 1024 * 1024;
const DEFAULT_MAX_BUFFER = 64 * 1024 * 1024;

function run(cwd: string, args: string[], maxBuffer = DEFAULT_MAX_BUFFER): string {
  return execFileSync("git", args, {
    cwd,
    // 仓库由 cwd 决定，不能让外层 hook 继承来的 GIT_DIR 抢走（见 REPOSITORY_SELECTION_VARS）。
    env: gitChildEnv(),
    encoding: "utf8",
    maxBuffer,
    stdio: ["ignore", "pipe", "ignore"],
  });
}

/** 允许失败的可选查询（当前仓库有无、user.name 之类），失败即当作没有。 */
function tryRun(cwd: string, args: string[]): string | undefined {
  try {
    return run(cwd, args);
  } catch {
    return undefined;
  }
}

/** 待扫描内容必须读到，读不到就报错阻断，不能当成干净的。 */
function readRun(cwd: string, args: string[], maxBuffer?: number): string {
  try {
    return run(cwd, args, maxBuffer);
  } catch (error: unknown) {
    throw new GitReadError(args, error);
  }
}

function splitLines(raw: string): string[] {
  return raw.split("\n").map((line) => line.trim()).filter(Boolean);
}

export function isGitRepo(cwd: string): boolean {
  return tryRun(cwd, ["rev-parse", "--is-inside-work-tree"])?.trim() === "true";
}

const PATCH_FLAGS = ["--unified=1", "--no-color", "--no-ext-diff"];
const NAME_FLAGS = ["--name-only", "--no-color"];

/** 暂存区相对 HEAD 的新增内容（pre-commit 与手动扫描都用它）。 */
export function readStagedDiff(cwd: string): DiffScope {
  const args = ["diff", "--cached", ...PATCH_FLAGS, "--diff-filter=ACMR", "--"];
  return { label: "暂存区", diff: readRun(cwd, args, PATCH_MAX_BUFFER) };
}

/** 暂存区里改动的文件名（配置层守护只需要文件名，不需要 patch 正文）。 */
export function readStagedFileNames(cwd: string): string[] {
  const args = ["diff", "--cached", ...NAME_FLAGS, "--diff-filter=ACMR", "--"];
  return splitLines(readRun(cwd, args));
}

/**
 * 一段待扫描的区间。
 * - range：两个提交之间的内容（普通增量推送）
 * - log：某个提交上尚未进入任何远程分支的内容（新 ref / 没有上游）
 */
type RangeSpec =
  | { kind: "range"; from: string; to: string }
  | { kind: "log"; sha: string };

interface UnpushedPlan {
  label: string;
  specs: RangeSpec[];
}

function specArgs(spec: RangeSpec, mode: DiffMode): string[] {
  const flags = mode === "patch" ? PATCH_FLAGS : NAME_FLAGS;
  if (spec.kind === "range") return ["diff", ...flags, spec.from, spec.to, "--"];
  return mode === "patch"
    ? ["log", "-p", "--format=", ...flags, spec.sha, "--not", "--remotes"]
    : ["log", "--format=", ...NAME_FLAGS, spec.sha, "--not", "--remotes"];
}

interface PushRange {
  localRef: string;
  localSha: string;
  remoteSha: string;
}

function parsePushRanges(stdin?: string): PushRange[] {
  return (stdin ?? "")
    .split(/\r?\n/)
    .map((line) => line.trim().split(/\s+/))
    .filter((parts) => parts.length === 4)
    .map(([localRef, localSha, , remoteSha]) => ({ localRef, localSha, remoteSha }));
}

/**
 * 算出这次推送要扫哪些区间。一次推送可能带上百个 ref，
 * 这里只解析区间，不生成 diff —— 真正取内容由调用方惰性进行。
 */
function planUnpushed(cwd: string, stdin?: string): UnpushedPlan {
  const ranges = parsePushRanges(stdin).filter((range) => !/^0+$/.test(range.localSha));
  if (ranges.length > 0) {
    const labels = new Set(ranges.map((range) => range.localRef));
    return {
      label: `待推送提交（${labels.size} 个 ref）`,
      specs: ranges.map((range) =>
        /^0+$/.test(range.remoteSha)
          ? { kind: "log", sha: range.localSha }
          : { kind: "range", from: range.remoteSha, to: range.localSha },
      ),
    };
  }

  const upstream = tryRun(cwd, ["rev-parse", "--abbrev-ref", "--symbolic-full-name", "@{upstream}"])?.trim();
  if (upstream) {
    return {
      label: `${upstream}..HEAD`,
      specs: [{ kind: "range", from: upstream, to: "HEAD" }],
    };
  }
  return {
    label: "所有未进远程分支的提交",
    specs: [{ kind: "log", sha: "HEAD" }],
  };
}

/**
 * 尚未推送的提交内容，按 ref 分开产出。
 * 逐个 ref 独立扫描（各自算 maxLines 预算），不把上百份 patch 拼成一个字符串——
 * 那个写法会把整个仓库的 patch 常驻在堆里，迁移仓库 117 个 ref 时 8GB 也扛不住。
 */
export function readUnpushedDiffChunks(cwd: string, stdin?: string): DiffScopeChunks {
  const plan = planUnpushed(cwd, stdin);
  return {
    label: plan.label,
    count: plan.specs.length,
    chunks: function* () {
      for (const spec of plan.specs) {
        // 读失败直接抛错（fail closed），而不是跳过一个 ref 继续报“通过”。
        const chunk = readRun(cwd, specArgs(spec, "patch"), PATCH_MAX_BUFFER);
        if (chunk) yield chunk;
      }
    },
  };
}

/** 这次推送涉及的改动文件名（只看文件名，不读 patch 正文）。 */
export function readUnpushedFileNames(cwd: string, stdin?: string): string[] {
  const plan = planUnpushed(cwd, stdin);
  const names = new Set<string>();
  for (const spec of plan.specs) {
    // 文件名也要读到；少一个 ref 的文件名就可能漏掉「私有配置被提交」这类守护。
    const raw = readRun(cwd, specArgs(spec, "names"));
    for (const name of splitLines(raw)) names.add(name);
  }
  return [...names];
}

/** 全部未推送内容拼成一个字符串。仅保留给需要整体文本的调用方（小仓库/人工查看）。 */
export function readUnpushedDiff(cwd: string, stdin?: string): DiffScope {
  const scope = readUnpushedDiffChunks(cwd, stdin);
  const diffs: string[] = [];
  for (const chunk of scope.chunks()) diffs.push(chunk);
  return { label: scope.label, diff: diffs.join("\n") };
}

/** 当前仓库 git 用户信息里的名字，用来识别“自己的本机路径”。 */
export function gitUserNames(cwd: string): string[] {
  const email = tryRun(cwd, ["config", "user.email"])?.trim() ?? "";
  const name = tryRun(cwd, ["config", "user.name"])?.trim() ?? "";
  const out = new Set<string>();
  if (email.includes("@")) out.add(email.split("@")[0].toLowerCase());
  if (name) out.add(name.toLowerCase());
  return [...out];
}

/** git 自己认的 hooks 目录（不受 core.hooksPath 影响时的真实位置）。 */
export function repoHooksDir(cwd: string): string | undefined {
  const commonDir = tryRun(cwd, ["rev-parse", "--git-common-dir"])?.trim();
  if (!commonDir) return undefined;
  return `${commonDir.replace(/\/+$/, "")}/hooks`;
}