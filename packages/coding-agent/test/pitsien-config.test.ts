import { spawn } from "node:child_process";
import { mkdirSync, mkdtempSync, readFileSync, rmSync, statSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, relative } from "node:path";
import { fileURLToPath } from "node:url";
import { afterEach, describe, expect, it } from "vitest";
import {
	type ConfigRecord,
	createPitsienConfigStore,
	importPitsienConfigMigration,
	isDefaultPitsienAgentDir,
	parsePitsienConfigDocument,
	previewPitsienConfigMigration,
	resolveLegacyConfigPaths,
	resolvePitsienConfigPaths,
} from "../src/core/pitsien-config/index.ts";

// Child processes run the package's TypeScript sources directly: the shim registers jiti's
// transform, which every supported Node version provides, unlike built-in type stripping.
const typescriptRegister = fileURLToPath(new URL("./fixtures/typescript-register.mjs", import.meta.url));
const processFixture = fileURLToPath(new URL("./fixtures/pitsien-config-process.ts", import.meta.url));
const cliPath = fileURLToPath(new URL("../src/core/pitsien-config/cli.ts", import.meta.url));
const temporaryDirectories: string[] = [];

function fixture(): { root: string; agentDir: string; dashboardPath: string; configPath: string } {
	const root = mkdtempSync(join(tmpdir(), "pitsien-config-test-"));
	temporaryDirectories.push(root);
	return {
		root,
		agentDir: join(root, "isolated-agent"),
		dashboardPath: join(root, "legacy-dashboard.json"),
		configPath: join(root, "xdg", "pitsien", "config.json"),
	};
}

afterEach(() => {
	for (const directory of temporaryDirectories.splice(0)) rmSync(directory, { recursive: true, force: true });
});

function writeJson(path: string, value: ConfigRecord): string {
	mkdirSync(dirname(path), { recursive: true });
	const bytes = `${JSON.stringify(value, null, 2)}\n`;
	writeFileSync(path, bytes, "utf8");
	return bytes;
}

function readJson(path: string): ConfigRecord {
	return JSON.parse(readFileSync(path, "utf8")) as ConfigRecord;
}

async function runNode(
	args: string[],
	env?: Record<string, string | undefined>,
): Promise<{
	code: number | null;
	stdout: string;
	stderr: string;
}> {
	return new Promise((resolveProcess, reject) => {
		const child = spawn(process.execPath, ["--import", typescriptRegister, ...args], {
			env: { ...process.env, ...env },
			stdio: ["ignore", "pipe", "pipe"],
		});
		let stdout = "";
		let stderr = "";
		child.stdout.on("data", (chunk) => {
			stdout += String(chunk);
		});
		child.stderr.on("data", (chunk) => {
			stderr += String(chunk);
		});
		child.once("error", reject);
		child.once("close", (code) => resolveProcess({ code, stdout, stderr }));
	});
}

describe("unified config paths and opt-in", () => {
	it("shares the default-agent predicate with consumers and isolates custom paths", () => {
		const homeDir = "/fixture/home";
		const defaultAgentDir = join(homeDir, ".pi", "agent");
		expect(isDefaultPitsienAgentDir(defaultAgentDir, homeDir)).toBe(true);
		expect(isDefaultPitsienAgentDir(join(defaultAgentDir, "."), homeDir)).toBe(true);
		expect(isDefaultPitsienAgentDir(join(homeDir, "custom-agent"), homeDir)).toBe(false);
	});

	it("uses XDG and explicit paths while leaving the isolated Pi source independent", () => {
		const homeDir = "/fixture/home";
		expect(resolvePitsienConfigPaths({ homeDir, env: {} }).configPath).toBe(
			join(homeDir, ".config", "pitsien", "config.json"),
		);
		expect(resolvePitsienConfigPaths({ homeDir, env: { XDG_CONFIG_HOME: "/fixture/xdg" } }).configPath).toBe(
			join("/fixture/xdg", "pitsien", "config.json"),
		);
		const paths = resolveLegacyConfigPaths({
			homeDir,
			configPath: "/fixture/unified.json",
			env: { PITSIEN_CONFIG_FILE: "/ignored-when-explicit.json", PI_CODING_AGENT_DIR: "/fixture/pi-agent" },
		});
		expect(paths.piSettingsPath).toBe("/fixture/pi-agent/settings.json");
		expect(paths.configPath).toBe("/fixture/unified.json");
	});

	it("does not create anything or opt in for an absent file or section", async () => {
		const { root, configPath } = fixture();
		const store = createPitsienConfigStore({ configPath });
		expect(await store.read()).toEqual({ kind: "absent", path: configPath });
		expect(await store.readSection("pi")).toBeUndefined();
		expect(readJsonSafe(configPath)).toBeUndefined();
		expect(() => statSync(join(root, "xdg"))).toThrow();

		await store.updateSection("dashboard", () => ({ roots: ["fixture"] }));
		expect(await store.readSection("pi")).toBeUndefined();
		expect(readJson(configPath).pi).toBeUndefined();
	});

	it("rejects malformed or unsupported files without replacing them", () => {
		expect(() => parsePitsienConfigDocument("{ broken")).toThrowError(
			expect.objectContaining({ code: "invalid-config" }),
		);
		expect(() => parsePitsienConfigDocument('{"version":2}')).toThrowError(
			expect.objectContaining({ code: "invalid-config" }),
		);
		expect(() => parsePitsienConfigDocument('{"version":1,"pi":[]}')).toThrowError(
			expect.objectContaining({ code: "invalid-config" }),
		);
	});
});

