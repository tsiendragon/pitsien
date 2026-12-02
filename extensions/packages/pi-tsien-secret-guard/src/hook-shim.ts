/**
 * 生成 git 钩子 shim 脚本。
 *
 * 为什么要模板而不是各处抄一份：
 * - 仓库若设置了 `core.hooksPath`（husky 的 `.husky`），git **只**执行那个目录里的钩子，
 *   `.git/hooks/pre-push` 永远不会被调用，闸门必须直接放进 `.husky`；
 * - 受版本管理的 `.husky/pre-push` 要能换机器、换 worktree 继续工作，所以脚本里
 *   **不能出现绝对 home 路径**，CLI 与运行器一律相对当前仓库根解析；
 * - `install-hooks` 装的钩子必须和 `.husky/pre-push` 是同一套行为，否则「装了却没拦」。
 *
 * 运行器解析顺序（两个入口一致）：
 *   $SECRET_GUARD_RUNNER → 本仓库 node_modules/.bin/tsx → PATH 里的 tsx
 *   → 支持 TypeScript 的 node → exit 1 并说明。
 */

export type HookKind = "pre-commit" | "pre-push";

export interface HookShimOptions {
  kind: HookKind;
  /** shebang 之后的注释行（给出这个文件从哪来、为什么这么写） */
  header: string[];
  /** CLI 候选路径（sh 表达式），按顺序取第一个存在的 */
  cliCandidates: string[];
  /** tsx 候选路径（sh 表达式），按顺序取第一个可执行的 */
  tsxCandidates: string[];
  /** 是否链式调用 `.git/hooks/<kind>` 里的原钩子（安装器会先备份） */
  chainRealHook: boolean;
  /** 闸门通过后是否立即退出；拼接仓库原有检查时设为 false */
  exitAfterGuard?: boolean;
}

const BACKUP_SUFFIX = ".before-secret-guard";

/** 受版本管理的 `.husky/<kind>`：只用相对仓库根的路径，不含任何绝对 home 路径。 */
export const repoCliCandidates = [
  '"$REPO_ROOT/extensions/packages/pi-tsien-secret-guard/src/cli.ts"',
  '"$REPO_ROOT/packages/pi-tsien-secret-guard/src/cli.ts"',
];

export function repoRunnerCandidates(): string[] {
  return [
    '"$REPO_ROOT/extensions/node_modules/.bin/tsx"',
    '"$REPO_ROOT/node_modules/.bin/tsx"',
    '"$(command -v tsx 2>/dev/null)"',
  ];
}

/**
 * 渲染钩子脚本。正文刻意避免 `${...}` 形式，保持纯 POSIX sh，
 * 也让这段模板能被 TypeScript 字符串原样表达。
 */
