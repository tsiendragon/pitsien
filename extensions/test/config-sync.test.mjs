import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";

import {
	ConfigSyncError,
	acquireConfigLock,
	configLockPath,
	fileFingerprint,
	mutateSettings,
	planConfigSync,
	readConfigState,
	readLockInfo,
	restoreBackup,
	syncConfig,
	withConfigLock,
} from "../scripts/config-sync/index.mjs";

const MODULE_PATH = resolve(dirname(fileURLToPath(import.meta.url)), "..", "scripts", "config-sync", "index.mjs");

function workspace(prefix = "pi-config-sync-") {
	const root = mkdtempSync(join(tmpdir(), prefix));
	const agentDir = join(root, "agent");
	const repoRoot = join(root, "pi-tsien-extension");
	mkdirSync(agentDir, { recursive: true });
	mkdirSync(join(repoRoot, "extensions"), { recursive: true });
	return { root, agentDir, repoRoot, configPath: join(agentDir, "extensions.config.json") };
}

function writeJson(path, value) {
	mkdirSync(dirname(path), { recursive: true });
	writeFileSync(path, `${JSON.stringify(value, null, 2)}\n`, "utf8");
}

function readJson(path) {
	return JSON.parse(readFileSync(path, "utf8"));
}

/** A declaration whose single package is a local checkout, so no marketplace is needed. */
function writeDeclaration({ agentDir, repoRoot, configPath, extensionNames = ["goal.ts"], extra = {} }) {
	for (const name of extensionNames) writeFileSync(join(repoRoot, "extensions", name), "export default {};\n");
	writeJson(configPath, {
		version: 1,
		packages: [{ id: "tsien", source: "${PI_TSIEN_EXTENSION_ROOT}" }],
		loadOrder: extensionNames.map((name) => ({ package: "tsien", path: `extensions/${name}` })),
		prune: { packages: true, extensions: true, autoDiscoveredExtensions: "quarantine" },
		...extra,
	});
	void agentDir;
}

function syncOptions(context, extra = {}) {
	return {
		agentDir: context.agentDir,
		configPath: context.configPath,
		repoRoot: context.repoRoot,
		env: { HOME: context.root },
		...extra,
	};
}

