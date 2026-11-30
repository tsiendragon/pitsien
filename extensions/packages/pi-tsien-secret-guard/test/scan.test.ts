import assert from "node:assert/strict";
import test from "node:test";
// 测试自己建仓时不能被外层 hook 注入的 GIT_DIR 改写主仓 .git/config，见 helper 顶部说明。
import { isolatedGitEnv, runGit } from "../../../../scripts/test/git-isolation.mjs";
import { DEFAULT_CONFIG, loadConfig, matchesGlob, parseAllowlist } from "../src/config.ts";
import { detectGitIntent } from "../src/index.ts";
import { decodeGitPath, formatReport, iterateDiffLines, parseDiffLines, scanDiff, scanDiffChunks } from "../src/scan.ts";
import { applyConfigGuards } from "../src/run.ts";
import { createLineScanner, mask, scanLine } from "../src/rules.ts";
import type { AiReviewer } from "../src/types.ts";

const config = { ...DEFAULT_CONFIG, aiReview: false };

function categories(line: string, file = "src/a.ts"): string[] {
  return scanLine(file, line, 1).map((hit) => hit.category);
}

function diff(files: Array<{ path: string; lines: string[] }>): string {
  const chunks: string[] = [];
  for (const file of files) {
    chunks.push(`diff --git a/${file.path} b/${file.path}`);
    chunks.push("index 0000000..1111111 100644");
    chunks.push(`--- a/${file.path}`);
    chunks.push(`+++ b/${file.path}`);
    chunks.push(`@@ -0,0 +1,${file.lines.length} @@`);
    for (const line of file.lines) chunks.push(`+${line}`);
  }
  return `${chunks.join("\n")}\n`;
}

test("diff 解析保留新增行的新文件行号", () => {
  const parsed = parseDiffLines([
    "diff --git a/a.ts b/a.ts",
    "--- a/a.ts",
    "+++ b/a.ts",
    "@@ -10,3 +10,4 @@",
    " context",
    "+added one",
    "+added two",
    " context two",
  ].join("\n"));
  const added = parsed.filter((line) => line.added);
  assert.deepEqual(added.map((line) => [line.file, line.line, line.text]), [
    ["a.ts", 11, "added one"],
    ["a.ts", 12, "added two"],
  ]);
});

test("删除行不占用新文件行号", () => {
  const parsed = parseDiffLines([
    "diff --git a/a.ts b/a.ts",
    "--- a/a.ts",
    "+++ b/a.ts",
    "@@ -3,2 +3,1 @@",
    "-removed",
    "+kept",
  ].join("\n"));
  assert.equal(parsed.length, 1);
  assert.equal(parsed[0].line, 3);
});

test("硬凭证类直接命中", () => {
  assert.ok(categories("-----BEGIN OPENSSH PRIVATE KEY-----").includes("private_key"));
  assert.ok(categories('aws_access_key_id = "AKIAZ7Q2XWPLM4RTY6NB"').includes("cloud_key"));
  assert.ok(categories("token: ghp_A1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q7r8").includes("provider_token"));
  assert.ok(categories("sk-proj-9aB8cD7eF6gH5iJ4kL3mN2oP1qR").includes("provider_token"));
  assert.ok(categories("db: postgres://admin:hunter2pass@db.internal:5432/app").includes("credential_url"));
  assert.ok(categories("auth eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.abcdefghijklmnop").includes("jwt"));
});

test("文档示例值不误报", () => {
  assert.deepEqual(categories('aws_access_key_id = "AKIAIOSFODNN7EXAMPLE"'), []);
  assert.deepEqual(categories('const key = "your-api-key-here"'), []);
  assert.deepEqual(categories('"phone": "13800138000"'), []);
  assert.deepEqual(categories('"idCard": "11010519491231002X"'), []);
});

test("内网地址识别并排除回环/文档段", () => {
  assert.ok(categories('host: "10.20.30.40"').includes("internal_host"));
  assert.ok(categories('url: "http://192.168.1.15:8080"').includes("internal_host"));
  assert.ok(categories('api: "https://pay.corp/v1"').includes("internal_host"));
  assert.ok(categories('svc: "risk-api.prod.svc.cluster.local"').includes("internal_host"));
  assert.deepEqual(categories('local: "http://127.0.0.1:3000"'), []);
  assert.deepEqual(categories('meta: "http://localhost:8080"'), []);
  assert.deepEqual(categories('doc: "http://192.0.2.10"'), []);
});

test("个人信息识别：手机号、身份证、姓名、邮箱", () => {
  assert.ok(categories('"mobile": "13912345678"').includes("phone_cn"));
  assert.ok(categories('"id": "110101199003071234"').includes("id_card_cn"));
  assert.ok(categories("姓名：李小龙").includes("person_name"));
  assert.ok(categories('"fullName": "王小明"').includes("person_name"));
  assert.ok(categories('contact: "zhang.wei@qq.com"').includes("email"));
});

test("个人信息误报防线", () => {
  assert.deepEqual(categories("张三"), []);
  assert.deepEqual(categories('作者邮箱 noreply@github.com'), []);
  assert.deepEqual(categories('"test@example.com"'), []);
  assert.deepEqual(categories("import type { X } from '@types/node'"), []);
  assert.deepEqual(categories('telemetry: "17000000000"'), []);
});

