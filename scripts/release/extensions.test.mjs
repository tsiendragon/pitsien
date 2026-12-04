/**
 * `scripts/release/extensions.test.mjs` — 已装好的默认 prefix 里，扩展到底能不能真的被加载。
 *
 * 分两组：
 *   1. 布局断言（只读前缀，不启动任何东西）：`current/node_modules/jiti`、`current/extensions/packages`
 *      下的包目录（数量 + 三个关键包）、`find current -maxdepth 3 -type l` 无输出（发布目录里不能有
 *      软链，否则复制/备份会跟着目标跑）、`install.json` 里 `resolvedDependencies` 非空且 `depsBytes > 0`、
 *      `bin/pitsien-dashboard` 给 Dashboard 导出 `PI_TSIEN_EXTENSION_ROOT`。
 *   2. 端到端：在 /var/tmp 的临时 agent 目录里用仓库的 `extensions/config/extensions.standalone.json`
 *      生成扩展配置（`${PI_TSIEN_EXTENSION_ROOT}` 用字符串替换成 `<prefix>/current/extensions`），
 *      启动 `<prefix>/current/dashboard/server.mjs`，轮询 `GET /api/pi/ext/list`：必须 200、清单里的
 *      包数够多、日志里不能出现 `Cannot find module`（那正是 jiti / 依赖缺失时的症状）。
 *
 * 为什么还要写 `settings.json`：`buildExtensionInventory`（apps/dashboard/backend/ext-inventory.ts）
 * 的 `packages[]` 取自 `<agent dir>/settings.json`，`extensions.config.json` 只提供 id/loadOrder，
 * 所以只有配置文件时清单是空的。这里用同一份 standalone 配置生成 `settings.json`，只此一个来源。
 *
 * 约束
 *   - 前缀取自 `PI_STACK_ROOT`，默认 `/home/tsien/pi-stack/pitsien`（secret-guard:allow 本机默认安装前缀，不是凭据）；`current` 不存在时整组 skip（不是失败）。
 *   - 端口默认 7794（可用 `PITSEN_EXTENSION_TEST_PORT` 覆盖），拒绝 7777（真实 Dashboard）
 *     以及 7788-7793 之间的既有用途。端口被占用时直接失败，不杀服务。
 *   - 所有临时目录都在 /var/tmp 下 mkdtemp，子进程退出后清理；端口必须确认释放。
 *
 * 用法
 *   node --test --test-reporter=tap scripts/release/extensions.test.mjs
 *   PITSEN_EXTENSION_TEST_PORT=7894 node --test --test-reporter=tap scripts/release/extensions.test.mjs
 */
import assert from "node:assert/strict";
import { execSync, spawn } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, statSync, writeFileSync } from "node:fs";
import { createServer } from "node:net";
import { dirname, join, resolve } from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";

const HERE = dirname(fileURLToPath(import.meta.url));
const REPO_ROOT = resolve(HERE, "../..");
const STANDALONE_CONFIG = join(REPO_ROOT, "extensions", "config", "extensions.standalone.json");

const PREFIX = process.env.PI_STACK_ROOT ?? "/home/tsien/pi-stack/pitsien"; // secret-guard:allow 本机默认安装前缀，覆盖用 PI_STACK_ROOT
const CURRENT = join(PREFIX, "current");
const EXTENSION_ROOT = join(CURRENT, "extensions");

const TMP_BASE = "/var/tmp";
const PORT = Number(process.env.PITSEN_EXTENSION_TEST_PORT ?? 7794);
const REAL_DASH_PORT = 7777;
const FORBIDDEN_PORTS = new Set([REAL_DASH_PORT, 7788, 7789, 7790, 7791, 7792, 7793]);
const EXT_LIST_PATH = "/api/pi/ext/list";
const MIN_PACKAGES = 25;
const REQUIRED_PACKAGES = ["pi-tsien-goal", "pi-tsien-live-session", "pi-tsien-subagent-workbench"];
const BOOT_TIMEOUT_MS = 60_000;
const TEST_TIMEOUT_MS = 120_000;
const SHUTDOWN_TIMEOUT_MS = 10_000;

function isPortFree(port) {
	return new Promise((done) => {
		const probe = createServer();
		probe.once("error", () => done(false));
		probe.once("listening", () => probe.close(() => done(true)));
		probe.listen(port, "127.0.0.1");
	});
}

function stopChild(child) {
	return new Promise((done) => {
		if (child.exitCode !== null || child.signalCode !== null) {
			done({ code: child.exitCode, signal: child.signalCode, forced: false });
			return;
		}
		const forcedTimer = setTimeout(() => child.kill("SIGKILL"), SHUTDOWN_TIMEOUT_MS);
		child.once("exit", (code, signal) => {
			clearTimeout(forcedTimer);
			done({ code, signal, forced: signal === "SIGKILL" });
		});
		child.kill("SIGTERM");
	});
}