describe("locked section updates", () => {
	it("preserves other sections and fresh writes from separate processes", async () => {
		const { root, configPath } = fixture();
		const barrierPath = join(root, "barrier.jsonl");
		const markerPath = join(root, "completed.jsonl");
		const count = 8;
		const children = Array.from({ length: count }, (_value, index) => {
			const section = index % 2 === 0 ? "pi" : "dashboard";
			const marker = `marker-${index}`;
			return runNode([processFixture, "write", configPath, barrierPath, section, marker, markerPath]);
		});
		await waitForLines(barrierPath, count);
		const results = await Promise.all(children);
		for (const result of results) expect(result, result.stderr).toMatchObject({ code: 0 });
		const document = readJson(configPath);
		const pi = document.pi as ConfigRecord;
		const dashboard = document.dashboard as ConfigRecord;
		expect(pi.version).toBe(1);
		expect(dashboard.version).toBe(1);
		// Each section keeps every marker written by the children that own it: a lost update would drop one.
		// Order is scheduler-dependent, so compare sorted sets.
		expect(((pi.settings as ConfigRecord).markers as string[]).sort()).toEqual([
			"marker-0",
			"marker-2",
			"marker-4",
			"marker-6",
		]);
		expect(((dashboard.settings as ConfigRecord).markers as string[]).sort()).toEqual([
			"marker-1",
			"marker-3",
			"marker-5",
			"marker-7",
		]);
		expect((await readFileSync(markerPath, "utf8")).trim().split("\n")).toHaveLength(count);
	});

	it("detects a writer that bypasses the lock instead of silently overwriting it", async () => {
		const { root, configPath } = fixture();
		const store = createPitsienConfigStore({ configPath });
		writeJson(configPath, { version: 1, pi: { version: 1, settings: { before: true } } });
		const ready = join(root, "mutator-ready");
		const proceed = join(root, "proceed");
		const pending = store.updateSection("pi", async () => {
			writeFileSync(ready, "ready");
			await waitForFile(proceed);
			return { expected: true };
		});
		await waitForFile(ready);
		writeJson(configPath, { version: 1, dashboard: { version: 1, settings: { external: true } } });
		writeFileSync(proceed, "proceed");
		await expect(pending).rejects.toMatchObject({ code: "conflict", path: configPath });
		expect(readJson(configPath).dashboard).toEqual({ version: 1, settings: { external: true } });
	});

	it("fails with locked while a live process owns the lock", async () => {
		const { root, configPath } = fixture();
		const store = createPitsienConfigStore({ configPath });
		const contender = createPitsienConfigStore({ configPath, timeoutMs: 200 });
		const ready = join(root, "lock-ready");
		const release = join(root, "lock-release");
		const holding = store.updateSection("pi", async () => {
			writeFileSync(ready, "ready");
			await waitForFile(release);
			return { owner: true };
		});
		await waitForFile(ready);
		await expect(contender.updateSection("dashboard", () => ({ loser: true }))).rejects.toMatchObject({
			code: "locked",
		});
		writeFileSync(release, "release");
		await holding;
		expect(readJson(configPath).dashboard).toBeUndefined();
	});
});