test("带版本号的包名不算邮箱", () => {
  assert.deepEqual(categories("- pi-tsien-web-tools@0.1.2 新增"), []);
  assert.deepEqual(categories("quoted = \"pkg@1.0.0-beta.3\""), []);
  assert.ok(categories("mail: \"someone@company.com\"").includes("email"));
});

test("本机路径识别并放过通用用户", () => {
  assert.ok(categories("path=/home/alice/work/data.csv").includes("local_path"));
  assert.ok(categories("p: C:\\\\Users\\\\tsien\\\\Desktop\\\\a.xlsx").includes("local_path"));
  assert.deepEqual(categories("p=/home/runner/work/repo"), []);
  assert.deepEqual(categories("p=/usr/local/bin"), []);
});

test("身份证校验位决定严格程度", () => {
  assert.equal(scanLine("f.json", '"id": "11010519491231002X"', 1).length, 0, "公开示例号应当被跳过");
  const valid = scanLine("f.json", '"id": "440301199001011234"', 1).find((hit) => hit.category === "id_card_cn");
  assert.ok(valid, "应当识别出身份证号");
  assert.equal(valid.tier, "hard", "校验位正确就是真号，硬拦");
  const fake = scanLine("f.json", '"id": "440301199001011230"', 1).find((hit) => hit.category === "id_card_cn");
  assert.ok(fake, "校验位不对仍应提示");
  assert.equal(fake.tier, "soft", "校验位不对的多半是编的，交给 AI 核");
});

test("整仓扫描：默认配置下锁文件与构建产物被跳过", async () => {
  const report = await scanDiff({
    diff: diff([
      { path: "src/config.ts", lines: ['const host = "10.20.30.40";'] },
      { path: "package-lock.json", lines: ['"resolved": "https://user:pass1234@registry.npmjs.org/x"'] },
      { path: "dist/bundle.js", lines: ['var k = "AKIAZ7Q2XWPLM4RTY6NB";'] },
    ]),
    allowRules: [],
    config,
  });
  assert.equal(report.blocked.length, 1);
  assert.equal(report.blocked[0].file, "src/config.ts");
});

test("行内标记放行", async () => {
  const report = await scanDiff({
    diff: diff([{ path: "docs/a.md", lines: ["连接 10.20.30.40 这台机器 secret-guard:allow"] }]),
    allowRules: [],
    config,
    reviewer: undefined,
  });
  assert.equal(report.blocked.length, 0);
  assert.equal(report.rescued[0]?.rescuedBy, "allowlist-inline");
});

test("放行清单按路径和类别生效", async () => {
  const rules = parseAllowlist("docs/*.md internal_host # 文档里的拓扑示例");
  const report = await scanDiff({
    diff: diff([
      { path: "docs/topo.md", lines: ["机器 10.20.30.40"] },
      { path: "src/a.ts", lines: ["const host = '10.20.30.40';"] },
    ]),
    allowRules: rules,
    config,
  });
  assert.equal(report.blocked.length, 1);
  assert.equal(report.blocked[0].file, "src/a.ts");
});

test("AI 判定为示例时放行，判 real 时仍然阻断", async () => {
  const reviewer: AiReviewer = async (items) =>
    items.map((item) =>
      item.file === "docs/a.md"
        ? { verdict: "example", reason: "文档示例路径" }
        : { verdict: "real", reason: "真实本机路径" },
    );
  const report = await scanDiff({
    diff: diff([
      { path: "docs/a.md", lines: ["结果在 /home/alice/work/out.csv"] },
      { path: "src/a.ts", lines: ["const p = '/home/alice/work/out.csv';"] },
    ]),
    allowRules: [],
    config: { ...config, aiReview: true },
    reviewer,
  });
  assert.equal(report.aiStatus, "ok");
  assert.equal(report.blocked.length, 1);
  assert.equal(report.blocked[0].file, "src/a.ts");
});

test("AI 不可用时软线索降级放行，硬凭证仍阻断", async () => {
  const reviewer: AiReviewer = async () => {
    throw new Error("model offline");
  };
  const report = await scanDiff({
    diff: diff([
      { path: "src/a.ts", lines: ["const p = '/home/alice/x'; const k = 'AKIAZ7Q2XWPLM4RTY6NB';"] },
    ]),
    allowRules: [],
    config: { ...config, aiReview: true, onAiFailure: "notice" },
    reviewer,
  });
  assert.equal(report.aiStatus, "failed");
  assert.equal(report.blocked.length, 1);
  assert.equal(report.blocked[0].category, "cloud_key");
});

test("内网地址和个人信息不接受 AI 放行，只认人工白名单", async () => {
  const reviewer: AiReviewer = async (items) => items.map(() => ({ verdict: "example" as const, reason: "看起来像假的" }));
  const report = await scanDiff({
    diff: diff([{ path: "src/a.ts", lines: ["const h = '10.20.30.40'; const m = '13912345678';"] }]),
    allowRules: [],
    config: { ...config, aiReview: true },
    reviewer,
  });
  assert.equal(report.blocked.length, 2);
  assert.deepEqual(report.blocked.map((hit) => hit.category).sort(), ["internal_host", "phone_cn"]);
  assert.equal(report.aiStatus, "skipped", "没有可交给 AI 的类别时不该发起模型调用");
});

