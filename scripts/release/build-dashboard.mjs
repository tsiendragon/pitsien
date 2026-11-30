#!/usr/bin/env node
/**
 * `scripts/release/build-dashboard.mjs` — 把 Dashboard 后端打成**自足 ESM bundle**。
 *
 * 产物（幂等，每次重建前清空）：
 *   apps/dashboard/dist-selfhost/
 *     server.mjs                            esbuild bundle（express/ws/yaml 等全部内联）
 *     node_modules/node-pty/{lib,build/Release,typings,package.json,LICENSE}
 *                                          唯一 external 的原生模块（舍弃 58M prebuilds）
 *
 * 关键约定
 *   - absWorkingDir = apps/dashboard，这样 esbuild 能解析只在 apps/dashboard/node_modules
 *     里的 express / express-ws / @larksuiteoapi / ws / yaml，而不会误用仓库根的版本。
 *   - alias `@earendil-works/pi-coding-agent` →
 *     `<repo>/packages/coding-agent/dist/bundle/index.js`（该文件在无 node_modules 环境可
 *     import，是 SDK 的自足产物），因此不把 SDK 打进来也不留裸包依赖。
 *   - 格式 ESM + CJS 依赖：banner 里注入 createRequire，否则 express/body-parser 这类 CJS
 *     包会抛 `Dynamic require of "path" is not supported`。
 *   - node-pty 必须 external：它 require `build/Release/pty.node` 原生二进制。
 *
 * 用法
 *   node scripts/release/build-dashboard.mjs            # 构建 + 打印摘要
 *   node scripts/release/build-dashboard.mjs --json     # 只打印 JSON 摘要（给测试用）
 *   node scripts/release/build-dashboard.mjs --out DIR  # 换输出目录（默认 apps/dashboard/dist-selfhost）
 *
 * 退出码：0 成功；非 0 失败（缺 entry / alias 目标 / esbuild 报错 / 产物里有意外裸依赖）。
 */
import { createRequire } from "node:module";
import { cpSync, existsSync, mkdirSync, readFileSync, readdirSync, rmSync, statSync } from "node:fs";
import { dirname, join, relative, resolve } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const HERE = dirname(fileURLToPath(import.meta.url));
const REPO_ROOT = resolve(HERE, "../..");
const APP_DIR = join(REPO_ROOT, "apps", "dashboard");
const ENTRY = join(APP_DIR, "backend", "server.ts");
const SDK_BUNDLE = join(REPO_ROOT, "packages", "coding-agent", "dist", "bundle", "index.js");
const PTY_SRC = join(APP_DIR, "node_modules", "node-pty");

/** 打进 bundle 的 CJS/ESM 依赖都来自 apps/dashboard/node_modules（靠 absWorkingDir 解析）。 */
const EXTERNALS = ["node-pty"];

/**
 * CJS 互操作垫片：ESM 输出里保留可用的 `require`（否则 express/body-parser 会抛
 * `Dynamic require of "path" is not supported`）。
 *
 * 标识符必须独特：banner 是原样字符串，esbuild 不会为它做重名改号，而它给 SDK chunk 生成的
 * 名字形如 `__piCreateRequire` / `__piCreateRequire2`，撞上就是构建期 `SyntaxError`。
 */
const BANNER_IMPORT_NAME = "__pitsienSelfhostCreateRequire__";
const BANNER = [
	`import { createRequire as ${BANNER_IMPORT_NAME} } from 'node:module';`,
	`const require = ${BANNER_IMPORT_NAME}(import.meta.url);`,
].join("\n");

/** node-pty 只复制运行必需的部分（prebuilds 有 58M，这里舍弃）。 */
const PTY_ENTRIES = ["lib", "build/Release", "typings", "package.json", "LICENSE"];

function parseArgs(argv) {
	const opts = { json: false, outDir: join(APP_DIR, "dist-selfhost") };
	for (let i = 0; i < argv.length; i++) {
		const arg = argv[i];
		if (arg === "--json") opts.json = true;
		else if (arg === "--out") {
			const value = argv[++i];
			if (!value) throw new Error("--out 需要一个目录参数");
			opts.outDir = resolve(value);
		} else if (arg === "-h" || arg === "--help") {
			console.log("用法: node scripts/release/build-dashboard.mjs [--json] [--out DIR]");
			process.exit(0);
		} else {
			throw new Error(`未知参数: ${arg}`);
		}
	}
	return opts;
}