describe("Pi package writes against fresh unified state", () => {
	it("preserves intervening writer edits and intentional removals during install and remove", async () => {
		const { root, configPath } = fixture();
		const home = join(root, "home");
		const agentDir = join(home, ".pi", "agent");
		const project = join(root, "project");
		const first = join(root, "fixture-one");
		const second = join(root, "fixture-two");
		for (const [path, name] of [
			[first, "fixture-one"],
			[second, "fixture-two"],
		]) {
			writeJson(join(path, "package.json"), { name, version: "1.0.0", pi: {} });
		}
		writeJson(join(agentDir, "settings.json"), { lastChangelogVersion: "runtime-state" });
		writeJson(configPath, {
			version: 1,
			pi: {
				version: 1,
				settings: {
					packages: [first],
					nested: { retained: true },
					removeBeforeInstall: true,
					removeBeforeRemove: true,
				},
			},
			dashboard: { version: 1, settings: { retained: true } },
		});
		const store = createPitsienConfigStore({ configPath });

		async function runPackageOperation(
			action: "install" | "remove",
			source: string,
			writerMarker: string,
			removedField: string,
		): Promise<void> {
			const ready = join(root, `${action}-ready`);
			const proceed = join(root, `${action}-proceed`);
			const writerReady = join(root, `${action}-writer-ready`);
			const child = runNode(
				[processFixture, "stale-package", configPath, project, agentDir, source, ready, proceed, action],
				{ HOME: home, PI_CODING_AGENT_DIR: agentDir, PI_OFFLINE: "1" },
			);
			await waitForFile(ready);
			const writer = store.updateSection("pi", async (current) => {
				writeFileSync(writerReady, "ready");

				await waitForFile(join(agentDir, "settings.json.lock"));
				const updated = { ...current, [writerMarker]: true };
				delete updated[removedField];
				return updated;
			});
			await waitForFile(writerReady);
			writeFileSync(proceed, "proceed");
			const [result] = await Promise.all([child, writer]);
			expect(result, result.stderr).toMatchObject({ code: 0 });
			expect(result.stdout).toContain(`${action} complete`);
		}

		await runPackageOperation("install", second, "fromInstallWriter", "removeBeforeInstall");
		let document = readJson(configPath);
		let settings = (document.pi as ConfigRecord).settings as ConfigRecord;
		expect(settings.packages).toEqual([first, relative(agentDir, second)]);
		expect(settings.fromInstallWriter).toBe(true);
		expect(settings.removeBeforeInstall).toBeUndefined();
		expect(settings.removeBeforeRemove).toBe(true);
		expect(settings.nested).toEqual({ retained: true });

		await runPackageOperation("remove", first, "fromRemoveWriter", "removeBeforeRemove");
		document = readJson(configPath);
		settings = (document.pi as ConfigRecord).settings as ConfigRecord;
		expect(settings.packages).toEqual([relative(agentDir, second)]);
		expect(settings.fromInstallWriter).toBe(true);
		expect(settings.fromRemoveWriter).toBe(true);
		expect(settings.removeBeforeRemove).toBeUndefined();
		expect(document.dashboard).toEqual({ version: 1, settings: { retained: true } });
		expect(readJson(join(agentDir, "settings.json"))).toEqual({ lastChangelogVersion: "runtime-state" });
	});
});

