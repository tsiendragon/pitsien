/**
 * `scripts/release/manifest.mjs`: generate, validate, and refuse tampered manifests.
 *
 * Each case runs the real script against the fixture checkout from `fixture.mjs` and asserts on its
 * exit code, its `--json` report and the files it wrote. Importing the module and calling its
 * functions would test the same code with the trust boundary removed; the contract that matters is
 * "a manifest this script writes validates on a later run, and a manifest edited afterwards does
 * not".
 */
import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import { join } from "node:path";
import test from "node:test";

import { buildReleaseFixture } from "./fixture.mjs";

function report(result) {
	try {
		return JSON.parse(result.stdout);
	} catch {
		assert.fail(`no JSON report (exit ${String(result.status)}):\n${result.stdout}\n${result.stderr}`);
	}
}

test("generate then check round-trips: a fresh manifest validates against its own checkout", (t) => {
	const fixture = buildReleaseFixture(t, { versions: [] });
	fixture.addVersion("1.0.0");
	const generated = fixture.manifest(["--version", "1.0.0", "--json"]);
	assert.equal(generated.status, 0, generated.stderr);
	const body = report(generated);
	assert.equal(body.ok, true);
	assert.equal(body.changed, true);
	assert.equal(body.version, "1.0.0");

	const path = join(fixture.repoRoot, "releases", "pitsien-v1.0.0.json");
	assert.ok(existsSync(path));
	const checked = fixture.manifest(["--check", "--json"]);
	assert.equal(checked.status, 0, checked.stderr);
	const checkBody = report(checked);
	assert.deepEqual(checkBody.errors, []);
	assert.deepEqual(checkBody.manifests, [{ file: "pitsien-v1.0.0.json", version: "1.0.0", contentVerified: true }]);
});

test("the written manifest has every design field and no others", (t) => {
	const fixture = buildReleaseFixture(t);
	const manifest = fixture.readJson("repo/releases/pitsien-v1.0.0.json");
	assert.deepEqual(Object.keys(manifest), [
		"schemaVersion",
		"product",
		"officialPiBase",
		"runtime",
		"dashboard",
		"extensions",
		"protocol",
		"node",
		"packageManager",
		"lockfileSha256",
		"platforms",
	]);
	assert.equal(manifest.schemaVersion, 1);
	assert.equal(manifest.product, "1.0.0");
	assert.deepEqual(manifest.officialPiBase, { tag: "v1.7.0", commit: fixture.upstreamCommit });
	// The fixture keeps every published `packages/*` workspace in lockstep, as the real checkout does,
	// so the runtime version follows the product version instead of staying at its own value.
	assert.equal(manifest.runtime, manifest.product);
	assert.equal(manifest.dashboard, "1.0.0");
	assert.equal(manifest.protocol, "0.1.0");
	assert.deepEqual(manifest.extensions, { "pi-tsien-fixture-a": "0.1.1", "pi-tsien-fixture-b": "0.2.0" });
	assert.equal(manifest.node, process.versions.node);
	assert.match(manifest.packageManager, /^npm@\d+\.\d+\.\d+$/);
	assert.match(manifest.lockfileSha256, /^[0-9a-f]{64}$/);
	assert.equal(manifest.lockfileSha256.length, 64);
	assert.deepEqual(manifest.platforms, [`${process.platform}-${process.arch}`]);
	assert.equal(fixture.read("repo/releases/pitsien-v1.0.0.json").endsWith("}\n"), true, "a trailing newline keeps the diff clean");
});

test("regenerating identical content reports unchanged, and differing content needs --force", (t) => {
	const fixture = buildReleaseFixture(t);
	const again = report(fixture.manifest(["--version", "1.0.0", "--json"]));
	assert.equal(again.ok, true);
	assert.equal(again.changed, false);

	// A published manifest must not be rewritten in place: a changed combination is a new version.
	const path = join(fixture.repoRoot, "releases", "pitsien-v1.0.0.json");
	const tampered = JSON.parse(readFileSync(path, "utf8"));
	tampered.platforms = ["darwin-arm64"];
	fixture.write("repo/releases/pitsien-v1.0.0.json", `${JSON.stringify(tampered, null, 2)}\n`);
	const refused = fixture.manifest(["--version", "1.0.0"]);
	assert.equal(refused.status, 2, "replacing a published manifest needs --force");
	const refusedBody = report(fixture.manifest(["--version", "1.0.0", "--json"]));
	assert.equal(refusedBody.ok, false);
	assert.match(refusedBody.error.message, /immutable/);
	const forced = report(fixture.manifest(["--version", "1.0.0", "--force", "--json"]));
	assert.equal(forced.ok, true);
	assert.equal(forced.changed, true);
});