test("硬凭证不经过 AI，即使 AI 说是示例也不放行", async () => {
  const reviewer: AiReviewer = async (items) => items.map(() => ({ verdict: "example", reason: "假的" }));
  const report = await scanDiff({
    diff: diff([{ path: "src/a.ts", lines: ['const k = "AKIAZ7Q2XWPLM4RTY6NB";'] }]),
    allowRules: [],
    config: { ...config, aiReview: true },
    reviewer,
  });
  assert.equal(report.blocked.length, 1);
});

test("glob 匹配", () => {
  assert.ok(matchesGlob("package-lock.json", "**/package-lock.json"));
  assert.ok(matchesGlob("sub/pkg/package-lock.json", "**/package-lock.json"));
  assert.ok(matchesGlob("src/a.ts", "src/*.ts"));
  assert.ok(!matchesGlob("src/nested/a.ts", "src/*.ts"));
  assert.ok(matchesGlob("docs/a.md", "docs/**"));
});

test("脱敏保留可定位但不暴露全文", () => {
  assert.equal(mask("AKIAZ7Q2XWPLM4RTY6NB"), "AKIA***6NB");
  assert.equal(mask("x"), "x***");
  assert.equal(mask("accountkey1234567890abcdefghijklmnopqrstuvwxyz"), "accoun***wxyz");
});

test("只把真正执行 git commit/push 的命令当作提交", () => {
  assert.equal(detectGitIntent("git commit -m 'fix'", "/r")?.action, "commit");
  assert.equal(detectGitIntent("cd sub && git push origin main", "/r")?.action, "push");
  assert.equal(detectGitIntent("git -C /tmp/repo commit -am x", "/r")?.cwd, "/tmp/repo");
  assert.equal(detectGitIntent("GIT_AUTHOR_NAME=x git commit -m y", "/r")?.action, "commit");
  assert.equal(detectGitIntent("echo 'git commit'", "/r"), undefined);
  assert.equal(detectGitIntent("git log --grep push", "/r"), undefined);
  assert.equal(detectGitIntent("git commit --dry-run", "/r"), undefined);
  assert.equal(detectGitIntent("npm test && git status", "/r"), undefined);
});
test("自定义关键词命中即阻断，且只认人工白名单", async () => {
  const scanner = createLineScanner({ blockedKeywords: ["AcmeInternal", "内部代号X"] });
  const hits = scanner("src/a.ts", "const url = 'https://acmeinternal/service';", 7);
  assert.equal(hits.length, 1);
  assert.equal(hits[0].category, "custom_keyword");
  assert.equal(hits[0].tier, "hard");
  const none = scanner("src/a.ts", "const url = 'https://example.com';", 8);
  assert.equal(none.length, 0);
});

test("自定义正则能补内置规则没覆盖的自家格式", async () => {
  const scanner = createLineScanner({
    extraPatterns: [{ id: "acme-session", pattern: "ACMESESS-[0-9a-f]{16}", category: "provider_token" }],
  });
  const hits = scanner("src/a.ts", "cookie = 'ACMESESS-0123456789abcdef'", 3);
  assert.equal(hits.length, 1);
  assert.equal(hits[0].ruleId, "acme-session");
  assert.equal(hits[0].category, "provider_token");
});

test("写错的正则不会拖垮扫描", () => {
  const scanner = createLineScanner({ extraPatterns: [{ id: "bad", pattern: "([unclosed" }] });
  assert.equal(scanner("src/a.ts", "const k = 'AKIAZ7Q2XWPLM4RTY6NB';", 1).length, 1);
});

test("私有配置层叠加生效，且仓库私有文件优先", async () => {
  const { mkdtempSync, writeFileSync, mkdirSync } = await import("node:fs");
  const { tmpdir } = await import("node:os");
  const { join } = await import("node:path");
  const root = mkdtempSync(join(tmpdir(), "sg-cfg-"));
  mkdirSync(join(root, ".git"), { recursive: true });
  writeFileSync(join(root, ".secret-guard.json"), JSON.stringify({ blockedKeywords: ["团队词"] }));
  writeFileSync(join(root, ".secret-guard.local.json"), JSON.stringify({ blockedKeywords: ["私有词"], onAiFailure: "block" }));

  const loaded = loadConfig(root, { withGlobal: false });
  assert.deepEqual(loaded.config.blockedKeywords.sort(), ["团队词", "私有词"].sort(), "两层关键词取并集");
  assert.equal(loaded.config.onAiFailure, "block");
  assert.ok(loaded.configPath?.includes(".secret-guard.local.json"), "报告里能看到叠加的配置路径");
});

function emptyReport(): Parameters<typeof applyConfigGuards>[0] {
  return { blocked: [], rescued: [], scannedLines: 0, scannedFiles: 0, aiStatus: "skipped", skippedLines: 0, warnings: [] };
}

test("把私有规则写进会提交的配置时直接阻断", async () => {
  const { mkdtempSync, writeFileSync, mkdirSync } = await import("node:fs");
  const { tmpdir } = await import("node:os");
  const { join } = await import("node:path");
  const root = mkdtempSync(join(tmpdir(), "sg-leak-"));
  mkdirSync(join(root, ".git"), { recursive: true });
  writeFileSync(join(root, ".secret-guard.json"), JSON.stringify({ blockedKeywords: ["内部代号"], extraPatterns: [] }));

  const loaded = loadConfig(root, { withGlobal: false });
  assert.equal(loaded.sharedRuleLeaks.length, 1);
  const report = applyConfigGuards(emptyReport(), loaded, root);
  assert.equal(report.blocked.length, 1);
  assert.equal(report.blocked[0].category, "config_layer_misuse");
  assert.equal(report.blocked[0].tier, "hard");
  assert.equal(report.blocked[0].file, ".secret-guard.json");
});