function fail(message) {
	throw new Error(message);
}

/** 从仓库根解析 esbuild（脚本自身不在 apps/dashboard 下）。 */
async function loadEsbuild() {
	const requireFromRepo = createRequire(join(REPO_ROOT, "package.json"));
	let entry;
	try {
		entry = requireFromRepo.resolve("esbuild");
	} catch {
		fail(`找不到 esbuild：先跑 npm install（期望 ${join(REPO_ROOT, "node_modules", "esbuild")}）`);
	}
	const mod = await import(pathToFileURL(entry).href);
	return mod.build ?? mod.default?.build ?? fail("esbuild 模块没有导出 build()");
}

/** banner 的导入标识符必须只出现一次，否则说明和 bundle 内部生成的符号撞名了。 */
function assertBannerIntact(bundlePath) {
	const source = readFileSync(bundlePath, "utf8");
	const occurrences = source.split(`as ${BANNER_IMPORT_NAME} `).length - 1;
	if (occurrences !== 1) {
		fail(`banner 标识符 ${BANNER_IMPORT_NAME} 出现 ${occurrences} 次（应为 1），与 bundle 内部符号同名`);
	}
}

function walkFiles(dir, out = []) {
	for (const entry of readdirSync(dir, { withFileTypes: true })) {
		const full = join(dir, entry.name);
		if (entry.isDirectory()) walkFiles(full, out);
		else out.push(full);
	}
	return out;
}

function dirSize(path) {
	if (!existsSync(path)) return 0;
	let total = 0;
	for (const file of walkFiles(path)) total += statSync(file).size;
	return total;
}

function formatBytes(bytes) {
	const units = ["B", "KB", "MB", "GB"];
	let value = bytes;
	let unit = 0;
	while (value >= 1024 && unit < units.length - 1) {
		value /= 1024;
		unit++;
	}
	return `${value.toFixed(unit === 0 ? 0 : 1)} ${units[unit]}`;
}

/**
 * 产物里的裸导入只允许 node: 内置模块与 EXTERNALS；其他说明有依赖没被打进去，
 * 在无 node_modules 环境会直接崩 —— 所以让它构建期就失败。
 */