export function renderHookShim(options: HookShimOptions): string {
  const { kind } = options;
  const scope = kind === "pre-push" ? "推送前" : "提交前";
  const skipMessage =
    kind === "pre-push"
      ? `secret-guard：SECRET_GUARD_DISABLE=1，已跳过本次${scope}检查。`
      : "secret-guard：已按显式配置跳过本次提交前检查。";
  const lines: string[] = ["#!/bin/sh"];
  for (const line of options.header) lines.push(line === "" ? "#" : `# ${line}`);
  lines.push(
    "",
    'if [ "$SECRET_GUARD_DISABLE" = "1" ]; then',
    `  echo "${skipMessage}" >&2`,
    "  exit 0",
    "fi",
    "",
    "# 仓库根从 git 拿，不假设本文件装在哪层目录。",
    'REPO_ROOT=$(git rev-parse --show-toplevel 2>/dev/null)',
    'if [ -z "$REPO_ROOT" ]; then',
    `  echo "secret-guard：不在 git 仓库内，无法定位 CLI；本次${scope}检查已拦下。" >&2`,
    "  exit 1",
    "fi",
    "",
    'SG_CLI=""',
    `for sg_candidate in ${options.cliCandidates.join(" ")}; do`,
    '  if [ -f "$sg_candidate" ]; then SG_CLI="$sg_candidate"; break; fi',
    "done",
    'if [ -z "$SG_CLI" ]; then',
    `  echo "secret-guard：找不到 secret-guard CLI（相对仓库根：extensions/packages/pi-tsien-secret-guard/src/cli.ts）；本次${scope}检查已拦下。" >&2`,
    '  echo "  仓库根：$REPO_ROOT" >&2',
    "  exit 1",
    "fi",
    "",
    "# 运行器解析顺序：SECRET_GUARD_RUNNER → 本仓库 tsx → PATH 里的 tsx → 支持 TS 的 node。",
    'SG_RUNNER=""',
    'SG_NODE_FLAG=""',
    'if [ -n "$SECRET_GUARD_RUNNER" ]; then',
    '  if [ -x "$SECRET_GUARD_RUNNER" ]; then',
    '    SG_RUNNER="$SECRET_GUARD_RUNNER"',
    '  elif command -v "$SECRET_GUARD_RUNNER" >/dev/null 2>&1; then',
    '    SG_RUNNER=$(command -v "$SECRET_GUARD_RUNNER")',
    "  else",
    `    echo "secret-guard：SECRET_GUARD_RUNNER=$SECRET_GUARD_RUNNER 不存在或不可执行；本次${scope}检查已拦下。unset 它就会自动挑选运行器。" >&2`,
    "    exit 1",
    "  fi",
    "fi",
    'if [ -z "$SG_RUNNER" ]; then',
    `  for sg_candidate in ${options.tsxCandidates.join(" ")}; do`,
    '    if [ -n "$sg_candidate" ] && [ -x "$sg_candidate" ]; then SG_RUNNER="$sg_candidate"; break; fi',
    "  done",
    "fi",
    'if [ -z "$SG_RUNNER" ] && command -v node >/dev/null 2>&1; then',
    "  # node 可能没编译 TypeScript 支持（ERR_NO_TYPESCRIPT），先探测再决定用不用；",
    "  # 新版 node 已默认支持 TS，传 --experimental-strip-types 反而可能报未知选项。",
    '  if node -e \'process.exit(typeof require("node:module").stripTypeScriptTypes === "function" ? 0 : 1)\' >/dev/null 2>&1; then',
    '    SG_RUNNER=$(command -v node)',
    '  elif node --experimental-strip-types -e \'process.exit(typeof require("node:module").stripTypeScriptTypes === "function" ? 0 : 1)\' >/dev/null 2>&1; then',
    '    SG_RUNNER=$(command -v node)',
    '    SG_NODE_FLAG="--experimental-strip-types"',
    "  fi",
    "fi",
    'if [ -z "$SG_RUNNER" ]; then',
    `  echo "secret-guard：找不到能运行 TypeScript CLI 的运行器（tsx，或支持 TypeScript 的 node）；本次${scope}检查已拦下。" >&2`,
    '  echo "  修法：npm --prefix extensions install（装 tsx），或设置 SECRET_GUARD_RUNNER=<tsx 可执行文件>。" >&2',
    "  exit 1",
    "fi",
    "",
  );

  if (kind === "pre-push") {
    lines.push(
      "# git 通过 stdin 给出推送范围（<local ref> <local sha> <remote ref> <remote sha>），原样转发。",
      'if [ -t 0 ]; then',
      '  SG_STDIN=""',
      "else",
      '  SG_STDIN=$(cat)',
      "fi",
      'printf "%s" "$SG_STDIN" | "$SG_RUNNER" $SG_NODE_FLAG "$SG_CLI" hook pre-push',
      "sg_status=$?",
    );
  } else {
    lines.push(
      '"$SG_RUNNER" $SG_NODE_FLAG "$SG_CLI" hook pre-commit',
      "sg_status=$?",
    );
  }
  lines.push('if [ "$sg_status" -ne 0 ]; then', '  exit "$sg_status"', "fi", "");

  if (options.chainRealHook) {
    lines.push(
      "# 仓库原本的钩子已备份，这里链式调用，不吞掉别人的检查。",
      'sg_hooks="$(git rev-parse --git-common-dir 2>/dev/null)/hooks"',
      `sg_real="$sg_hooks/${kind}${BACKUP_SUFFIX}"`,
      `if [ ! -x "$sg_real" ]; then sg_real="$sg_hooks/${kind}"; fi`,
      'if [ -x "$sg_real" ] && [ "$sg_real" != "$0" ]; then',
    );
    lines.push(
      kind === "pre-push"
        ? '  printf "%s" "$SG_STDIN" | "$sg_real" "$@"'
        : '  exec "$sg_real" "$@"',
      "fi",
      "",
    );
  }

  if (options.exitAfterGuard ?? true) lines.push("exit 0", "");
  else lines.push("");
  return lines.join("\n");
}

/** `install-hooks` 生成的钩子头部。 */
function installedHeader(kind: HookKind): string[] {
  return [
    `由 pi-tsien-secret-guard 生成（git 钩子：${kind}）。删掉本文件即可卸载。`,
    "不含绝对 home 路径：CLI 与运行器相对当前仓库解析，换机器/换 worktree 仍然有效。",
    "重新生成：node extensions/packages/pi-tsien-secret-guard/src/cli.ts install-hooks",
  ];
}

/**
 * `install-hooks` 用：写进 `.git/hooks` 或 `~/.git-hooks`。
 * CLI 优先仓库内相对路径（本仓库 / 扩展仓库都覆盖），再用安装期路径兜底
 * ——全局钩子不在仓库里，必须有兜底。
 */
export function installedHookScript(kind: HookKind, cliFallback: string): string {
  return renderHookShim({
    kind,
    header: installedHeader(kind),
    cliCandidates: [...repoCliCandidates, shellQuote(cliFallback)],
    tsxCandidates: repoRunnerCandidates(),
    chainRealHook: true,
  });
}

/** 受版本管理的 `.husky/<kind>` 闸门；pre-commit 可在其后拼接原检查正文。 */
export function repoHookScript(kind: HookKind): string {
  const action = kind === "pre-push" ? "推送" : "提交";
  return renderHookShim({
    kind,
    header: [
      `pi-tsien-secret-guard：${action}前敏感信息闸门（受版本管理，勿手改）。`,
      "",
      "为什么在这里：仓库设置了 core.hooksPath=.husky，git 只执行本目录里的钩子，",
      ".git/hooks/<hook> 永远不会被调用，所以闸门必须放在 .husky 内。",
      "本文件不含任何绝对路径：CLI 与运行器一律相对当前仓库根解析。",
      "",
      `重新生成：node extensions/packages/pi-tsien-secret-guard/src/cli.ts hook-template ${kind}`,
      ...(kind === "pre-push" ? ["临时跳过（仅限显式设置）：SECRET_GUARD_DISABLE=1 git push ..."] : []),
    ],
    cliCandidates: repoCliCandidates,
    tsxCandidates: repoRunnerCandidates(),
    chainRealHook: false,
    exitAfterGuard: kind === "pre-push",
  });
}

function shellQuote(value: string): string {
  return `'${value.replaceAll("'", `'\\''`)}'`;
}