test("同样的规则放进不提交的私有配置时不阻断", async () => {
  const { mkdtempSync, writeFileSync, mkdirSync } = await import("node:fs");
  const { tmpdir } = await import("node:os");
  const { join } = await import("node:path");
  const root = mkdtempSync(join(tmpdir(), "sg-leak2-"));
  mkdirSync(join(root, ".git"), { recursive: true });
  writeFileSync(join(root, ".secret-guard.local.json"), JSON.stringify({ blockedKeywords: ["内部代号"] }));

  const loaded = loadConfig(root, { withGlobal: false });
  assert.equal(loaded.sharedRuleLeaks.length, 0);
  const report = applyConfigGuards(emptyReport(), loaded, root);
  assert.equal(report.blocked.length, 0);
  assert.deepEqual(loaded.config.blockedKeywords, ["内部代号"], "规则本身照常生效");
});

test("可提交配置里放规则没有例外开关", async () => {
  const { mkdtempSync, writeFileSync, mkdirSync } = await import("node:fs");
  const { tmpdir } = await import("node:os");
  const { join } = await import("node:path");
  const root = mkdtempSync(join(tmpdir(), "sg-leak3-"));
  mkdirSync(join(root, ".git"), { recursive: true });
  // 旧版本用来放行的开关，现在必须完全不起作用
  writeFileSync(join(root, ".secret-guard.json"), JSON.stringify({
    blockedKeywords: ["格式描述"],
    extraPatterns: [{ id: "x", pattern: "abc" }],
    allowSharedRules: true,
  }));

  const loaded = loadConfig(root, { withGlobal: false });
  const report = applyConfigGuards(emptyReport(), loaded, root);
  assert.equal(report.blocked.length, 1, "开关已删除，仍然要拦");
  assert.equal(report.blocked[0].category, "config_layer_misuse");
});

test("自定义正则可以指定区分大小写", async () => {
  const scanner = createLineScanner({
    extraPatterns: [{ id: "ticket-prefix", pattern: "\\bOPS\\b", flags: "", tier: "hard" }],
  });
  assert.equal(scanner("a.ts", "ticket = 'OPS-18570'", 1).length, 1);
  assert.equal(scanner("a.ts", "// ops change, review later", 2).length, 0, "小写不该误伤");
});

test("配置层误用可以被白名单按类别放行", async () => {
  const { mkdtempSync, writeFileSync, mkdirSync } = await import("node:fs");
  const { tmpdir } = await import("node:os");
  const { join } = await import("node:path");
  const root = mkdtempSync(join(tmpdir(), "sg-leak4-"));
  mkdirSync(join(root, ".git"), { recursive: true });
  writeFileSync(join(root, ".secret-guard.json"), JSON.stringify({ blockedKeywords: ["格式描述"] }));
  writeFileSync(join(root, ".secret-guard-allow"), ".secret-guard.json config_layer_misuse # 里面只有格式描述\n");

  const loaded = loadConfig(root, { withGlobal: false });
  const report = applyConfigGuards(emptyReport(), loaded, root);
  assert.equal(report.blocked.length, 0);
});

test("私有配置文件被强行加进提交时单独拦一条", async () => {
  const { mkdtempSync, writeFileSync, mkdirSync } = await import("node:fs");
  const { tmpdir } = await import("node:os");
  const { join } = await import("node:path");
  const root = mkdtempSync(join(tmpdir(), "sg-force-"));
  mkdirSync(join(root, ".git"), { recursive: true });
  writeFileSync(join(root, ".secret-guard.local.json"), JSON.stringify({ blockedKeywords: ["内部代号"] }));
  writeFileSync(join(root, ".secret-guard-allow"), "src/*.ts internal_host # 示例\n");

  const loaded = loadConfig(root, { withGlobal: false });
  const forcedDiff = [
    "diff --git a/.secret-guard.local.json b/.secret-guard.local.json",
    "--- a/.secret-guard.local.json",
    "+++ b/.secret-guard.local.json",
    "@@ -1 +1 @@",
    '+{"blockedKeywords":["内部代号"]}',
  ].join("\n");

  const report = applyConfigGuards(emptyReport(), loaded, root, forcedDiff);
  assert.equal(report.blocked.length, 1);
  assert.equal(report.blocked[0].ruleId, "private-config-committed");

  const clean = applyConfigGuards(emptyReport(), loaded, root, "");
  assert.equal(clean.blocked.length, 0, "没被提交时不该报");
});

test("配置文件写坏时给提醒，而不是静默丢掉规则", async () => {
  const { mkdtempSync, writeFileSync, mkdirSync } = await import("node:fs");
  const { tmpdir } = await import("node:os");
  const { join } = await import("node:path");
  const root = mkdtempSync(join(tmpdir(), "sg-broken-"));
  mkdirSync(join(root, ".git"), { recursive: true });
  writeFileSync(join(root, ".secret-guard.json"), "{ not json !!");

  const loaded = loadConfig(root, { withGlobal: false });
  assert.equal(loaded.warnings.length, 1);
  assert.match(loaded.warnings[0], /解析失败/);
  assert.deepEqual(loaded.config.blockedKeywords, [], "坏配置不能让扫描直接崩掉");
});

