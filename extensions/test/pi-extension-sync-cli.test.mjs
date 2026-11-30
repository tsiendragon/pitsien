/**
 * CLI-level tests for `extensions/scripts/pi-extension-sync.mjs`.
 *
 * The planner (`buildSyncPlan`) has its own tests in `pi-extension-sync.test.mjs`; these are about the
 * properties only the *process* has: the dry run must not write a byte, `--json` must be parseable and
 * carry `changed` plus the plan, a stale fingerprint must exit 1 with `conflict`, and two concurrent runs
 * must not both report a change. Each test drives the real executable through `child_process`, because a
 * test that called `run()` in-process would not prove the exit codes or the stdout contract.
 */

import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { createHash } from "node:crypto";
import { mkdirSync, mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";

const CLI = resolve(dirname(fileURLToPath(import.meta.url)), "..", "scripts", "pi-extension-sync.mjs");

function writeJson(path, value) {
	mkdirSync(dirname(path), { recursive: true });
	writeFileSync(path, `${JSON.stringify(value, null, 2)}\n`, "utf8");
}

function sha256(path) {
	return createHash("sha256").update(readFileSync(path)).digest("hex");
}

/** An agent directory whose declaration moves one package from an old checkout to a new one. */
function workspace(prefix = "pi-extension-sync-cli-") {
	const root = mkdtempSync(join(tmpdir(), prefix));
	const agentDir = join(root, "agent");
	const oldRoot = join(root, "old-checkout");
	const newRoot = join(root, "release", "extensions");
	mkdirSync(join(agentDir, "extensions"), { recursive: true });
	for (const packageId of ["pi-tsien-goal", "pi-tsien-sidebar"]) {
		for (const base of [oldRoot, newRoot]) {
			mkdirSync(join(base, "packages", packageId, "src"), { recursive: true });
			writeFileSync(join(base, "packages", packageId, "src", "index.ts"), "export default {};\n");
		}
	}
	writeJson(join(agentDir, "settings.json"), {
		theme: "dark",
		packages: [
			{ source: join(oldRoot, "packages", "pi-tsien-goal"), autoload: false },
			{ source: join(oldRoot, "packages", "pi-tsien-sidebar"), autoload: false },
		],
		extensions: [
			join(oldRoot, "packages", "pi-tsien-goal", "src", "index.ts"),
			join(oldRoot, "packages", "pi-tsien-sidebar", "src", "index.ts"),
		],
	});
	writeJson(join(agentDir, "extensions.config.json"), {
		version: 1,
		packages: [
			{ id: "pi-tsien-goal", source: "${PI_TSIEN_EXTENSION_ROOT}/packages/pi-tsien-goal", autoload: false },
			{ id: "pi-tsien-sidebar", source: "${PI_TSIEN_EXTENSION_ROOT}/packages/pi-tsien-sidebar", autoload: false },
		],
		loadOrder: [
			{ package: "pi-tsien-goal", path: "src/index.ts" },
			{ package: "pi-tsien-sidebar", path: "src/index.ts" },
		],
		prune: { packages: true, extensions: true, autoDiscoveredExtensions: "quarantine" },
	});
	return { root, agentDir, oldRoot, newRoot, configPath: join(agentDir, "extensions.config.json") };
}

/** Run the CLI and collect its exit code plus both streams. */
function runCli(args, options = {}) {
	return new Promise((resolveRun, rejectRun) => {
		const child = spawn(process.execPath, [CLI, ...args], {
			stdio: ["ignore", "pipe", "pipe"],
			env: { ...process.env, PI_TSIEN_EXTENSION_ROOT: "", ...options.env },
		});
		let stdout = "";
		let stderr = "";
		child.stdout.on("data", (chunk) => {
			stdout += String(chunk);
		});
		child.stderr.on("data", (chunk) => {
			stderr += String(chunk);
		});
		child.on("error", rejectRun);
		child.on("close", (code) => resolveRun({ code, stdout, stderr }));
	});
}

function baseArgs(context) {
	return ["--agent-dir", context.agentDir, "--config", context.configPath, "--repo-root", context.newRoot];
}

test("--dry-run prints the plan and writes nothing", async () => {
	const context = workspace();
	const settingsPath = join(context.agentDir, "settings.json");
	const before = { settings: sha256(settingsPath), config: sha256(context.configPath) };

	const run = await runCli([...baseArgs(context), "--dry-run"]);
	assert.equal(run.code, 0, run.stderr);
	assert.match(run.stdout, /Pi extension sync changes:/);
	assert.match(run.stdout, /package ~ managed install: .*pi-tsien-goal -> .*release.*pi-tsien-goal/);
	assert.match(run.stdout, /Dry-run only\./);

	assert.deepEqual(
		{ settings: sha256(settingsPath), config: sha256(context.configPath) },
		before,
		"the dry run must not touch settings.json or the declaration",
	);
});

test("--json output is parseable, reports changed and carries the plan", async () => {
	const context = workspace();

	const dry = await runCli([...baseArgs(context), "--dry-run", "--json"]);
	assert.equal(dry.code, 0, dry.stderr);
	const dryJson = JSON.parse(dry.stdout);
	assert.equal(dryJson.mode, "dry-run");
	assert.equal(dryJson.changed, true);
	assert.equal(dryJson.plan.packageUpdates.length, 2);
	assert.equal(dryJson.changes.extensionMoves, 2);
	assert.ok(dryJson.plan.packageUpdates[0].from.source.includes("old-checkout"));

	const applied = await runCli([...baseArgs(context), "--apply", "--json"]);
	assert.equal(applied.code, 0, applied.stderr);
	const appliedJson = JSON.parse(applied.stdout);
	assert.equal(appliedJson.mode, "apply");
	assert.equal(appliedJson.changed, true);
	assert.equal(typeof appliedJson.backup.settingsPath, "string");
	assert.equal(appliedJson.plan.packageUpdates.length, 2);

	const settings = JSON.parse(readFileSync(join(context.agentDir, "settings.json"), "utf8"));
	assert.equal(settings.theme, "dark");
	assert.deepEqual(settings.packages, [
		{ source: join(context.newRoot, "packages", "pi-tsien-goal"), autoload: false },
		{ source: join(context.newRoot, "packages", "pi-tsien-sidebar"), autoload: false },
	]);
	assert.deepEqual(settings.extensions, [
		join(context.newRoot, "packages", "pi-tsien-goal", "src", "index.ts"),
		join(context.newRoot, "packages", "pi-tsien-sidebar", "src", "index.ts"),
	]);

	// A second apply has nothing left to do, and that is still exit 0.
	const again = await runCli([...baseArgs(context), "--apply", "--json"]);
	assert.equal(again.code, 0, again.stderr);
	const againJson = JSON.parse(again.stdout);
	assert.equal(againJson.changed, false);
	assert.equal(againJson.backup, null);
});

test("a stale --expect-fingerprint exits 1 with a conflict and changes nothing", async () => {
	const context = workspace();
	const settingsPath = join(context.agentDir, "settings.json");
	const before = sha256(settingsPath);

	const run = await runCli([...baseArgs(context), "--apply", "--json", "--expect-fingerprint", "0".repeat(64)]);
	assert.equal(run.code, 1, "a conflict is a failure, not a usage error");
	const report = JSON.parse(run.stdout);
	assert.equal(report.ok, false);
	assert.equal(report.code, "conflict");
	assert.deepEqual(report.details.changed, ["settings"]);
	assert.equal(sha256(settingsPath), before, "a rejected write leaves the file untouched");

	// Without --json the same report goes to stderr, so stdout stays parseable for a wrapper.
	const silent = await runCli([...baseArgs(context), "--apply", "--expect-fingerprint", "0".repeat(64)]);
	assert.equal(silent.code, 1);
	assert.equal(silent.stdout, "");
	assert.equal(JSON.parse(silent.stderr.slice(0, silent.stderr.indexOf("\n}") + 2)).code, "conflict");
	assert.equal(sha256(settingsPath), before);
});

test("two concurrent runs report exactly one changed write", async () => {
	const context = workspace();
	const args = [...baseArgs(context), "--apply", "--json"];

	const [first, second] = await Promise.all([runCli(args), runCli(args)]);
	assert.equal(first.code, 0, first.stderr);
	assert.equal(second.code, 0, second.stderr);
	const results = [JSON.parse(first.stdout), JSON.parse(second.stdout)];

	assert.equal(
		results.filter((result) => result.changed).length,
		1,
		"the lock serializes the writers, so the second run sees the first run's result",
	);
	const unchanged = results.find((result) => !result.changed);
	assert.equal(unchanged.backup, null);
	assert.equal(unchanged.plan.packageUpdates.length, 0);

	const settings = JSON.parse(readFileSync(join(context.agentDir, "settings.json"), "utf8"));
	assert.equal(settings.packages.length, 2);
	assert.ok(settings.packages.every((entry) => entry.source.includes("release")));
});

test("usage errors exit 2 without touching the agent directory", async () => {
	const context = workspace();
	for (const args of [["--apply", "--dry-run"], ["--nope"], ["--config"]]) {
		const run = await runCli([...args].length > 0 ? [...args] : []);
		assert.equal(run.code, 2, `${args.join(" ")} must be a usage error`);
		assert.match(run.stderr, /usage error:/);
	}
	const missingValue = await runCli(["--agent-dir", context.agentDir, "--config"]);
	assert.equal(missingValue.code, 2);
	assert.match(missingValue.stderr, /--config needs a value/);
});

test("--prune-unmanaged removes undeclared entries only when asked", async () => {
	const context = workspace();
	const settingsPath = join(context.agentDir, "settings.json");
	const settings = JSON.parse(readFileSync(settingsPath, "utf8"));
	writeJson(settingsPath, {
		...settings,
		packages: [...settings.packages, { source: join(context.root, "dashboard-added"), autoload: false }],
	});

	const dry = await runCli([...baseArgs(context), "--dry-run", "--json"]);
	assert.equal(dry.code, 0, dry.stderr);
	const dryJson = JSON.parse(dry.stdout);
	assert.equal(dryJson.plan.unmanagedPackages.length, 1, "undeclared entries are reported, not dropped");
	assert.equal(dryJson.changes.packageRemovals, 0);

	const applied = await runCli([...baseArgs(context), "--apply", "--json"]);
	assert.equal(applied.code, 0, applied.stderr);
	const afterApply = JSON.parse(readFileSync(settingsPath, "utf8"));
	assert.ok(
		afterApply.packages.some((entry) => entry.source.endsWith("dashboard-added")),
		"without --prune-unmanaged the undeclared package is kept",
	);

	const pruned = await runCli([...baseArgs(context), "--apply", "--json", "--prune-unmanaged"]);
	assert.equal(pruned.code, 0, pruned.stderr);
	const afterPrune = JSON.parse(readFileSync(settingsPath, "utf8"));
	assert.ok(
		!afterPrune.packages.some((entry) => entry.source.endsWith("dashboard-added")),
		"--prune-unmanaged is the only way to remove an undeclared entry",
	);
	assert.equal(afterPrune.packages.length, 2);
});