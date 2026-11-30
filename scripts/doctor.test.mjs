/**
 * `scripts/doctor.mjs` self-test: the exit-code contract, on a fixture tree.
 *
 * The doctor is verified through its exit code and its `--json` document, never by importing its
 * checks and asserting on objects. Two reasons: the contract the design asks for (exit 0 on a good
 * install, non-zero on a broken one, 2 when the doctor itself failed) is only observable from the
 * outside, and a machine's real `~/.pi/agent` must not be able to turn this test red. Every case
 * points the doctor at the fixture built by `scripts/doctor/fixture.mjs`.
 */
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { mkdirSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import test from "node:test";

import { buildGoodTree } from "./doctor/fixture.mjs";

const doctor = fileURLToPath(new URL("./doctor.mjs", import.meta.url));

/**
 * Runs the doctor against the fixture with extra arguments and an optional environment override.
 *
 * The child gets `paths.gitEnv` (from `scripts/doctor/fixture.mjs`), never `process.env` wholesale:
 * that environment has the inherited `GIT_DIR`, `GIT_WORK_TREE` and the other repository-selection
 * variables removed, `HOME` pinned below the fixture and `GIT_CEILING_DIRECTORIES` set to the fixture
 * root. It is what keeps this test harmless when the suite runs from a git hook of a linked worktree:
 * with the hook's `GIT_DIR` in the child's environment, any git call the doctor made would read or
 * write the surrounding checkout instead of the fixture.
 */
function doctorRun(paths, args = [], env = {}) {
	return spawnSync(
		process.execPath,
		[
			doctor,
			"--repo-root",
			paths.repoRoot,
			"--agent-dir",
			paths.agentDir,
			"--install-root",
			paths.installRoot,
			...args,
		],
		{ encoding: "utf8", env: { ...paths.gitEnv, ...env } },
	);
}

/** A fixture that is removed once the test ends, so a failing case cannot leave a tree behind. */
function fixture(t, options) {
	const paths = buildGoodTree(options);
	t.after(() => rmSync(paths.root, { recursive: true, force: true }));
	return paths;
}

/** The parsed JSON report of a run; fails when the run did not print one. */
function report(result) {
	try {
		return JSON.parse(result.stdout);
	} catch {
		assert.fail(`doctor printed no JSON report (exit ${String(result.status)}):\n${result.stdout}\n${result.stderr}`);
	}
}

test("exit 0 on a known-good installation", (t) => {
	const paths = fixture(t);
	const result = doctorRun(paths, ["--json"]);
	assert.equal(result.status, 0, result.stderr);
	const body = report(result);
	assert.equal(body.ok, true);
	assert.equal(body.exitCode, 0);
	assert.deepEqual(body.failures, []);
	assert.ok(body.results.length >= 20, `expected every check, got ${String(body.results.length)}`);
	assert.equal(
		body.results.filter((entry) => entry.status === "fail").length,
		0,
	);
});

test("exit 0 without --json, and the summary names every group", (t) => {
	const paths = fixture(t);
	const result = doctorRun(paths);
	assert.equal(result.status, 0, result.stderr);
	for (const group of ["toolchain", "installs", "build", "extensions", "protocol", "environment", "install"]) {
		assert.match(result.stdout, new RegExp(`\\[doctor\\] ${group}`));
	}
	assert.match(result.stdout, /all checks passed/);
});

test("a settings.json that lost the declaration warns but keeps exit 0, and --strict turns it into 1", (t) => {
	const paths = fixture(t, {
		mutate: ({ agentDir }) => {
			writeFileSync(
				join(agentDir, "settings.json"),
				`${JSON.stringify({ packages: [], extensions: [] }, null, 2)}\n`,
				"utf8",
			);
		},
	});
	const result = doctorRun(paths, ["--json"]);
	assert.equal(result.status, 0, result.stderr);
	const body = report(result);
	assert.equal(body.ok, true);
	assert.equal(body.exitCode, 0);
	assert.deepEqual(body.failures, []);
	// A drift that a sync repairs is a warning: the install still runs.
	assert.ok(body.warnings.includes("extensions.settings-match"), JSON.stringify(body.warnings));
	assert.equal(body.results.find((entry) => entry.id === "extensions.settings-match").status, "warn");
	assert.equal(doctorRun(paths, ["--json", "--strict"]).status, 1);
});

test("exit 1 when a duplicate extension entry would load twice", (t) => {
	const paths = fixture(t, {
		mutate: ({ agentDir, repoRoot }) => {
			const extensionPath = join(repoRoot, "ext-packages", "ext-a", "src", "index.ts");
			writeFileSync(
				join(agentDir, "settings.json"),
				`${JSON.stringify({ packages: [], extensions: [extensionPath, extensionPath] }, null, 2)}\n`,
				"utf8",
			);
		},
	});
	const result = doctorRun(paths, ["--json"]);
	assert.equal(result.status, 1);
	assert.ok(report(result).failures.includes("extensions.duplicates"));
});

test("exit 1 when the two protocol versions disagree", (t) => {
	const paths = fixture(t, {
		mutate: ({ repoRoot }) => {
			writeFileSync(
				join(repoRoot, "apps", "dashboard", "shared", "src", "live-sessions.ts"),
				"export const LIVE_SESSION_PROTOCOL_VERSION = 3 as const\n",
				"utf8",
			);
		},
	});
	const result = doctorRun(paths, ["--json"]);
	assert.equal(result.status, 1);
	const body = report(result);
	assert.ok(body.failures.includes("protocol.version"));
});

test("a missing versioned install is reported as not enabled, not as a failure", (t) => {
	const paths = fixture(t);
	rmSync(paths.installRoot, { recursive: true, force: true });
	const result = doctorRun(paths, ["--json"]);
	assert.equal(result.status, 0, result.stderr);
	const body = report(result);
	const entry = body.results.find((item) => item.id === "install.versioned");
	assert.equal(entry.status, "skip");
	assert.match(entry.detail, /versioned install not enabled/);
});

test("--remove install root: a missing releases directory keeps exit 0 and reports skip", (t) => {
	const paths = fixture(t);
	rmSync(join(paths.installRoot, "releases"), { recursive: true, force: true });
	rmSync(join(paths.installRoot, "current"), { force: true });
	const result = doctorRun(paths, ["--json"]);
	assert.equal(result.status, 0);
	assert.equal(report(result).results.find((item) => item.id === "install.versioned").status, "skip");
});

test("--strict turns a warning into exit 1", (t) => {
	const paths = fixture(t);
	const relaxed = doctorRun(paths, ["--json"]);
	assert.equal(relaxed.status, 0);
	assert.ok(report(relaxed).summary.warn > 0, "the fixture must keep at least one warning for this test");
	assert.equal(doctorRun(paths, ["--json", "--strict"]).status, 1);
});

test("--only runs a subset and leaves the other groups out", (t) => {
	const paths = fixture(t);
	const body = report(doctorRun(paths, ["--json", "--only", "toolchain"]));
	assert.ok(body.results.length > 0);
	assert.ok(body.results.every((entry) => entry.id.startsWith("toolchain.")));
});

test("exit 2 on an unknown flag, and the JSON error says it is a usage error", (t) => {
	const paths = fixture(t);
	const result = doctorRun(paths, ["--json", "--nonsense"]);
	assert.equal(result.status, 2);
	const body = report(result);
	assert.equal(body.exitCode, 2);
	assert.equal(body.error.kind, "usage");
});

test("exit 2 when --only has no value", (t) => {
	const paths = fixture(t);
	assert.equal(doctorRun(paths, ["--only"]).status, 2);
});

test("the report contains no value from the dashboard env file", (t) => {
	const paths = fixture(t, {
		mutate: ({ agentDir }) => {
			writeFileSync(join(agentDir, "dashboard.env"), "PI_FIXTURE_KEY=super-secret-value\n", "utf8");
		},
	});
	const result = doctorRun(paths, ["--json"]);
	assert.equal(result.status, 0, result.stderr);
	assert.doesNotMatch(result.stdout, /super-secret-value/);
	assert.doesNotMatch(result.stderr, /super-secret-value/);
});
/**
 * The extension check against the real declaration shape: `{version, packages: [{id, source}],
 * loadOrder, prune}`, not the `{extensions: []}` shape a private parser would have guessed.
 *
 * `writeExtensionFixture` lays out `count` packages under `<repo>/extensions/packages/<id>`, declares
 * them in `<agent>/extensions.config.json` and writes the matching `settings.json` — exactly the
 * documents the config-sync service writes.
 */
function writeExtensionFixture(agentDir, repoRoot, { declared = 26, extra = 2, drop = 0 } = {}) {
	const packagesRoot = join(repoRoot, "extensions", "packages");
	const ids = Array.from({ length: declared }, (_unused, index) => `pi-tsien-fixture-${String(index).padStart(2, "0")}`);
	const extras = Array.from({ length: extra }, (_unused, index) => `pi-tsien-extra-${String(index).padStart(2, "0")}`);
	for (const id of [...ids, ...extras]) {
		writeFileSync(join(mkdirp(join(packagesRoot, id, "src")), "index.ts"), `export const name = "${id}";\n`, "utf8");
	}
	const kept = drop === 0 ? ids : ids.slice(0, ids.length - drop);
	writeFileSync(
		join(agentDir, "extensions.config.json"),
		`${JSON.stringify(
			{
				version: 1,
				packages: kept.map((id) => ({ id, source: `${packagesRoot}/${id}` })),
				loadOrder: kept.map((id) => ({ package: id, path: "src/index.ts" })),
				prune: { packages: true, extensions: true, autoDiscoveredExtensions: "quarantine" },
			},
			null,
			2,
		)}\n`,
		"utf8",
	);
	writeFileSync(
		join(agentDir, "settings.json"),
		`${JSON.stringify(
			{
				packages: [...ids, ...extras].map((id) => ({ source: `${packagesRoot}/${id}`, autoload: false })),
				extensions: [...ids, ...extras].map((id) => `${packagesRoot}/${id}/src/index.ts`),
			},
			null,
			2,
		)}\n`,
		"utf8",
	);
}

function mkdirp(path) {
	mkdirSync(path, { recursive: true });
	return path;
}

/** The extension results of one JSON run, by id. */
function extensionResults(result) {
	return new Map(
		report(result)
			.results.filter((entry) => entry.id.startsWith("extensions."))
			.map((entry) => [entry.id, entry]),
	);
}

test("26 declared packages with 28 settings entries: declared match passes, only the 2 extras are reported", (t) => {
	const paths = fixture(t);
	writeExtensionFixture(paths.agentDir, paths.repoRoot, { declared: 26, extra: 2 });
	const result = doctorRun(paths, ["--json"]);
	const extensions = extensionResults(result);
	assert.equal(extensions.get("extensions.declaration").status, "pass");
	// The declared count comes from the declaration file itself, never from the plan's kept entries.
	assert.match(extensions.get("extensions.declaration").detail, /^26 package\(s\) and 26 loadOrder entry\(ies\)/);
	assert.doesNotMatch(extensions.get("extensions.declaration").detail, /28 package\(s\) declared/);
	assert.equal(extensions.get("extensions.settings-match").status, "pass", extensions.get("extensions.settings-match").detail);
	assert.match(extensions.get("extensions.settings-match").detail, /28 package\(s\) = 26 declared \+ 2 unmanaged/);
	assert.equal(extensions.get("extensions.unmanaged").status, "warn");
	assert.match(extensions.get("extensions.unmanaged").detail, /^2 package\(s\) and 2 extension\(s\)/);
	assert.equal(result.status, 0, result.stderr);
});

test("settings identical to the declaration: no drift, no unmanaged entries", (t) => {
	const paths = fixture(t);
	writeExtensionFixture(paths.agentDir, paths.repoRoot, { declared: 26, extra: 0 });
	const extensions = extensionResults(doctorRun(paths, ["--json"]));
	assert.equal(extensions.get("extensions.settings-match").status, "pass");
	assert.equal(extensions.has("extensions.unmanaged"), false);
});

test("dropping one declared package reports it as unmanaged instead of passing silently", (t) => {
	const paths = fixture(t);
	// 25 declared, 26 settings entries: the dropped package is still installed, so nothing the
	// declaration manages is missing from settings.json — it is reported once, as unmanaged.
	writeExtensionFixture(paths.agentDir, paths.repoRoot, { declared: 26, extra: 0, drop: 1 });
	const result = doctorRun(paths, ["--json"]);
	const extensions = extensionResults(result);
	assert.match(extensions.get("extensions.declaration").detail, /^25 package\(s\) and 25 loadOrder entry\(ies\)/);
	assert.equal(extensions.get("extensions.settings-match").status, "pass");
	assert.match(extensions.get("extensions.settings-match").detail, /26 package\(s\) = 25 declared \+ 1 unmanaged/);
	const unmanaged = extensions.get("extensions.unmanaged");
	assert.ok(unmanaged !== undefined, "the dropped package must be reported as unmanaged");
	assert.equal(unmanaged.status, "warn");
	assert.match(unmanaged.detail, /^1 package\(s\) and 1 extension\(s\)/);
	assert.equal(result.status, 0);
	assert.equal(doctorRun(paths, ["--json", "--strict"]).status, 1);
});

test("an absent config-sync module skips the comparison instead of failing", (t) => {
	const paths = fixture(t);
	// The fallback entry is this checkout's own `extensions/scripts/config-sync`, which exists when the
	// self-test runs from a full worktree; `PI_DOCTOR_CONFIG_SYNC` is the documented way to prove the
	// degradation path on a checkout that has none.
	const result = doctorRun(paths, ["--json", "--only", "extensions"], {
		PI_DOCTOR_CONFIG_SYNC: join(paths.root, "no-such-checkout", "scripts", "config-sync", "index.mjs"),
	});
	const extensions = extensionResults(result);
	const entry = extensions.get("extensions.config-sync");
	assert.ok(entry !== undefined, `expected extensions.config-sync, got ${[...extensions.keys()].join(", ")}`);
	assert.equal(entry.status, "skip");
	assert.equal(result.status, 0, result.stderr);
});