test("超出上限没扫到的行要在通过提示里说清楚", async () => {
  const many = Array.from({ length: 12 }, (_, i) => `line ${i}`);
  const report = await scanDiff({
    diff: diff([{ path: "src/big.ts", lines: many }]),
    allowRules: [],
    config: { ...DEFAULT_CONFIG, aiReview: false, maxLines: 5 },
  });
  assert.equal(report.scannedLines, 5);
  assert.equal(report.skippedLines, 7);
  const text = formatReport(report, { action: "commit" });
  assert.match(text, /还有 7 行没检查/);
});

test("一次推送里的每个 ref 都被扫到，不会因为拼在一起超限而漏扫", async () => {
  const refs = Array.from({ length: 40 }, (_, i) =>
    diff([{ path: `src/f${i}.ts`, lines: [`const k = "AKIAZ7Q2XWPLM4RTY6NB"; // ref ${i}`] }]),
  );
  const report = await scanDiffChunks(refs, { allowRules: [], config });
  assert.equal(report.blocked.length, 40, "40 个 ref 各自的命中都要报出来");
  assert.equal(report.scannedFiles, 40);
  assert.equal(report.scannedLines, 40);
  assert.equal(report.skippedLines, 0);
});

test("每个 ref 独立结算 maxLines 预算，互不挤占", async () => {
  const chunk = (name: string) =>
    diff([{ path: `src/${name}.ts`, lines: ["line a", "line b", "line c"] }]);
  const report = await scanDiffChunks([chunk("a"), chunk("b"), chunk("c")], {
    allowRules: [],
    config: { ...config, maxLines: 2 },
  });
  assert.equal(report.scannedLines, 6, "3 个 ref × 各自 2 行上限");
  assert.equal(report.skippedLines, 3, "每个 ref 各超出 1 行");
});

test("空 chunk 不影响计数，也不会被当成扫过", async () => {
  const report = await scanDiffChunks(["", "   \n", diff([{ path: "src/a.ts", lines: ["const h = '10.20.30.40';"] }])], {
    allowRules: [],
    config,
  });
  assert.equal(report.scannedLines, 1);
  assert.equal(report.blocked.length, 1);
});

test("分块扫描与整体扫描结果一致", async () => {
  const chunks = [
    diff([{ path: "docs/a.md", lines: ["机器 10.20.30.40 secret-guard:allow"] }]),
    diff([{ path: "src/a.ts", lines: ['const k = "AKIAZ7Q2XWPLM4RTY6NB";'] }]),
  ];
  const together = await scanDiff({ diff: chunks.join("\n"), allowRules: [], config });
  const split = await scanDiffChunks(chunks, { allowRules: [], config });
  assert.deepEqual(
    split.blocked.map((hit) => [hit.file, hit.line, hit.category]),
    together.blocked.map((hit) => [hit.file, hit.line, hit.category]),
  );
  assert.equal(split.rescued.length, together.rescued.length);
});

test("流式解析与一次性解析结果相同", () => {
  const text = diff([
    { path: "a.ts", lines: ["one", "two"] },
    { path: "b.ts", lines: ["three"] },
  ]);
  assert.deepEqual([...iterateDiffLines(text)], parseDiffLines(text));
});

// ---- 规则误报回归：下面每组都同时验证「误报被放过」和「真实凭证仍被检出」 ----

test("Kotlin package/import 的 com.*.data.local 不是内网主机", () => {
  assert.deepEqual(categories("package com.sam.pidash.data.local"), []);
  assert.deepEqual(categories("package com.acme.svc.data.local"), []);
  assert.deepEqual(categories("import com.sam.pidash.data.local.LiveCookieStore"), []);
  assert.deepEqual(categories("import com.acme.svc.data.local.BackendStore"), []);
  assert.deepEqual(categories(" * 映射放在 `ourModels.local.json`，不进仓库"), []);
  assert.deepEqual(categories("frontend/src/data/ourModels.local.json"), []);
  assert.deepEqual(categories("if (cfg.family === 'IPv4' && !cfg.internal) { ip = cfg.address }"), []);
  // 真实内网主机照样检出
  assert.ok(categories("host: 'worker.internal:7777'").includes("internal_host"));
  assert.ok(categories("url = 'http://oss.local/a.wav'").includes("internal_host"));
  assert.ok(categories("new URL(request.url, 'http://live-session.local')").includes("internal_host"));
  assert.ok(categories("api: 'https://pay.corp/v1'").includes("internal_host"));
});

test("变量引用和函数调用不是明文口令赋值", () => {
  const cases = [
    "private fun key(): SecretKey = synchronized(lock) {",
    "const apiKey = dashscopeApiKey()",
    "apiKey = apiKey.trim().takeIf { it.isNotEmpty() },",
    "appSecret: this.cfg.larkAppSecret, domain })",
    "const appSecret = keepExistingSecret ? existing?.appSecret ?? '' : incomingSecret",
    "const authToken = sharedDefaults.string(forKey: \"serverAuthToken\") ?? \"\"",
    "export function maskSecret(secret: string): string {",
    "export function readTokens(apiKey: string, secret: string) {",
    "fun sign(token: Secret): String = token.value",
    "password: process.env.DB_PASS",
    "token: \"${GITHUB_TOKEN}\"",
  ];
  for (const line of cases) {
    assert.deepEqual(categories(line), [], `不该命中：${line}`);
  }
  // 真实口令赋值照样检出
  assert.ok(categories('password = "hunter2hunter2"').includes("credential_assignment"));
  assert.ok(categories("api_key: '9f86d081884c7d659a2feaa'").includes("credential_assignment"));
  assert.ok(categories('client_secret: "s3cr3tV4lue!"').includes("credential_assignment"));
  assert.ok(categories("private_key: 'MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSjAgEAAoIBAQ'").includes("credential_assignment"));
});

