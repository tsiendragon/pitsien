/**
 * `scripts/release/selfhost.test.mjs` — 自足 bundle 的**离线冒烟**：没有源码、没有 node_modules
 * 的环境里，`dist-selfhost/` 能不能独立启动并响应健康检查。
 *
 * 做法
 *   1. 跑 `build-dashboard.mjs --json` 拿最新产物（可用 PITSEN_SELFHOST_SKIP_BUILD=1 复用现成产物）。
 *   2. 把 `apps/dashboard/dist-selfhost` 整个复制到 `/tmp/f-selfhost/dashboard`，只靠临时 HOME /
 *      PI_CODING_AGENT_DIR 运行 `node dashboard/server.mjs`（cwd 在 /tmp/f-selfhost，仓库源码不可见）。
 *      SPA 静态目录复制到 `/tmp/f-selfhost/frontend/dist` —— 这正是 bundle 里
 *      `join(__dirname, '..', 'frontend', 'dist')` 解析出的位置（安装布局同样如此）。
 *   3. 轮询 `http://127.0.0.1:<port>/api/status` 拿到 200 JSON；再断言 `GET /` 返回 200、
 *      content-type 含 text/html、body 含 `<script`（即 SPA 入口，而不是 ENOENT 掉落的 404）。
 *   4. SIGTERM 关闭，确认子进程真的退出；无论成败都清理子进程与临时目录。//127.0.0.1:<port>/api/status` 最多 60s，必须 200 且 body 是 JSON 对象。
 *   4. SIGTERM 关闭，确认子进程真的退出；无论成败都清理子进程与临时目录。
 *
 * 约束
 *   - 端口默认 7788（可用 PITSEN_SELFHOST_PORT 覆盖），拒绝 7777 —— 那是真实 Dashboard。
 *   - 整个用例 90s 超时；子进程泄漏由 t.after 兜底 SIGKILL。
 *
 * 用法
 *   node --test --test-reporter=tap scripts/release/selfhost.test.mjs
 */
import assert from "node:assert/strict";
import { spawn, spawnSync } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, readdirSync, rmSync, cpSync } from "node:fs";
import { createServer } from "node:net";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";

const HERE = dirname(fileURLToPath(import.meta.url));
const REPO_ROOT = resolve(HERE, "../..");
const APP_DIR = join(REPO_ROOT, "apps", "dashboard");
const DIST = join(APP_DIR, "dist-selfhost");
const BUILD_SCRIPT = join(HERE, "build-dashboard.mjs");
const FRONTEND_DIST = join(APP_DIR, "frontend", "dist");

const SANDBOX_ROOT = process.env.PITSEN_SELFHOST_ROOT ?? "/tmp/f-selfhost";
const SANDBOX_APP = join(SANDBOX_ROOT, "dashboard");
const PORT = Number(process.env.PITSEN_SELFHOST_PORT ?? 7788);
const REAL_DASH_PORT = 7777;
const HEALTH_PATH = "/api/status";
const SPA_PATH = "/";
const BOOT_TIMEOUT_MS = 60_000;
const TEST_TIMEOUT_MS = 90_000;
const SHUTDOWN_TIMEOUT_MS = 10_000;

function isPortFree(port) {
	return new Promise((done) => {
		const probe = createServer();
		probe.once("error", () => done(false));
		probe.once("listening", () => probe.close(() => done(true)));
		probe.listen(port, "127.0.0.1");
	});
}

async function waitForHealth(url, timeoutMs, child) {
	const deadline = Date.now() + timeoutMs;
	let lastError = "no attempt";
	while (Date.now() < deadline) {
		if (child.exitCode !== null || child.signalCode !== null) {
			throw new Error(`服务在健康检查通过前退出（code=${child.exitCode} signal=${child.signalCode}）`);
		}
		try {
			const response = await fetch(url, { signal: AbortSignal.timeout(3_000) });
			const body = await response.text();
			if (response.status === 200 && body.trim().startsWith("{")) {
				return { status: response.status, body, elapsedMs: timeoutMs - (deadline - Date.now()) };
			}
			lastError = `status=${response.status} body=${body.slice(0, 120)}`;
		} catch (error) {
			lastError = error instanceof Error ? error.message : String(error);
		}
		await new Promise((r) => setTimeout(r, 250));
	}
	throw new Error(`健康检查超时 ${timeoutMs}ms（最后一次：${lastError}）`);
}