/** Two writers in two processes, both told to hold the lock while the other one tries. */
function concurrentSyncWorker(agentDir, configPath, repoRoot, home, holdMs) {
	const source = `
import { syncConfig } from ${JSON.stringify(MODULE_PATH)};
const [agentDir, configPath, repoRoot, home, holdMs] = process.argv.slice(1);
const result = await syncConfig({
  agentDir, configPath, repoRoot, env: { HOME: home },
  timeoutMs: 20_000, staleMs: 60_000,
});
process.stdout.write(JSON.stringify({ changed: result.changed, fingerprints: result.fingerprints }));
await new Promise((resolveDone) => setTimeout(resolveDone, Number(holdMs)));
`;
	return new Promise((resolveWorker, rejectWorker) => {
		const child = spawn(process.execPath, ["--input-type=module", "-e", source, agentDir, configPath, repoRoot, home, String(holdMs)], {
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
		child.on("error", rejectWorker);
		child.on("close", (code) => {
			if (code !== 0) {
				rejectWorker(new Error(`worker exited with ${String(code)}: ${stderr}`));
				return;
			}
			resolveWorker(JSON.parse(stdout));
		});
	});
}

test("sync applies the declaration, backs up the old file and reports fingerprints", async () => {
	const context = workspace();
	writeDeclaration(context);
	writeJson(join(context.agentDir, "settings.json"), { theme: "dark", packages: [], extensions: [] });

	const result = await syncConfig(syncOptions(context));

	assert.equal(result.changed, true);
	assert.equal(result.plan.packageAdds.length, 1);
	assert.deepEqual(result.plan.unmanagedPackages, []);
	const settings = readJson(join(context.agentDir, "settings.json"));
	assert.equal(settings.theme, "dark", "keys the service does not own survive the write");
	assert.deepEqual(settings.packages, [{ source: context.repoRoot, autoload: false }]);
	assert.deepEqual(settings.extensions, [join(context.repoRoot, "extensions", "goal.ts")]);

	assert.equal(result.backup.hadSettings, true);
	assert.deepEqual(readJson(result.backup.settingsPath), { theme: "dark", packages: [], extensions: [] });
	assert.deepEqual(readJson(result.backup.configPath), readJson(context.configPath));
	assert.match(result.backup.settingsPath, /backups[/\\]settings-.*\.json$/);
	assert.equal(result.fingerprints.settings, await fileFingerprint(join(context.agentDir, "settings.json")));
	assert.equal(existsSync(configLockPath(context.agentDir)), false, "the lock is released after the write");

	const second = await syncConfig(syncOptions(context));
	assert.equal(second.changed, false);
	assert.equal(second.backup, null, "a no-op run writes no backup");
});

test("strict sync keeps extensions that are not in the declaration and only prunes when asked", async () => {
	const context = workspace();
	writeDeclaration(context);
	const dashboardExtension = join(context.agentDir, "extensions", "dashboard-added.ts");
	writeFileSync(join(context.repoRoot, "extensions", "goal.ts"), "export default {};\n");
	mkdirSync(dirname(dashboardExtension), { recursive: true });
	writeFileSync(dashboardExtension, "export default {};\n");
	writeJson(join(context.agentDir, "settings.json"), {
		packages: [{ source: "npm:extra", autoload: true }],
		extensions: [dashboardExtension],
	});

	const strict = await syncConfig(syncOptions(context));
	assert.deepEqual(strict.plan.unmanagedExtensions, [dashboardExtension]);
	assert.deepEqual(strict.plan.prunedExtensions, []);
	let settings = readJson(join(context.agentDir, "settings.json"));
	assert.ok(settings.extensions.includes(dashboardExtension), "an undeclared extension is never silently dropped");
	assert.deepEqual(settings.packages, [
		{ source: context.repoRoot, autoload: false },
		{ source: "npm:extra", autoload: true },
	]);

	const pruned = await syncConfig(syncOptions(context, { pruneUnmanaged: true }));
	assert.deepEqual(pruned.plan.prunedExtensions, [dashboardExtension]);
	settings = readJson(join(context.agentDir, "settings.json"));
	assert.deepEqual(settings.extensions, [join(context.repoRoot, "extensions", "goal.ts")]);
	assert.deepEqual(settings.packages, [{ source: context.repoRoot, autoload: false }]);
});

test("auto-discovered extension files the declaration does not list are quarantined, not deleted", async () => {
	const context = workspace();
	writeDeclaration(context);
	const stray = join(context.agentDir, "extensions", "stray.mjs");
	mkdirSync(dirname(stray), { recursive: true });
	writeFileSync(stray, "export default {};\n");
	writeJson(join(context.agentDir, "settings.json"), { packages: [], extensions: [] });

	const result = await syncConfig(syncOptions(context));

	assert.deepEqual(result.plan.autoExtensionRemovals, ["stray.mjs"]);
	assert.equal(existsSync(stray), false);
	assert.equal(result.quarantine.moved.length, 1);
	assert.equal(existsSync(result.quarantine.moved[0].to), true);
});

test("a stale expected fingerprint is rejected as conflict and nothing is written", async () => {
	const context = workspace();
	writeDeclaration(context);
	writeJson(join(context.agentDir, "settings.json"), { theme: "dark", packages: [], extensions: [] });
	const before = await readConfigState(syncOptions(context));

	// Another writer (a `pi install`, or a Dashboard route) changes the file after the caller read it.
	writeJson(join(context.agentDir, "settings.json"), { theme: "light", packages: [], extensions: [] });
	const after = await readConfigState(syncOptions(context));
	assert.notEqual(before.fingerprints.settings, after.fingerprints.settings);

	await assert.rejects(
		syncConfig(syncOptions(context, { expectedFingerprint: before.fingerprints })),
		(error) => {
			assert.ok(error instanceof ConfigSyncError);
			assert.equal(error.code, "conflict");
			assert.deepEqual(error.details.changed, ["settings"]);
			return true;
		},
	);
	assert.deepEqual(readJson(join(context.agentDir, "settings.json")), {
		theme: "light",
		packages: [],
		extensions: [],
	});
	assert.equal(existsSync(join(context.agentDir, "backups")), false, "a rejected write creates no backup");

	const retried = await syncConfig(syncOptions(context, { expectedFingerprint: after.fingerprints }));
	assert.equal(retried.changed, true);
});

test("a change made outside the lock between the read and the rename aborts the write", async () => {
	const context = workspace();
	const settingsPath = join(context.agentDir, "settings.json");
	writeJson(settingsPath, { packages: [], extensions: [] });

	// A writer that ignores the lock: it edits the file after this service read and fingerprinted it but
	// before the rename. The pre-rename re-check must turn that into a conflict instead of a lost edit.
	const foreignBody = `${JSON.stringify({ packages: ["npm:foreign"], extensions: [] }, null, 2)}\n`;
	await assert.rejects(
		mutateSettings({
			agentDir: context.agentDir,
			mutate: (settings) => {
				writeFileSync(settingsPath, foreignBody, "utf8");
				return { ...settings, theme: "clobbered" };
			},
		}),
		(error) => {
			assert.equal(error.code, "conflict");
			assert.equal(error.details.path, settingsPath);
			return true;
		},
	);
	assert.equal(readFileSync(settingsPath, "utf8"), foreignBody, "the foreign write survives the aborted one");
	assert.deepEqual(
		readdirSync(context.agentDir).filter((name) => name.includes(".config-sync-")),
		[],
		"the aborted write removes its temp file",
	);
});

test("malformed settings.json is reported as invalid-settings and never overwritten", async () => {
	const context = workspace();
	writeDeclaration(context);
	writeFileSync(join(context.agentDir, "settings.json"), "{ not json", "utf8");

	await assert.rejects(syncConfig(syncOptions(context)), (error) => {
		assert.equal(error.code, "invalid-settings");
		return true;
	});
	assert.equal(readFileSync(join(context.agentDir, "settings.json"), "utf8"), "{ not json");
});

test("malformed declaration is reported as invalid-declaration", async () => {
	const context = workspace();
	writeFileSync(context.configPath, "[]", "utf8");
	await assert.rejects(syncConfig(syncOptions(context)), (error) => {
		assert.equal(error.code, "invalid-declaration");
		return true;
	});

	// `planConfigSync` is synchronous (it delegates to the synchronous planner), so it throws directly.
	writeJson(context.configPath, { version: 2, packages: [], loadOrder: [], prune: {} });
	assert.throws(() => planConfigSync(syncOptions(context)), (error) => {
		assert.equal(error.code, "invalid-declaration");
		return true;
	});
});

test("a lock left behind by a dead process is taken over, a live one is waited for", async () => {
	const context = workspace();
	const lockPath = configLockPath(context.agentDir);
	// A holder record from a pid that cannot exist, with an old heartbeat: the takeover path.
	writeFileSync(lockPath, `${JSON.stringify({ pid: 2 ** 30, host: "elsewhere", startedAt: "2000-01-01T00:00:00.000Z", operation: "dead" })}\n`);
	const past = new Date(Date.now() - 600_000);
	await import("node:fs/promises").then((fs) => fs.utimes(lockPath, past, past));

	const lock = await acquireConfigLock({ agentDir: context.agentDir, timeoutMs: 2_000, staleMs: 1_000 });
	const info = await readLockInfo(lockPath);
	assert.equal(info.info.pid, process.pid);
	assert.equal(info.info.operation, "config-sync");
	await lock.release();
	assert.equal(existsSync(lockPath), false);

	// A live holder whose heartbeat is fresh must not be displaced: the waiter times out with `locked`.
	const holder = await acquireConfigLock({ agentDir: context.agentDir, timeoutMs: 1_000, staleMs: 60_000, operation: "holder" });
	await assert.rejects(
		acquireConfigLock({ agentDir: context.agentDir, timeoutMs: 300, staleMs: 60_000 }),
		(error) => {
			assert.equal(error.code, "locked");
			assert.equal(error.details.holder.operation, "holder");
			return true;
		},
	);
	await holder.release();
	assert.equal(existsSync(lockPath), false);
});

test("a lock left behind by an interrupted writer does not block the next run", async () => {
	const context = workspace();
	writeDeclaration(context);
	writeJson(join(context.agentDir, "settings.json"), { packages: [], extensions: [] });
	// The state an interrupted writer leaves: the lock file and a half-written temp file, both stale.
	const lockPath = configLockPath(context.agentDir);
	writeFileSync(lockPath, `${JSON.stringify({ pid: 2 ** 30, host: "elsewhere", startedAt: "2000-01-01T00:00:00.000Z", operation: "sync-config" })}\n`);
	const past = new Date(Date.now() - 600_000);
	await import("node:fs/promises").then((fs) => fs.utimes(lockPath, past, past));
	const leftover = join(context.agentDir, `settings.json.config-sync-${2 ** 30}-abandoned.tmp`);
	writeFileSync(leftover, "{ half written", "utf8");

	const result = await syncConfig(syncOptions(context));

	assert.equal(result.changed, true);
	assert.equal(existsSync(lockPath), false);
	assert.equal(existsSync(leftover), false, "a temp file from a dead writer is swept");
	assert.deepEqual(readJson(join(context.agentDir, "settings.json")).packages, [
		{ source: context.repoRoot, autoload: false },
	]);
});

test("two processes syncing at once serialize: one writes, the other sees the applied state", async () => {
	const context = workspace();
	writeDeclaration(context);
	writeJson(join(context.agentDir, "settings.json"), { packages: [], extensions: [] });

	const [first, second] = await Promise.all([
		concurrentSyncWorker(context.agentDir, context.configPath, context.repoRoot, context.root, 120),
		concurrentSyncWorker(context.agentDir, context.configPath, context.repoRoot, context.root, 0),
	]);

	assert.equal([first.changed, second.changed].filter(Boolean).length, 1, "exactly one run applies the change");
	assert.deepEqual(first.fingerprints.settings !== null, true);
	assert.deepEqual(second.fingerprints.settings !== null, true);
	const settings = readJson(join(context.agentDir, "settings.json"));
	assert.deepEqual(settings.extensions, [join(context.repoRoot, "extensions", "goal.ts")]);
	assert.equal(existsSync(configLockPath(context.agentDir)), false);
	const leftovers = readdirSync(context.agentDir).filter((name) => name.includes(".config-sync-"));
	assert.deepEqual(leftovers, [], "no temp files are left behind");
});

test("mutateSettings is serialized and can decline to write", async () => {
	const context = workspace();
	writeJson(join(context.agentDir, "settings.json"), { theme: "dark", packages: [], extensions: [] });

	const changed = await mutateSettings({
		agentDir: context.agentDir,
		mutate: (settings) => ({ ...settings, theme: "light" }),
	});
	assert.equal(changed.changed, true);
	assert.equal(readJson(join(context.agentDir, "settings.json")).theme, "light");
	assert.deepEqual(readJson(changed.backup.settingsPath).theme, "dark");

	const unchanged = await mutateSettings({ agentDir: context.agentDir, mutate: () => undefined });
	assert.equal(unchanged.changed, false);
	assert.equal(unchanged.backup, null);

	await assert.rejects(
		mutateSettings({ agentDir: context.agentDir, expectedFingerprint: "deadbeef", mutate: () => ({}) }),
		(error) => {
			assert.equal(error.code, "conflict");
			return true;
		},
	);
});

test("restoreBackup rejects paths outside backups and restores an accepted one", async () => {
	const context = workspace();
	writeJson(join(context.agentDir, "settings.json"), { theme: "dark", packages: [], extensions: [] });
	const written = await mutateSettings({ agentDir: context.agentDir, mutate: (settings) => ({ ...settings, theme: "light" }) });

	await assert.rejects(restoreBackup({ agentDir: context.agentDir, backupPath: join(context.root, "settings-x.json") }), (error) => {
		assert.equal(error.code, "invalid-request");
		return true;
	});
	await assert.rejects(restoreBackup({ agentDir: context.agentDir, backupPath: context.configPath }), (error) => {
		assert.equal(error.code, "invalid-request");
		return true;
	});

	const restored = await restoreBackup({ agentDir: context.agentDir, backupPath: written.backup.settingsPath });
	assert.equal(restored.restoredFrom, written.backup.settingsPath);
	assert.equal(readJson(join(context.agentDir, "settings.json")).theme, "dark");
	assert.deepEqual(readJson(restored.backup.settingsPath).theme, "light", "a restore is itself undoable");
});

test("withConfigLock releases the lock when the action throws", async () => {
	const context = workspace();
	await assert.rejects(
		withConfigLock({ agentDir: context.agentDir }, async () => {
			throw new Error("boom");
		}),
		/boom/,
	);
	assert.equal(existsSync(configLockPath(context.agentDir)), false);
	const lock = await acquireConfigLock({ agentDir: context.agentDir, timeoutMs: 200 });
	await lock.release();
});

test("sweeping temp files leaves a live foreign writer's file alone", async () => {
	const context = workspace();
	writeJson(join(context.agentDir, "settings.json"), { packages: [], extensions: [] });
	const foreign = spawn(process.execPath, ["-e", "setTimeout(() => {}, 60000)"], { stdio: "ignore" });
	try {
		await new Promise((resolveSpawn) => setTimeout(resolveSpawn, 50));
		const live = join(context.agentDir, `settings.json.config-sync-${foreign.pid}-live.tmp`);
		writeFileSync(live, "{}", "utf8");
		await mutateSettings({ agentDir: context.agentDir, mutate: (settings) => ({ ...settings, theme: "x" }) });
		assert.equal(existsSync(live), true, "a pid that is still running may still be writing its temp file");
	} finally {
		foreign.kill("SIGKILL");
	}
});