test("引用豁免不能被口令字面量借用", () => {
  // 裸标识符只有尾部就是键名本身才算引用；否则 `secret = topsecret9` 会被放过
  assert.ok(categories("secret = topsecret9").includes("credential_assignment"));
  // 占位词只在整值就是占位词时才算；`MyExamplePass2024` 是真口令
  assert.ok(categories('password = "MyExamplePass2024"').includes("credential_assignment"));
  assert.ok(categories('password = "changeme"').length === 0);
});

test("省略号占位符不是密钥", () => {
  assert.deepEqual(categories("ANTHROPIC_API_KEY=sk-ant-..."), []);
  assert.deepEqual(categories("OPENAI_API_KEY=sk-proj-..."), []);
  assert.deepEqual(categories("# password: ..."), []);
  assert.deepEqual(categories("AWS_SECRET_ACCESS_KEY=***"), []);
  assert.deepEqual(categories('api_key: "sk-xxxxxxxxxxxxxxxxxxxx"'), []);
  // 省略号只有占满值尾才算掩码，中间带省略号的值照旧可疑
  assert.ok(categories("password = 's3cr3t...V4lue'").includes("credential_assignment"));
  // 完整 key 仍然检出
  assert.ok(categories("ANTHROPIC_API_KEY=sk-ant-api03-Zx9kLm3QpR7tYvW2sN8bH4cF6dG1jK5").includes("provider_token"));
  assert.ok(categories('aws_secret_access_key = "K7MDENG/bPxRfiCYEXAMPLEaZq8Rt2Lm9Kp4Xw7Nb3Vc6Hd"').includes("credential_assignment"));
});

test("git@github.com 与 @2x.png 不是邮箱", () => {
  assert.deepEqual(categories("expect(scrubRemote('git@github.com:a/b.git')).toBe('git@github.com:a/b.git')"), []);
  assert.deepEqual(categories("| fork（`origin`） | `git@github.com:tsiendragon/pitsien.git` |"), []);
  assert.deepEqual(categories("sips -z 32 32 icon.png --out icon.iconset/icon_16x16@2x.png"), []);
  assert.deepEqual(categories("cp icon.png icon.iconset/icon_512x512@2x.png"), []);
  // 真实邮箱照样检出；数字开头的本地部分与内部域名都不能被新豁免吞掉
  assert.ok(categories('contact: "zhang.wei@qq.com"').includes("email"));
  assert.ok(categories("mail: 'someone@company.com'").includes("email"));
  assert.ok(categories('owner: "8ball@company.com"').includes("email"));
});

test("高熵规则只报疑似密钥，不报字符表/驼峰标识符/内联图片", () => {
  assert.deepEqual(categories('val ALLOWED = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"'), []);
  assert.deepEqual(categories("@Test fun traceHeadersShareOneShapeAndFailureIsAPill()"), []);
  assert.deepEqual(categories("func wordUploadSendsBase64AndReturnsTheHostPath()"), []);
  assert.deepEqual(categories("const PNG = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8'"), []);
  // hex 上下文关键词排除哈希；但 hex 编码的密钥不能凭「全是 hex」放过
  assert.deepEqual(categories('"originHash" : "7cc472d6ada6e18c219d3ed1e04c80d17dc18d32e7f2aa693bd975bf9670bdd5",'), []);
  assert.ok(categories('const hexkey = "aa1f4c2b8d6e0f3a5c7b9d1e4f6a8c0b2d4e6f8a0c1e3b5d7f9a1c3e"').includes("high_entropy"));
  // 真实 base64 密钥照样检出（固定的假密钥字面量，不是随机生成）
  assert.ok(categories('const key = "2vn+3vLU6QBreBd5D+l7dbXx14DMBeo4+jNuvHCzYw2t"').includes("high_entropy"));
  assert.ok(categories('const key = "TAqm7qWByJuM2ng6VmpEJnPkEXnPCg5So8bZ6+iCUIJb"').includes("high_entropy"));
});

test("commit/sha 上下文里的 40 位十六进制不报，裸 hex 与 api_key 仍报", () => {
  const sha = "b9aae35961ad04dac4eba04fd64e66678efe9d12";
  assert.deepEqual(categories(`    "commit": "${sha}"`, "releases/pitsien-v1.7.0-tsien.1.json"), []);
  assert.deepEqual(categories(`  "officialPiBase": { "commit": "${sha}" }`, "releases/a.json"), []);
  assert.deepEqual(categories(`commit: ${sha}`), []);
  assert.deepEqual(categories(`sha=${sha}`), []);
  assert.deepEqual(categories(`revision = "${sha}"`), []);
  assert.deepEqual(categories(`officialPiBase.commit = "${sha}"`), []);
  assert.deepEqual(categories(`"sha": "${sha}"`, "pnpm-lock.yaml"), [], "lockfile 的 resolution.sha 也是 git 对象名");

  assert.deepEqual(categories(`api_key = "${sha}"`), ["credential_assignment"], "赋值上下文依然拦");
  assert.ok(categories(`"${sha}"`).includes("high_entropy"), "裸字符串行照样报");
  assert.ok(categories(`const key = "${sha}"`).includes("high_entropy"));
  assert.ok(categories(`token: "${sha}"`).includes("high_entropy"), "非 commit/sha 键名不放行");
  assert.ok(categories(`const sha = "${sha}"`).includes("high_entropy"), "变量名不是键名，不能当上下文");
});