/** 等端口真的空出来：SIGTERM 之后监听套接字有时还留一小会儿。 */
async function waitForPortRelease(port, timeoutMs) {
	const deadline = Date.now() + timeoutMs;
	while (Date.now() < deadline) {
		if (await isPortFree(port)) return true;
		await new Promise((r) => setTimeout(r, 100));
	}
	return false;
}

function directoryCount(directory) {
	return readdirSync(directory, { withFileTypes: true }).filter((entry) => entry.isDirectory()).length;
}

test("默认 prefix 的安装布局", { timeout: 60_000 }, async (t) => {
	t.diagnostic(`PREFIX=${PREFIX} CURRENT=${CURRENT}`);
	if (!existsSync(CURRENT)) {
		t.skip(`没有已安装的 prefix（${CURRENT} 不存在）`);
		return;
	}

	await t.test("current/node_modules/jiti 存在（扩展的 TypeScript 加载依赖它）", () => {
		const jiti = join(CURRENT, "node_modules", "jiti");
		assert.ok(existsSync(jiti), `缺少 ${jiti}`);
		assert.ok(statSync(jiti).isDirectory(), `${jiti} 应为目录`);
	});

	await t.test(`current/extensions/packages 至少有 ${MIN_PACKAGES} 个包，且含关键包`, () => {
		const packagesDir = join(EXTENSION_ROOT, "packages");
		assert.ok(existsSync(packagesDir), `缺少 ${packagesDir}`);
		const entries = readdirSync(packagesDir, { withFileTypes: true })
			.filter((entry) => entry.isDirectory())
			.map((entry) => entry.name);
		t.diagnostic(`packages=${entries.length}`);
		assert.ok(entries.length >= MIN_PACKAGES, `只有 ${entries.length} 个包，少于 ${MIN_PACKAGES}`);
		for (const name of REQUIRED_PACKAGES) {
			assert.ok(entries.includes(name), `缺少包 ${name}`);
		}
	});

	await t.test("find current -maxdepth 3 -type l 无输出（发布目录不含软链）", () => {
		const output = execSync("find current -maxdepth 3 -type l", { cwd: PREFIX, encoding: "utf8" });
		// `current` 自己就是指向 `releases/<version>` 的软链，bare 参数会让 find 把它本身打出来；
		// 去掉这一个起点行之后必须为空，也就是发布目录内部没有任何软链。
		const found = output
			.split("\n")
			.map((line) => line.trim())
			.filter((line) => line.length > 0 && line !== "current");
		t.diagnostic(`symlinks inside current=${found.length}`);
		assert.deepEqual(found, [], `发布目录里有软链：\n${found.join("\n")}`);
	});

	await t.test("install.json 记录了已解析依赖与字节数", () => {
		const state = JSON.parse(readFileSync(join(CURRENT, "install.json"), "utf8"));
		const resolved = state.resolvedDependencies;
		assert.ok(Array.isArray(resolved), "resolvedDependencies 应为数组");
		assert.ok(resolved.length > 0, "resolvedDependencies 为空");
		assert.equal(typeof state.depsBytes, "number");
		assert.ok(state.depsBytes > 0, `depsBytes=${String(state.depsBytes)}`);
		t.diagnostic(`resolvedDependencies=${resolved.length} depsBytes=${state.depsBytes}`);
	});

	await t.test("bin/pitsien-dashboard 导出 PI_TSIEN_EXTENSION_ROOT", () => {
		const wrapper = readFileSync(join(CURRENT, "bin", "pitsien-dashboard"), "utf8");
		assert.match(wrapper, /PI_TSIEN_EXTENSION_ROOT/, "wrapper 没有设置扩展根目录");
	});
});