describe("explicit migration", () => {
	it("previews without values, excludes runtime and credential stores, and leaves legacy bytes unchanged", async () => {
		const { agentDir, dashboardPath, configPath } = fixture();
		const piBytes = writeJson(join(agentDir, "settings.json"), {
			defaultModel: "fixture-model-value",
			theme: "fixture-theme-value",
			lastChangelogVersion: "fixture-changelog-value",
			nested: { preserved: true },
		});
		const dashboardBytes = writeJson(dashboardPath, {
			liveSessions: {
				roots: ["/fixture/secret-root"],
				launch: { command: "fixture-secret-launcher", args: ["--private-flag"] },
			},
			vault: { path: "/fixture/private-vault" },
		});
		const modelsBytes = writeJson(join(agentDir, "models.json"), {
			providers: {
				// 假凭据，本用例断言迁移预览不得输出任何凭据值；行尾标记避免扫描器跨行识别
				fixture: { apiKey: "fixture-secret-key" }, // secret-guard:allow
			},
		});
		const authBytes = writeJson(join(agentDir, "auth.json"), { fixture: { token: "fixture-secret-token" } });
		const options = { configPath, agentDir, dashboardPath };
		const preview = await previewPitsienConfigMigration(options);
		const output = JSON.stringify(preview);
		expect(preview.canImport).toBe(true);
		// Preview summarizes what import would carry over; runtime state such as lastChangelogVersion is
		// excluded here and named in `excluded` instead.
		expect(preview.pi.fields).toEqual(["defaultModel", "nested", "theme"]);
		expect(preview.excluded).toContain("pi.lastChangelogVersion");
		expect(preview.warnings).toHaveLength(1);
		for (const secret of [
			"fixture-model-value",
			"fixture-secret-root",
			"fixture-secret-launcher",
			"--private-flag",
		]) {
			expect(output).not.toContain(secret);
		}
		expect(readJsonSafe(configPath)).toBeUndefined();
		expect(readFileSync(join(agentDir, "settings.json"), "utf8")).toBe(piBytes);
		expect(readFileSync(dashboardPath, "utf8")).toBe(dashboardBytes);

		expect((await importPitsienConfigMigration(options)).outcome).toBe("imported");
		const imported = readJson(configPath);
		expect(imported.version).toBe(1);
		expect(imported.pi).toEqual({
			version: 1,
			settings: { defaultModel: "fixture-model-value", theme: "fixture-theme-value", nested: { preserved: true } },
		});
		expect((imported.dashboard as ConfigRecord).settings).toEqual(readJson(dashboardPath));
		expect(readFileSync(join(agentDir, "settings.json"), "utf8")).toBe(piBytes);
		expect(readFileSync(dashboardPath, "utf8")).toBe(dashboardBytes);
		expect(readFileSync(join(agentDir, "models.json"), "utf8")).toBe(modelsBytes);
		expect(readFileSync(join(agentDir, "auth.json"), "utf8")).toBe(authBytes);
		if (process.platform !== "win32") expect(statSync(configPath).mode & 0o777).toBe(0o600);

		const beforeConflict = readFileSync(configPath, "utf8");
		expect((await importPitsienConfigMigration(options)).outcome).toBe("target-exists");
		expect(readFileSync(configPath, "utf8")).toBe(beforeConflict);
	});

	it("does nothing when both legacy sources are absent", async () => {
		const { root, agentDir, dashboardPath, configPath } = fixture();
		expect((await importPitsienConfigMigration({ configPath, agentDir, dashboardPath })).outcome).toBe(
			"nothing-to-import",
		);
		expect(readJsonSafe(configPath)).toBeUndefined();
		expect(() => statSync(root)).not.toThrow();
	});

	it("never overwrites when two imports race", async () => {
		const { root, agentDir, dashboardPath, configPath } = fixture();
		writeJson(join(agentDir, "settings.json"), { defaultModel: "race-source" });
		const results = await Promise.all([
			runNode([processFixture, "import", configPath, join(root, "unused"), "pi", "first"], {
				FIXTURE_AGENT_DIR: agentDir,
				FIXTURE_DASHBOARD_PATH: dashboardPath,
			}),
			runNode([processFixture, "import", configPath, join(root, "unused"), "pi", "second"], {
				FIXTURE_AGENT_DIR: agentDir,
				FIXTURE_DASHBOARD_PATH: dashboardPath,
			}),
		]);
		const outcomes = results.map((result) => result.stdout.trim()).sort();
		expect(outcomes).toEqual(["imported", "target-exists"]);
		expect(readJson(configPath).pi).toEqual({ version: 1, settings: { defaultModel: "race-source" } });
	});

	it("reports no source values in CLI preview and returns a conflict for an existing target", async () => {
		const { agentDir, dashboardPath, configPath } = fixture();
		writeJson(join(agentDir, "settings.json"), { defaultModel: "fixture-cli-model-value" });
		writeJson(dashboardPath, { liveSessions: { launch: { command: "fixture-cli-secret-command" } } });
		const preview = await runNode([
			cliPath,
			"preview",
			"--config",
			configPath,
			"--agent-dir",
			agentDir,
			"--dashboard",
			dashboardPath,
		]);
		expect(preview.code).toBe(0);
		expect(preview.stdout).not.toContain("fixture-cli-model-value");
		expect(preview.stdout).not.toContain("fixture-cli-secret-command");
		expect(preview.stderr).toBe("");
		const imported = await runNode([
			cliPath,
			"import",
			"--config",
			configPath,
			"--agent-dir",
			agentDir,
			"--dashboard",
			dashboardPath,
		]);
		expect(imported.code).toBe(0);
		const conflict = await runNode([
			cliPath,
			"import",
			"--config",
			configPath,
			"--agent-dir",
			agentDir,
			"--dashboard",
			dashboardPath,
		]);
		expect(conflict.code).toBe(1);
		expect(JSON.parse(conflict.stdout).outcome).toBe("target-exists");
	});
});

function readJsonSafe(path: string): ConfigRecord | undefined {
	try {
		return readJson(path);
	} catch (error) {
		if (typeof error === "object" && error !== null && "code" in error && error.code === "ENOENT") return undefined;
		throw error;
	}
}

async function waitForFile(path: string): Promise<void> {
	for (let attempt = 0; attempt < 500; attempt += 1) {
		try {
			statSync(path);
			return;
		} catch (error) {
			if (!(typeof error === "object" && error !== null && "code" in error && error.code === "ENOENT")) throw error;
		}
		await new Promise((resolveWait) => setTimeout(resolveWait, 10));
	}
	throw new Error("fixture synchronization timed out");
}

async function waitForLines(path: string, count: number): Promise<void> {
	for (let attempt = 0; attempt < 500; attempt += 1) {
		try {
			if (readFileSync(path, "utf8").trim().split("\n").filter(Boolean).length >= count) return;
		} catch (error) {
			if (!(typeof error === "object" && error !== null && "code" in error && error.code === "ENOENT")) throw error;
		}
		await new Promise((resolveWait) => setTimeout(resolveWait, 10));
	}
	throw new Error("fixture process barrier timed out");
}