test("20/32/64 位十六进制的判定不因 sha 豁免而改变", () => {
  for (const hex20 of ["aa1f4c2b8d6e0f3a5c7b", "commit: \"aa1f4c2b8d6e0f3a5c7b\"", "sha: aa1f4c2b8d6e0f3a5c7b"]) {
    assert.ok(!categories(hex20).includes("high_entropy"), `20 位 hex 本来就不报：${hex20}`);
  }
  for (const hex32 of ["aa1f4c2b8d6e0f3a5c7b9d1e4f6a8c0b", "commit: \"aa1f4c2b8d6e0f3a5c7b9d1e4f6a8c0b\""]) {
    assert.ok(!categories(hex32).includes("high_entropy"), `32 位 hex 本来就不报：${hex32}`);
  }
  const hex64 = ("a1b2c3d4e5f60718").repeat(4);
  assert.equal(hex64.length, 64);
  assert.ok(categories(`commit: "${hex64}"`).includes("high_entropy"), "64 位 hex 不属豁免范围");
  assert.ok(categories(`sha: ${hex64}`).includes("high_entropy"), "64 位 hex 不属豁免范围");
});

test("引号转义的 diff 路径能还原，skipPaths 与 allowlist 才对得上", () => {
  assert.equal(decodeGitPath('"b/docs/\\344\\270\\255.md"'), "docs/中.md");
  assert.equal(decodeGitPath("b/apps/package-lock.json"), "apps/package-lock.json");
  assert.equal(decodeGitPath('"b/dir with space/a.ts"'), "dir with space/a.ts");
});

test("转义路径的 diff 也能命中 allowlist", async () => {
  const escaped = [
    'diff --git "a/docs/\\344\\270\\255.md" "b/docs/\\344\\270\\255.md"',
    '--- "a/docs/\\344\\270\\255.md"',
    '+++ "b/docs/\\344\\270\\255.md"',
    "@@ -0,0 +1,1 @@",
    "+连接 10.20.30.40 这台机器",
  ].join("\n");
  const parsed = parseDiffLines(escaped);
  assert.equal(parsed[0]?.file, "docs/中.md", "路径里的 octal 转义要还原成 UTF-8");
  const report = await scanDiff({
    diff: escaped,
    allowRules: parseAllowlist("docs/*.md internal_host # 文档里的拓扑示例"),
    config,
  });
  assert.equal(report.blocked.length, 0, "还原后的路径要能命中 docs/*.md 放行规则");
  assert.equal(report.rescued[0]?.rescuedBy, "allowlist-file");
});

// ---- 多 ref 真实 git 路径：每个 ref 独立扫描，读不到就必须报错而不是放过 ----

async function makeRepo(): Promise<{ root: string; git: (args: string[]) => string }> {
  const { mkdirSync, mkdtempSync } = await import("node:fs");
  const { tmpdir } = await import("node:os");
  const { join } = await import("node:path");
  // HOME 必须是仓库的兄弟目录：放在仓库里会被 `git add -A` 带进提交，改写断言。
  const sandbox = mkdtempSync(join(tmpdir(), "sg-refs-"));
  const root = join(sandbox, "repo");
  mkdirSync(root);
  // 裸 `git -C <root>` 会被外层 hook 的 GIT_DIR 抢走仓库选择权：`git init` 会把主仓改成
  // bare=true，`git config` 写进主仓 .git/config。这里改用共享 helper 清理这些变量。
  const env = isolatedGitEnv({ home: join(sandbox, "home") });
  const git = (args: string[]) => runGit(root, args, env);
  git(["init", "-q"]);
  git(["config", "user.email", "t@example.com"]);
  git(["config", "user.name", "t"]);
  git(["commit", "-q", "--allow-empty", "-m", "root"]);
  return { root, git };
}

test("多个 ref 各自独立产出 diff，不会因为合并而漏掉任何一个", async () => {
  const { writeFileSync } = await import("node:fs");
  const { join } = await import("node:path");
  const { readUnpushedDiffChunks, readUnpushedFileNames } = await import("../src/git.ts");
  const { root, git } = await makeRepo();

  const shas: string[] = [];
  for (let i = 0; i < 3; i += 1) {
    writeFileSync(join(root, `f${i}.ts`), `const k = "AKIAZ7Q2XWPLM4RTY6NB"; // ${i}\n`);
    git(["add", "-A"]);
    git(["commit", "-q", "-m", `c${i}`]);
    shas.push(git(["rev-parse", "HEAD"]).trim());
  }

  // git 在 pre-push 里给的是 "<local ref> <local sha> <remote ref> <remote sha>"，新 ref 的 remote sha 全 0
  const stdin = shas
    .map((sha, i) => `refs/heads/b${i} ${sha} refs/heads/b${i} ${"0".repeat(40)}`)
    .join("\n");

  const scope = readUnpushedDiffChunks(root, stdin);
  assert.equal(scope.count, 3, "三个 ref 都要被识别");

  const chunks: string[] = [];
  for (const chunk of scope.chunks()) chunks.push(chunk);
  assert.equal(chunks.length, 3, "每个 ref 各产出一份 diff");
  // 新 ref 的 `log --not --remotes` 会带上祖先提交，所以同一个文件可能出现在多份里；
  // 这里要保证的是「没有哪个 ref 被整个跳过」。
  const seen = new Set(
    [...chunks.join("\n").matchAll(/^\+\+\+ b\/(.+)$/gm)].map((m) => m[1]),
  );
  assert.deepEqual([...seen].sort(), ["f0.ts", "f1.ts", "f2.ts"], "每个 ref 的改动都要单独扫到");

  const names = readUnpushedFileNames(root, stdin);
  assert.deepEqual(names.sort(), ["f0.ts", "f1.ts", "f2.ts"]);

  const { scanDiffChunks } = await import("../src/scan.ts");
  const report = await scanDiffChunks(chunks, { allowRules: [], config });
  assert.deepEqual(
    [...new Set(report.blocked.map((hit) => hit.file))].sort(),
    ["f0.ts", "f1.ts", "f2.ts"],
    "三个 ref 的硬凭证都要报出来",
  );
});