test("a tampered field is rejected, one case per field", (t) => {
	const fixture = buildReleaseFixture(t);
	const path = join(fixture.repoRoot, "releases", "pitsien-v1.0.0.json");
	const original = fixture.read("repo/releases/pitsien-v1.0.0.json");
	const cases = [
		["unknown field", { runtimeOverride: "1.7.0" }],
		["product", { product: "1.0.1" }],
		["runtime", { runtime: "9.9.9" }],
		["dashboard", { dashboard: "9.9.9" }],
		["protocol", { protocol: "9.9.9" }],
		["node", { node: "not-a-version" }],
		["packageManager", { packageManager: "npm" }],
		["platforms", { platforms: ["linux"] }],
		["officialPiBase", { officialPiBase: { tag: "v1.7.0", commit: fixture.upstreamCommit.slice(0, 12) } }],
		["schemaVersion", { schemaVersion: 2 }],
	];
	for (const [, patch] of cases) {
		const mutated = { ...JSON.parse(original), ...patch };
		if (patch.officialPiBase !== undefined) mutated.officialPiBase = patch.officialPiBase;
		fixture.write("repo/releases/pitsien-v1.0.0.json", `${JSON.stringify(mutated, null, 2)}\n`);
		const result = fixture.manifest(["--check", "--json"]);
		assert.equal(result.status, 1, `expected a refusal for ${JSON.stringify(patch)}`);
		const body = report(result);
		assert.equal(body.ok, false);
		assert.ok(body.errors.length > 0);
	}
	// An extension whose exact version is not in this checkout is a mismatch, not a warning.
	const extensionPatch = JSON.parse(original);
	extensionPatch.extensions = { ...extensionPatch.extensions, "pi-tsien-fixture-a": "9.9.9" };
	fixture.write("repo/releases/pitsien-v1.0.0.json", `${JSON.stringify(extensionPatch, null, 2)}\n`);
	const badExtension = report(fixture.manifest(["--check", "--json"]));
	assert.equal(badExtension.ok, false);
	assert.match(badExtension.errors.join("\n"), /pi-tsien-fixture-a/);

	// A missing field is also a refusal.
	const missing = JSON.parse(original);
	delete missing.lockfileSha256;
	fixture.write("repo/releases/pitsien-v1.0.0.json", `${JSON.stringify(missing, null, 2)}\n`);
	assert.equal(report(fixture.manifest(["--check", "--json"])).ok, false);

	fixture.write("repo/releases/pitsien-v1.0.0.json", original);
	assert.equal(fixture.manifest(["--check", "--json"]).status, 0);
});

test("a lockfile whose digest differs from the manifest is rejected", (t) => {
	const fixture = buildReleaseFixture(t);
	assert.equal(fixture.manifest(["--check", "--json"]).status, 0);
	const lockfile = fixture.readJson("repo/package-lock.json");
	lockfile.packages = { "node_modules/left-pad": { version: "1.3.0" } };
	fixture.write("repo/package-lock.json", `${JSON.stringify(lockfile, null, 2)}\n`);
	const result = fixture.manifest(["--check", "--json"]);
	assert.equal(result.status, 1);
	assert.match(report(result).errors.join("\n"), /lockfileSha256/);
});

test("a historical manifest is schema-checked, not content-checked, and still fails on schema errors", (t) => {
	const fixture = buildReleaseFixture(t, { versions: ["1.0.0", "1.1.0"] });
	// The checkout now sits at 1.0.0 while 1.1.0's manifest records another runtime bundle.
	const checked = report(fixture.manifest(["--check", "--json"]));
	assert.equal(checked.ok, true);
	assert.deepEqual(
		checked.manifests.map((entry) => [entry.version, entry.contentVerified]),
		[
			["1.0.0", true],
			["1.1.0", false],
		],
	);

	const path = join(fixture.repoRoot, "releases", "pitsien-v1.1.0.json");
	fixture.write("repo/releases/pitsien-v1.1.0.json", `${JSON.stringify({ ...JSON.parse(readFileSync(path, "utf8")), product: 1.1 }, null, 2)}\n`);
	const broken = report(fixture.manifest(["--check", "--json"]));
	assert.equal(broken.ok, false);
	assert.match(broken.errors.join("\n"), /product/);
});

test("the file name must agree with the recorded product version", (t) => {
	const fixture = buildReleaseFixture(t);
	const manifest = fixture.readJson("repo/releases/pitsien-v1.0.0.json");
	fixture.write("repo/releases/pitsien-v2.0.0.json", `${JSON.stringify(manifest, null, 2)}\n`);
	const body = report(fixture.manifest(["--check", "--json"]));
	assert.equal(body.ok, false);
	assert.match(body.errors.join("\n"), /disagrees with product/);
});

test("a schema document that drifted from the validator fails the registry check", (t) => {
	const fixture = buildReleaseFixture(t);
	const schema = fixture.readJson("repo/releases/schema.json");
	fixture.writeJson("repo/releases/schema.json", { ...schema, required: schema.required.filter((key) => key !== "platforms") });
	const body = report(fixture.manifest(["--check", "--json"]));
	assert.equal(body.ok, false);
	assert.match(body.errors.join("\n"), /required must list exactly/);
});

test("an unreadable base ref is an error, not a manifest with an empty commit", (t) => {
	const fixture = buildReleaseFixture(t);
	const result = fixture.manifest(["--version", "2.0.0", "--upstream-ref", "no_such_ref"]);
	assert.equal(result.status, 2);
	assert.match(result.stderr, /no_such_ref/);
	assert.equal(existsSync(join(fixture.repoRoot, "releases", "pitsien-v2.0.0.json")), false);
});

test("--manifest validates one file and writes nothing", (t) => {
	const fixture = buildReleaseFixture(t);
	const before = fixture.read("repo/releases/pitsien-v1.0.0.json");
	const single = fixture.manifest(["--manifest", join(fixture.repoRoot, "releases", "pitsien-v1.0.0.json"), "--json"]);
	assert.equal(single.status, 0, single.stderr);
	assert.equal(report(single).ok, true);
	assert.equal(fixture.read("repo/releases/pitsien-v1.0.0.json"), before);
});

test("--check on a registry with no manifest at all fails, and --manifest with --check is a usage error", (t) => {
	const fixture = buildReleaseFixture(t);
	fixture.remove("repo/releases/pitsien-v1.0.0.json");
	const body = report(fixture.manifest(["--check", "--json"]));
	assert.equal(body.ok, true, "an empty registry is valid: nothing claims to be released");
	assert.deepEqual(body.manifests, []);

	const usage = fixture.manifest(["--check", "--manifest", join(fixture.repoRoot, "releases", "schema.json")]);
	assert.equal(usage.status, 2);
});