function stopChild(child) {
	return new Promise((done) => {
		if (child.exitCode !== null || child.signalCode !== null) {
			done({ code: child.exitCode, signal: child.signalCode, forced: false });
			return;
		}
		const forcedTimer = setTimeout(() => {
			child.kill("SIGKILL");
		}, SHUTDOWN_TIMEOUT_MS);
		child.once("exit", (code, signal) => {
			clearTimeout(forcedTimer);
			done({ code, signal, forced: signal === "SIGKILL" });
		});
		child.kill("SIGTERM");
	});
}

test(
	"dist-selfhost 在无源码环境独立启动并 200 /api/status + 200 GET /",
	{ timeout: TEST_TIMEOUT_MS },
	async (t) => {
		t.diagnostic(`REPO_ROOT=${REPO_ROOT} SANDBOX=${SANDBOX_ROOT} PORT=${PORT}`);
		assert.notEqual(PORT, REAL_DASH_PORT, "禁止使用真实 Dashboard 端口 7777");

		// 1) 构建（幂等），拿摘要。
		let build;
		if (process.env.PITSEN_SELFHOST_SKIP_BUILD === "1" && existsSync(join(DIST, "server.mjs"))) {
			build = { bundle: "apps/dashboard/dist-selfhost/server.mjs", skipped: true };
			// 复用现成产物时拿不到摘要，只能按环境变量推断：设了 PITSEN_PTY_NODEDIR 即重建路径。
			build.ptyMode = process.env.PITSEN_PTY_NODEDIR ? "rebuilt" : "prebuilt";
		} else {
			const result = spawnSync(process.execPath, [BUILD_SCRIPT, "--json"], {
				cwd: REPO_ROOT,
				encoding: "utf8",
				timeout: 120_000,
			});
			assert.equal(result.status, 0, `构建失败（exit ${result.status}）：\n${result.stdout}\n${result.stderr}`);
			build = JSON.parse(result.stdout);
		}
		t.diagnostic(
			`bundle=${build.bundle} bundleBytes=${build.bundleBytes ?? "?"} ptyFiles=${build.ptyFiles ?? "?"} ptyMode=${build.ptyMode ?? "?"}`,
		);
		if (build.ptyWarning) t.diagnostic(`pty 警告：${build.ptyWarning}`);

		// 2) 沙箱：只复制 dist-selfhost，制造“没有源码和 node_modules”的环境。
		rmSync(SANDBOX_ROOT, { recursive: true, force: true });
		mkdirSync(SANDBOX_ROOT, { recursive: true });
		cpSync(DIST, SANDBOX_APP, { recursive: true, dereference: true });
		
		assert.ok(existsSync(join(FRONTEND_DIST, "index.html")), `缺少 SPA 入口 ${join(FRONTEND_DIST, "index.html")}（先跑 npm run bootstrap）`);
		cpSync(FRONTEND_DIST, join(SANDBOX_ROOT, "frontend", "dist"), { recursive: true, dereference: true });

		const home = mkdtempSync(join(tmpdir(), "f-selfhost-home-"));
		const agentDir = mkdtempSync(join(tmpdir(), "f-selfhost-agent-"));
		t.after(() => {
			rmSync(SANDBOX_ROOT, { recursive: true, force: true });
			rmSync(home, { recursive: true, force: true });
			rmSync(agentDir, { recursive: true, force: true });
		});

		let child;
		t.after(async () => {
			if (child) await stopChild(child);
		});

		await t.test("沙箱里只有 bundle 与 node-pty，没有任何源码/依赖树", () => {
			const entries = readdirSync(SANDBOX_APP).sort();
			assert.deepEqual(entries, ["node_modules", "server.mjs"]);
			assert.deepEqual(readdirSync(join(SANDBOX_APP, "node_modules")).sort(), ["node-pty"]);
			assert.ok(!existsSync(join(SANDBOX_APP, "backend")), "不应包含 backend 源码");
			assert.ok(!existsSync(join(SANDBOX_APP, "package.json")), "不应包含 package.json 依赖声明");
			assert.ok(existsSync(join(SANDBOX_APP, "node_modules", "node-pty", "build", "Release")));
			// 加载 + 自然退出：用落盘哨兵确认 require 真的成功了（POSIX 上管道里的 console.log 会因
			// 进程崩溃而丢失，只看 stdout 会把「加载后崩」误判成「加载不了」），再看退出方式。
			// 重建路径退出异常 = 链接了另一套 libnode，必须失败；prebuilt 路径只在加载失败时失败，
			// 退出阶段异常写进 diagnostic（这正是正式发布要带 PITSEN_PTY_NODEDIR 重建的理由）。
			const markerFile = join(mkdtempSync(join(tmpdir(), "f-selfhost-pty-")), "loaded");
			t.after(() => rmSync(dirname(markerFile), { recursive: true, force: true }));
			const native = spawnSync(
				process.execPath,
				[
					"-e",
					`require(${JSON.stringify(join(SANDBOX_APP, "node_modules", "node-pty"))});` +
						`require("node:fs").writeFileSync(${JSON.stringify(markerFile)}, "loaded");`,
				],
				{ encoding: "utf8", timeout: 10_000 },
			);
			const detail = `code=${native.status} signal=${native.signal}\n${native.stdout}\n${native.stderr}`;
			assert.ok(existsSync(markerFile), `node-pty 应在 ${process.version} 加载成功：${detail}`);
			const cleanExit = native.status === 0 && native.signal === null && !native.error;
			if (build.ptyMode === "rebuilt") {
				assert.ok(cleanExit, `重建后的 node-pty 应在 ${process.version} 自然退出：${detail}`);
			} else if (!cleanExit) {
				t.diagnostic(`prebuilt node-pty 加载正常但退出异常（正式发布应带 PITSEN_PTY_NODEDIR 重建）：${detail}`);
			}
		});

		await t.test("沙箱里的 SPA 位于 bundle 期望的 ../frontend/dist", () => {
			assert.ok(existsSync(join(SANDBOX_ROOT, "frontend", "dist", "index.html")), "服务器将从这里 serve index.html");
		});

		// 3) 端口必须空闲（避免撞上真实实例或上一轮残留）。
		assert.ok(await isPortFree(PORT), `端口 ${PORT} 已被占用，测试无法安全启动`);

		// 4) 启动 + 轮询。
		const stdout = [];
		const stderr = [];
		child = spawn(process.execPath, [join("dashboard", "server.mjs")], {
			cwd: SANDBOX_ROOT,
			env: {
				PATH: process.env.PATH ?? "/usr/bin:/bin",
				HOME: home,
				PI_CODING_AGENT_DIR: agentDir,
				PI_DASH_PORT: String(PORT),
				NODE_ENV: "production",
			},
			stdio: ["ignore", "pipe", "pipe"],
		});
		child.stdout.setEncoding("utf8");
		child.stderr.setEncoding("utf8");
		child.stdout.on("data", (chunk) => stdout.push(chunk));
		child.stderr.on("data", (chunk) => stderr.push(chunk));

		const url = `http://127.0.0.1:${PORT}${HEALTH_PATH}`;
		const rootUrl = `http://127.0.0.1:${PORT}/`;
		const startedAt = Date.now();
		let health;
		try {
			health = await waitForHealth(url, BOOT_TIMEOUT_MS, child);
		} catch (error) {
			t.diagnostic(`--- server stdout ---\n${stdout.join("").slice(-4000)}`);
			t.diagnostic(`--- server stderr ---\n${stderr.join("").slice(-4000)}`);
			throw error;
		}
		const elapsedMs = Date.now() - startedAt;

		await t.test(`${HEALTH_PATH} 返回 200 且 body 是 JSON`, () => {
			assert.equal(health.status, 200);
			const parsed = JSON.parse(health.body);
			assert.equal(typeof parsed, "object");
			assert.ok(parsed !== null);
		});

		
		await t.test(`GET ${SPA_PATH} 返回 200 的 SPA 页面`, async () => {
			const response = await fetch(rootUrl, { signal: AbortSignal.timeout(5_000) });
			const body = await response.text();
			assert.equal(response.status, 200, `GET / 应为 200，实际 ${response.status}（body=${body.slice(0, 200)}）`);
			assert.match(
				response.headers.get("content-type") ?? "",
				/text\/html/,
				`GET / 的 content-type 应含 text/html，实际 ${response.headers.get("content-type")}`,
			);
			assert.match(body, /<script/, "GET / 的 body 应是 SPA 入口（含 <script>），不是 404 页面");

			
			const again = await fetch(url, { signal: AbortSignal.timeout(5_000) });
			assert.equal(again.status, 200, `GET ${HEALTH_PATH} 仍应为 200`);
			await again.text();
		});
		t.diagnostic(`HTTP 200 用时 ${elapsedMs}ms`);
		t.diagnostic(`body=${health.body.slice(0, 200)}`);

		// 5) SIGTERM 优雅退出。
		const stopStartedAt = Date.now();
		const exit = await stopChild(child);
		await t.test("SIGTERM 后子进程退出，且未用 SIGKILL 兜底", () => {
			assert.equal(exit.forced, false, "子进程未在超时内响应 SIGTERM");
			assert.ok(
				exit.code === 0 || exit.signal === "SIGTERM",
				`意外退出方式 code=${exit.code} signal=${exit.signal}`,
			);
		});
		t.diagnostic(`关停用时 ${Date.now() - stopStartedAt}ms（code=${exit.code} signal=${exit.signal}）`);
	},
);