function assertNoStrayImports(bundlePath) {
	const source = readFileSync(bundlePath, "utf8");
	const { builtinModules } = createRequire(import.meta.url)("node:module");
	const allowed = new Set([...builtinModules, ...builtinModules.map((m) => `node:${m}`), ...EXTERNALS]);
	const seen = new Set();
	const patterns = [
		/^[ \t]*(?:import|export)\s[^;'"\n]*?from\s*["']([^"']+)["']/gm,
		/^[ \t]*import\s*["']([^"']+)["']/gm,
	];
	for (const pattern of patterns) {
		for (const match of source.matchAll(pattern)) {
			const spec = match[1];
			if (spec.startsWith(".") || spec.startsWith("/") || spec.startsWith("#")) continue;
			// `node:` 前缀一定是内置模块（node:sqlite 这类实验模块未必出现在 builtinModules 里）。
			if (spec.startsWith("node:")) continue;
			if (!allowed.has(spec)) seen.add(spec);
		}
	}
	if (seen.size > 0) {
		fail(`产物里还有未打包的裸依赖: ${[...seen].sort().join(", ")}（补进 bundle 或加进 external + 复制产物）`);
	}
}

async function main() {
	const opts = parseArgs(process.argv.slice(2));

	if (!existsSync(ENTRY)) fail(`缺少入口: ${ENTRY}`);
	if (!existsSync(SDK_BUNDLE)) {
		fail(`缺少 SDK 自足产物: ${SDK_BUNDLE}\n  先跑: npm run build （或 npm --prefix packages/coding-agent run build）`);
	}
	if (!existsSync(PTY_SRC)) fail(`缺少 node-pty: ${PTY_SRC}（先跑 npm --prefix apps/dashboard install）`);

	const build = await loadEsbuild();
	const outFile = join(opts.outDir, "server.mjs");

	// 幂等：先清空产物目录，避免上一轮的陈旧文件混进自足包。
	rmSync(opts.outDir, { recursive: true, force: true });
	mkdirSync(opts.outDir, { recursive: true });

	const startedAt = Date.now();
	const warnings = [];
	const result = await build({
		absWorkingDir: APP_DIR,
		entryPoints: [ENTRY],
		outfile: outFile,
		bundle: true,
		platform: "node",
		format: "esm",
		target: "node22",
		external: EXTERNALS,
		banner: { js: BANNER },
		alias: {
			"@earendil-works/pi-coding-agent": SDK_BUNDLE,
			"@shared": join(APP_DIR, "shared", "src"),
		},
		logLevel: "silent",
		metafile: true,
		legalComments: "none",
		sourcemap: false,
		plugins: [
			{
				name: "collect-warnings",
				setup(pluginBuild) {
					pluginBuild.onEnd((buildResult) => {
						for (const warning of buildResult.warnings) {
							warnings.push(
								`${warning.location?.file ?? "?"}:${warning.location?.line ?? 0} ${warning.text}`,
							);
						}
					});
				},
			},
		],
	});

	assertNoStrayImports(outFile);
	assertBannerIntact(outFile);

	// node-pty：过滤复制原生模块及其 JS 壳。
	const ptyDst = join(opts.outDir, "node_modules", "node-pty");
	mkdirSync(ptyDst, { recursive: true });
	let ptyFiles = 0;
	for (const entry of PTY_ENTRIES) {
		const src = join(PTY_SRC, entry);
		if (!existsSync(src)) fail(`node-pty 缺少 ${entry}: ${src}`);
		const dst = join(ptyDst, entry);
		mkdirSync(dirname(dst), { recursive: true });
		cpSync(src, dst, { recursive: true, dereference: true });
		ptyFiles += statSync(src).isDirectory() ? walkFiles(dst).length : 1;
	}

	const bundleBytes = statSync(outFile).size;
	const ptyBytes = dirSize(ptyDst);
	const totalBytes = dirSize(opts.outDir);
	const summary = {
		ok: true,
		bundle: relative(REPO_ROOT, outFile),
		bundleBytes,
		ptyDir: relative(REPO_ROOT, ptyDst),
		ptyFiles,
		ptyBytes,
		totalBytes,
		entryCount: Object.keys(result.metafile.outputs ?? {}).length,
		externals: EXTERNALS,
		alias: { "@earendil-works/pi-coding-agent": relative(REPO_ROOT, SDK_BUNDLE) },
		warnings: warnings.length,
		durationMs: Date.now() - startedAt,
	};

	if (opts.json) {
		console.log(JSON.stringify(summary, null, 2));
		return;
	}

	console.log("✅ Dashboard 自足 bundle 构建完成");
	console.log(`   入口     ${relative(REPO_ROOT, ENTRY)}`);
	console.log(`   产物     ${summary.bundle}  (${formatBytes(bundleBytes)})`);
	console.log(`   node-pty ${summary.ptyDir}  ${ptyFiles} 个文件 ${formatBytes(ptyBytes)}（已剔除 prebuilds）`);
	console.log(`   合计     ${formatBytes(totalBytes)}，耗时 ${summary.durationMs}ms`);
	console.log(`   external ${EXTERNALS.join(", ")}`);
	if (warnings.length > 0) {
		console.log(`   ⚠️  ${warnings.length} 条 esbuild 警告：`);
		for (const warning of warnings.slice(0, 5)) console.log(`      - ${warning}`);
		if (warnings.length > 5) console.log(`      ...（其余 ${warnings.length - 5} 条省略）`);
	}
}

main().catch((error) => {
	console.error(`❌ build-dashboard 失败: ${error?.message ?? error}`);
	if (error?.errors) {
		for (const detail of error.errors) {
			const loc = detail.location;
			console.error(`   ${loc ? `${loc.file}:${loc.line}:${loc.column} ` : ""}${detail.text}`);
		}
	}
	process.exit(1);
});