test("某个 ref 的内容读不出来时直接报错，而不是当成干净", async () => {
  const { readUnpushedDiffChunks, GitReadError } = await import("../src/git.ts");
  const { root } = await makeRepo();
  // 不存在的 sha 会让 git 报错；这正是「读失败」应有的行为
  const stdin = `refs/heads/dead ${"a".repeat(40)} refs/heads/dead ${"0".repeat(40)}`;
  const scope = readUnpushedDiffChunks(root, stdin);
  assert.throws(
    () => [...scope.chunks()],
    (error: unknown) => error instanceof GitReadError,
    "读不到就必须抛错，否则这个 ref 会被静默漏扫",
  );
});

test("外层 hook 的 GIT_DIR 不会把扫描目标改成别的仓库", async () => {
  const { createHash } = await import("node:crypto");
  const { readFileSync, writeFileSync } = await import("node:fs");
  const { join } = await import("node:path");
  const { readUnpushedDiffChunks, REPOSITORY_SELECTION_VARS, gitChildEnv } = await import("../src/git.ts");

  const { root, git } = await makeRepo();
  writeFileSync(join(root, "own.ts"), 'const k = "AKIAZ7Q2XWPLM4RTY6NB";\n');
  git(["add", "-A"]);
  git(["commit", "-q", "-m", "own"]);
  const ownSha = git(["rev-parse", "HEAD"]).trim();

  // 诱饵：模拟被 hijack 的对象——一个\"外层 hook\"所在的仓库
  const bait = await makeRepo();
  const baitGitDir = join(bait.root, ".git");
  const baitConfig = join(baitGitDir, "config");
  const sha256 = (path: string) => createHash("sha256").update(readFileSync(path)).digest("hex");
  const configBefore = sha256(baitConfig);
  const headBefore = bait.git(["rev-parse", "HEAD"]).trim();
  const commitCountBefore = bait.git(["rev-list", "--count", "HEAD"]).trim();

  // 直接改 process.env 模拟 hook 环境。文件里所有 test() 都是同步回调，
  // 同步体之间不会交错，所以这里设置→断言→恢复不会影响其他用例的 git 调用。
  const saved = new Map<string, string | undefined>();
  for (const name of REPOSITORY_SELECTION_VARS) saved.set(name, process.env[name]);
  try {
    process.env.GIT_DIR = baitGitDir;
    process.env.GIT_WORK_TREE = bait.root;
    process.env.GIT_INDEX_FILE = join(baitGitDir, "index");

    for (const name of REPOSITORY_SELECTION_VARS) {
      assert.equal(gitChildEnv()[name], undefined, `${name} 不该传给 git 子进程`);
    }
    assert.equal(process.env.GIT_DIR, baitGitDir, "只影响子进程，不改父进程环境");

    const stdin = `refs/heads/own ${ownSha} refs/heads/own ${"0".repeat(40)}`;
    const scope = readUnpushedDiffChunks(root, stdin);
    const chunks = [...scope.chunks()];
    assert.equal(chunks.length, 1);
    assert.match(chunks[0] ?? "", /^\+\+\+ b\/own\.ts$/m, "扫到的必须是临时仓库自己的改动");
    assert.doesNotMatch(chunks[0] ?? "", /\+\+\+ b\/f\d+\.ts$/m, "不能扫到诱饵仓库的内容");

    const names = (await import("../src/git.ts")).readUnpushedFileNames(root, stdin);
    assert.deepEqual(names, ["own.ts"]);

    // 临时仓库的提交也不能写进诱饵仓库
    writeFileSync(join(root, "second.ts"), "export const x = 1;\n");
    git(["add", "-A"]);
    git(["commit", "-q", "-m", "second"]);
    assert.equal(bait.git(["rev-list", "--count", "HEAD"]).trim(), commitCountBefore, "诱饵仓库不该多出提交");
  } finally {
    for (const [name, value] of saved) {
      if (value === undefined) delete process.env[name];
      else process.env[name] = value;
    }
  }

  assert.equal(sha256(baitConfig), configBefore, "诱饵仓库 .git/config 一个字节都不能变");
  assert.equal(bait.git(["rev-parse", "HEAD"]).trim(), headBefore, "诱饵仓库 HEAD 不变");
});