test("已安装的 Dashboard 用 standalone 配置能列出全部扩展", { timeout: TEST_TIMEOUT_MS }, async (t) => {
	t.diagnostic(`PREFIX=${PREFIX} PORT=${String(PORT)}`);
	assert.equal(Number.isInteger(PORT) && PORT > 0 && PORT < 65_536, true, `端口 ${String(PORT)} 不是合法端口`);
	assert.equal(FORBIDDEN_PORTS.has(PORT), false, `端口 ${String(PORT)} 属于保留端口`);
	if (!existsSync(CURRENT)) {
		t.skip(`没有已安装的 prefix（${CURRENT} 不存在）`);
		return;
	}
	assert.ok(
		await isPortFree(PORT),
		`端口 ${String(PORT)} 已被占用，测试无法安全启动（换端口：PITSEN_EXTENSION_TEST_PORT=<port>）`,
	);

	const tmp = mkdtempSync(join(TMP_BASE, "pi-ext-e2e-"));
	const agentDir = join(tmp, "agent");
	const home = join(tmp, "home");
	mkdirSync(agentDir, { recursive: true });
	mkdirSync(home, { recursive: true });

	const configText = readFileSync(STANDALONE_CONFIG, "utf8");
	const configResolved = configText.split("${PI_TSIEN_EXTENSION_ROOT}").join(EXTENSION_ROOT);
	assert.equal(configResolved.includes("${PI_TSIEN_EXTENSION_ROOT}"), false, "占位符没有被完全替换");
	writeFileSync(join(agentDir, "extensions.config.json"), configResolved);

	// 清单里的 packages[] 来自 settings.json（见文件头注释），用同一份配置生成，保持单一来源。
	const packages = JSON.parse(configResolved).packages.map((entry) => ({ source: entry.source, autoload: entry.autoload !== false }));
	writeFileSync(join(agentDir, "settings.json"), JSON.stringify({ packages }, null, 2));

	let child;
	t.after(async () => {
		if (child) await stopChild(child);
		rmSync(tmp, { recursive: true, force: true });
	});

	const stdout = [];
	const stderr = [];
	child = spawn(process.execPath, [join(CURRENT, "dashboard", "server.mjs")], {
		cwd: CURRENT,
		env: {
			PATH: process.env.PATH ?? "/usr/bin:/bin",
			HOME: home,
			PI_CODING_AGENT_DIR: agentDir,
			PI_TSIEN_EXTENSION_ROOT: EXTENSION_ROOT,
			PI_DASH_PORT: String(PORT),
			NODE_ENV: "production",
		},
		stdio: ["ignore", "pipe", "pipe"],
	});
	child.stdout.setEncoding("utf8");
	child.stderr.setEncoding("utf8");
	child.stdout.on("data", (chunk) => stdout.push(chunk));
	child.stderr.on("data", (chunk) => stderr.push(chunk));

	const logs = () => stdout.join("") + stderr.join("");
	const url = `http://127.0.0.1:${String(PORT)}${EXT_LIST_PATH}`;
	let status;
	let body;
	try {
		const deadline = Date.now() + BOOT_TIMEOUT_MS;
		let lastError = "no attempt";
		while (Date.now() < deadline) {
			if (child.exitCode !== null || child.signalCode !== null) {
				throw new Error(`服务在接口可用前退出（code=${String(child.exitCode)} signal=${String(child.signalCode)}）`);
			}
			try {
				const response = await fetch(url, { signal: AbortSignal.timeout(3_000) });
				const text = await response.text();
				if (response.status === 200) {
					status = response.status;
					body = JSON.parse(text);
					break;
				}
				lastError = `status=${String(response.status)} body=${text.slice(0, 200)}`;
			} catch (error) {
				lastError = error instanceof Error ? error.message : String(error);
			}
			await new Promise((r) => setTimeout(r, 250));
		}
		assert.ok(body !== undefined, `轮询 ${url} 超时 ${String(BOOT_TIMEOUT_MS)}ms（最后一次：${lastError}）`);
	} catch (error) {
		t.diagnostic(`--- server stdout ---\n${stdout.join("").slice(-4000)}`);
		t.diagnostic(`--- server stderr ---\n${stderr.join("").slice(-4000)}`);
		throw error;
	}

	await t.test(`GET ${EXT_LIST_PATH} 返回 200 且 counts.packages >= ${MIN_PACKAGES}`, () => {
		assert.equal(status, 200);
		const counts = body.counts;
		assert.equal(typeof counts, "object");
		assert.ok(counts !== null, "响应里没有 counts");
		assert.equal(typeof counts.packages, "number");
		t.diagnostic(`counts=${JSON.stringify(counts)}`);
		assert.ok(counts.packages >= MIN_PACKAGES, `只列出 ${String(counts.packages)} 个包，少于 ${MIN_PACKAGES}`);
	});

	await t.test("子进程日志不含 Cannot find module（jiti / 依赖可解析）", () => {
		const text = logs();
		assert.equal(text.includes("Cannot find module"), false, `启动日志里有模块解析失败：\n${text.slice(-2000)}`);
	});

	await t.test("SIGTERM 后子进程退出且端口释放", async () => {
		assert.ok(child !== undefined, "子进程没有启动");
		const exit = await stopChild(child);
		assert.equal(exit.forced, false, "子进程需要 SIGKILL，说明 SIGTERM 没有被处理");
		assert.ok(await waitForPortRelease(PORT, SHUTDOWN_TIMEOUT_MS), `端口 ${String(PORT)} 没有释放`);
	});
});