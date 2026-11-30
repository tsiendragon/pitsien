/**
 * `scripts/release/install.mjs`: versioned install, atomic switch, rollback, prune, failure safety.
 *
 * Every case runs the real installer against a fixture checkout and a temp prefix (`fixture.mjs`).
 * The assertions are on the install root on disk — `current`'s target, which directories exist, what
 * one release directory contains — because that is what an operator and `pitsien doctor` see.
 */
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { existsSync, mkdirSync, readdirSync, readFileSync, readlinkSync, rmSync, statSync, writeFileSync } from "node:fs";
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

/** The version `current` resolves to, or `undefined`. */
function currentTarget(prefix) {
	try {
		return readlinkSync(join(prefix, "current")).replace(/^releases\//, "");
	} catch {
		return undefined;
	}
}

/** Every symlink below `directory`, as a path relative to it — the release must not contain any. */
function symlinks(directory, prefix = "") {
	const found = [];
	for (const entry of readdirSync(directory, { withFileTypes: true })) {
		const relative = join(prefix, entry.name);
		const path = join(directory, entry.name);
		if (entry.isSymbolicLink()) found.push(relative);
		else if (entry.isDirectory()) found.push(...symlinks(path, relative));
	}
	return found;
}

function versions(prefix) {
	return readdirSync(join(prefix, "releases"), { withFileTypes: true })
		.filter((entry) => entry.isDirectory())
		.map((entry) => entry.name)
		.sort();
}

test("install writes releases/<version>, switches current and records the applied selection", (t) => {
	const fixture = buildReleaseFixture(t);
	const result = fixture.install(["--json"]);
	assert.equal(result.status, 0, result.stderr);
	const body = report(result);
	assert.equal(body.ok, true);
	assert.equal(body.status, "installed");
	assert.equal(body.version, "1.0.0");
	assert.equal(body.verified, true);

	assert.deepEqual(versions(fixture.prefix), ["1.0.0"]);
	assert.equal(currentTarget(fixture.prefix), "1.0.0");
	assert.ok(existsSync(join(fixture.prefix, "shared")), "shared/ is created for config and data that survive a switch");

	const state = fixture.readJson("prefix/stack.json");
	assert.equal(state.applied, "1.0.0");
	assert.equal(state.previous, undefined);

	// The release directory holds the built tree, the verified manifest and its own state file.
	const release = join(fixture.prefix, "releases", "1.0.0");
	// The release carries the dashboard's self-host bundle (not the `tsc` output): `server.mjs` plus the
	// node-pty binding travel together and run without a node_modules tree.
	for (const path of [
		"runtime/dist/bundle/cli.js",
		"runtime/docs/index.md",
		"dashboard/server.mjs",
		"dashboard/node_modules/node-pty/build/Release/pty.node",
		"frontend/dist/index.html",
		"dashboard/package.json",
		"extensions/packages/pi-tsien-fixture-a/src/index.ts",
		"manifest.json",
		"install.json",
	]) {
		assert.ok(existsSync(join(release, path)), `missing ${path}`);
	}
	assert.equal(existsSync(join(release, "dashboard", "dist")), false, "the dashboard backend tsc output is no longer copied");
	assert.equal(
		existsSync(join(release, "dashboard", "frontend-dist")),
		false,
		"the SPA lives at <release>/frontend/dist, which is what server.mjs resolves — not dashboard/frontend-dist",
	);

	
	const installedIndex = join(release, "frontend", "dist", "index.html");
	assert.ok(existsSync(installedIndex), "the SPA entry point is installed where the bundle serves it from");
	const indexHtml = readFileSync(installedIndex, "utf8");
	assert.match(indexHtml, /<div id="root"|<script/, "the installed index.html is the SPA shell, not an empty placeholder");
	assert.equal(
		existsSync(join(release, "extensions", "packages", "pi-tsien-fixture-a", "test")),
		false,
		"extension tests are not installed",
	);

	// The release is self-sufficient: third-party and shared packages are resolved into a flat
	// `node_modules` at the release root, the extension root keeps its `packages/` level (what the
	// dashboard's `config.ts` resolves) and cross-extension imports resolve through
	// `extensions/node_modules`.
	assert.ok(existsSync(join(release, "node_modules")), "dependency trees are copied into the release");
	assert.ok(existsSync(join(release, "node_modules", "jiti", "package.json")), "jiti is installed with the release");
	assert.ok(
		existsSync(join(release, "node_modules", "fixture-leaf", "package.json")),
		"a hoisted-only dependency (not under any package's own node_modules) is resolved too",
	);
	assert.equal(existsSync(join(release, "node_modules", "jiti", "test")), false, "dependency tests are not installed");
	assert.equal(existsSync(join(release, "node_modules", "jiti", "docs")), false, "dependency docs are not installed");
	assert.ok(
		existsSync(join(release, "extensions", "node_modules", "pi-tsien-fixture-a", "src", "index.ts")),
		"extension cross-imports resolve from <release>/extensions/node_modules",
	);
	assert.ok(
		existsSync(join(release, "extensions", "extensions", "supervisor", "index.ts")),
		"the supervisor extension ships under extensions/extensions",
	);

	for (const link of symlinks(join(release))) {
		assert.fail(`the release must contain real files, not symlinks: ${link}`);
	}

	const install = JSON.parse(readFileSync(join(release, "install.json"), "utf8"));
	assert.equal(install.kind, "pitsien-install-state");
	assert.equal(install.manifestVerified, true);
	assert.match(install.treeSha256, /^[0-9a-f]{64}$/);
	assert.match(install.buildTreeSha256, /^[0-9a-f]{64}$/);
	assert.deepEqual(install.bin, ["bin/pi", "bin/pitsien", "bin/pitsien-dashboard"], "install.json records the entry points it created");
	assert.ok(Array.isArray(install.resolvedDependencies) && install.resolvedDependencies.length > 0, "install.json records the resolved dependency closure");
	assert.ok(install.depsBytes > 0, "install.json records the bytes the dependency closure costs");
	for (const dependency of install.resolvedDependencies) {
		assert.equal(typeof dependency.name, "string");
		assert.equal(typeof dependency.version, "string");
	}
	assert.ok(
		readFileSync(join(release, "bin", "pi"), "utf8").includes("PI_TSIEN_EXTENSION_ROOT"),
		"bin/pi exports PI_TSIEN_EXTENSION_ROOT so extensions resolve inside the release",
	);

	// A release without an entry point is not installable in practice: the user must be able to run `pi`.
	for (const name of ["pi", "pitsien"]) {
		const entry = join(release, "bin", name);
		assert.ok(existsSync(entry), `missing bin/${name}`);
		const mode = statSync(entry).mode;
		assert.equal((mode & 0o111) !== 0, true, `bin/${name} is not executable (mode ${(mode & 0o777).toString(8)})`);
		const script = readFileSync(entry, "utf8");
		assert.equal(script.startsWith("#!/bin/sh\n"), true, "bin/" + name + " needs a POSIX shebang");
		assert.match(script, /exec node \"\$release\/runtime\/dist\/bundle\/cli\.js\" \"\$@\"/);
		assert.doesNotMatch(script, /\/home\/|\/Users\//, "the wrapper must not hardcode an absolute home path");
		assert.doesNotMatch(script, /\/usr\/bin\/node|\/bin\/node/, "node comes from PATH, never from an absolute path");
		assert.match(script, /\$0/, "the release directory is resolved from $0");
	}

	// The dashboard service entry point runs the self-host bundle and documents the port variable it
	// reads, so a supervisor can be written against it without reading the script.
	const dashboardEntry = join(release, "bin", "pitsien-dashboard");
	assert.ok(existsSync(dashboardEntry), "missing bin/pitsien-dashboard");
	assert.equal((statSync(dashboardEntry).mode & 0o111) !== 0, true, "bin/pitsien-dashboard is not executable");
	const dashboardScript = readFileSync(dashboardEntry, "utf8");
	assert.match(dashboardScript, /exec node "\$release\/dashboard\/server\.mjs" "\$@"/);
	assert.match(dashboardScript, /PI_DASH_PORT/, "the wrapper documents the port it honours");
	assert.doesNotMatch(dashboardScript, /\/home\/|\/Users\//, "no build-machine path in bin/pitsien-dashboard");

	// No installed file may carry a build-machine home directory: a release directory has to work when
	// the prefix is copied to another machine or user. Scanned over the copied text files only (the
	// node-pty binding is a binary and the SPA bundle is out of scope).
	for (const relative of [
		"runtime/dist/bundle/cli.js",
		"runtime/docs/index.md",
		"dashboard/server.mjs",
		"dashboard/package.json",
		"bin/pi",
		"bin/pitsien",
		"bin/pitsien-dashboard",
	]) {
		assert.doesNotMatch(readFileSync(join(release, relative), "utf8"), /\/home\/[a-z]/, `absolute home path in ${relative}`);
	}

	// The prefix's own entry point for the dashboard, resolved relatively through `current`: a switch or a
	// moved prefix must not need to rewrite it.
	const dashboardLink = join(fixture.prefix, "bin", "pitsien-dashboard");
	assert.ok(existsSync(dashboardLink), "prefix/bin/pitsien-dashboard is the service entry point");
	assert.equal(readlinkSync(dashboardLink), "../current/bin/pitsien-dashboard");

	// The prefix entry point is a relative link through current/, so it follows a switch and a rollback.
	const linked = join(fixture.prefix, "bin", "pi");
	assert.ok(existsSync(linked), "prefix/bin/pi is the command to put on PATH");
	assert.equal(readlinkSync(linked), "../current/bin/pi");
	assert.equal(fixture.readJson("prefix/stack.json").bin.includes("bin/pi"), true);
});

test("the installed bin/pi runs the installed runtime and reports its version", (t) => {
	const fixture = buildReleaseFixture(t);
	assert.equal(fixture.install([]).status, 0);
	// The fixture's runtime bundle is not a real CLI, so the wrapper is exercised with a stub `node`
	// on PATH: it proves the wrapper resolves its own directory, passes "$@" and execs `node`.
	const stub = join(fixture.sandbox, "stub-bin");
	mkdirSync(stub, { recursive: true });
	const argvLog = join(fixture.sandbox, "node-argv.txt");
	writeFileSync(
		join(stub, "node"),
		`#!/bin/sh\nprintf '%s\\n' "$0" "$@" > ${argvLog}\nexit 0\n`,
		{ mode: 0o755 },
	);
	const run = spawnSync(join(fixture.prefix, "bin", "pi"), ["--version", "--flag"], {
		encoding: "utf8",
		env: { ...process.env, PATH: `${stub}:${process.env.PATH}` },
	});
	assert.equal(run.status, 0, run.stderr);
	const argv = readFileSync(argvLog, "utf8").split("\n");
	assert.match(argv[0], /\/node$/, "the wrapper execs node (resolved from PATH, not an absolute path)");
	assert.equal(argv[1], join(fixture.prefix, "releases", "1.0.0", "runtime", "dist", "bundle", "cli.js"));
	assert.deepEqual(argv.slice(2, 4), ["--version", "--flag"], "arguments are passed through unchanged");
});

test("the installed bin/pitsien-dashboard runs the release's self-host bundle", (t) => {
	const fixture = buildReleaseFixture(t);
	assert.equal(fixture.install([]).status, 0);

	const stub = join(fixture.sandbox, "stub-bin");
	mkdirSync(stub, { recursive: true });
	const argvLog = join(fixture.sandbox, "dashboard-argv.txt");
	writeFileSync(join(stub, "node"), `#!/bin/sh\nprintf '%s\\n' "$0" "$@" > ${argvLog}\nexit 0\n`, { mode: 0o755 });
	const run = spawnSync(join(fixture.prefix, "bin", "pitsien-dashboard"), ["--flag"], {
		encoding: "utf8",
		env: { ...process.env, PATH: `${stub}:${process.env.PATH}` },
	});
	assert.equal(run.status, 0, run.stderr);
	const argv = readFileSync(argvLog, "utf8").split("\n");
	assert.match(argv[0], /\/node$/, "the wrapper execs node from PATH, never an absolute interpreter path");
	assert.equal(argv[1], join(fixture.prefix, "releases", "1.0.0", "dashboard", "server.mjs"));
	assert.deepEqual(argv.slice(2, 3), ["--flag"], "arguments are passed through unchanged");
	// The port is read from the environment at run time, not baked into the wrapper.
	assert.equal(run.stderr.includes("PI_DASH_PORT"), false);
});

test("a second version upgrades current and keeps the previous one for rollback", (t) => {
	const fixture = buildReleaseFixture(t, { versions: ["1.0.0"] });
	assert.equal(fixture.install([]).status, 0);

	fixture.addVersion("1.1.0");
	assert.equal(fixture.manifest(["--version", "1.1.0"]).status, 0);
	const upgrade = fixture.install(["--manifest", join(fixture.repoRoot, "releases", "pitsien-v1.1.0.json"), "--json"]);
	assert.equal(upgrade.status, 0, upgrade.stderr);
	assert.equal(report(upgrade).version, "1.1.0");

	assert.deepEqual(versions(fixture.prefix), ["1.0.0", "1.1.0"]);
	assert.equal(currentTarget(fixture.prefix), "1.1.0");
	assert.equal(fixture.readJson("prefix/stack.json").previous, "1.0.0");
	assert.equal(readFileSync(join(fixture.prefix, "releases", "1.0.0", "runtime", "dist", "bundle", "cli.js"), "utf8").includes("1.0.0"), true);
	assert.equal(readFileSync(join(fixture.prefix, "releases", "1.1.0", "runtime", "dist", "bundle", "cli.js"), "utf8").includes("1.1.0"), true);
});

test("--rollback switches back to the previous version, twice for two upgrades", (t) => {
	const fixture = buildReleaseFixture(t, { versions: ["1.0.0"] });
	assert.equal(fixture.install([]).status, 0);
	fixture.addVersion("1.1.0");
	assert.equal(fixture.manifest(["--version", "1.1.0"]).status, 0);
	assert.equal(fixture.install(["--manifest", join(fixture.repoRoot, "releases", "pitsien-v1.1.0.json")]).status, 0);

	const rolled = fixture.install(["--rollback", "--json"]);
	assert.equal(rolled.status, 0, rolled.stderr);
	const body = report(rolled);
	assert.equal(body.status, "rolled-back");
	assert.equal(body.version, "1.0.0");
	assert.equal(body.previous, "1.1.0");
	assert.equal(currentTarget(fixture.prefix), "1.0.0");
	const state = fixture.readJson("prefix/stack.json");
	assert.equal(state.applied, "1.0.0");
	assert.equal(state.previous, "1.1.0");

	// Both versions still exist: a rollback never deletes the version it left.
	assert.deepEqual(versions(fixture.prefix), ["1.0.0", "1.1.0"]);
	assert.equal(fixture.install(["--rollback", "--json"]).status, 0);
	assert.equal(currentTarget(fixture.prefix), "1.1.0");
});

test("--rollback refuses when there is no previous version and leaves current alone", (t) => {
	const fixture = buildReleaseFixture(t);
	assert.equal(fixture.install([]).status, 0);
	const result = fixture.install(["--rollback", "--json"]);
	assert.equal(result.status, 1);
	assert.equal(report(result).ok, false);
	assert.match(report(result).reason, /no previous version/);
	assert.equal(currentTarget(fixture.prefix), "1.0.0");
});

test("--rollback ignores a recorded previous whose directory is gone", (t) => {
	const fixture = buildReleaseFixture(t, { versions: ["1.0.0"] });
	assert.equal(fixture.install([]).status, 0);
	fixture.addVersion("1.1.0");
	assert.equal(fixture.manifest(["--version", "1.1.0"]).status, 0);
	assert.equal(fixture.install(["--manifest", join(fixture.repoRoot, "releases", "pitsien-v1.1.0.json")]).status, 0);
	// Someone deleted the older directory by hand: stack.json still names it.
	rmSync(join(fixture.prefix, "releases", "1.0.0"), { recursive: true, force: true });
	const result = fixture.install(["--rollback", "--json"]);
	assert.equal(result.status, 1);
	assert.equal(currentTarget(fixture.prefix), "1.1.0");
});

test("an install that fails before the switch keeps the previous current", (t) => {
	const fixture = buildReleaseFixture(t, { versions: ["1.0.0"] });
	assert.equal(fixture.install([]).status, 0);
	assert.equal(currentTarget(fixture.prefix), "1.0.0");

	// The new version's build output is missing: the installer must refuse and touch nothing.
	fixture.addVersion("1.1.0");
	assert.equal(fixture.manifest(["--version", "1.1.0"]).status, 0);
	rmSync(join(fixture.repoRoot, "packages", "coding-agent", "dist"), { recursive: true, force: true });
	const result = fixture.install(["--manifest", join(fixture.repoRoot, "releases", "pitsien-v1.1.0.json"), "--json"]);
	assert.equal(result.status, 1);
	assert.match(report(result).error.message, /no built output/);
	assert.equal(currentTarget(fixture.prefix), "1.0.0");
	assert.deepEqual(versions(fixture.prefix), ["1.0.0"]);
	assert.equal(existsSync(join(fixture.prefix, "releases", "1.1.0")), false);
	// No dot-prefixed temporary is left behind either.
	assert.deepEqual(
		readdirSync(fixture.prefix).filter((name) => name.startsWith(".")),
		[],
	);
});

test("a manifest whose lockfile digest does not match the checkout is refused", (t) => {
	const fixture = buildReleaseFixture(t);
	const lockfile = fixture.readJson("repo/package-lock.json");
	lockfile.packages = { "node_modules/left-pad": { version: "1.3.0" } };
	fixture.write("repo/package-lock.json", `${JSON.stringify(lockfile, null, 2)}\n`);
	const result = fixture.install(["--json"]);
	assert.equal(result.status, 1);
	assert.match(report(result).error.message, /not verified against this checkout/);
	assert.equal(existsSync(join(fixture.prefix, "releases")), false);
});

test("a manifest that records another platform is refused", (t) => {
	const fixture = buildReleaseFixture(t);
	const path = join(fixture.repoRoot, "releases", "pitsien-v1.0.0.json");
	const manifest = JSON.parse(readFileSync(path, "utf8"));
	manifest.platforms = [process.platform === "linux" ? "darwin-arm64" : "linux-x64"];
	writeFileSync(path, `${JSON.stringify(manifest, null, 2)}\n`);
	const result = fixture.install(["--json"]);
	assert.equal(result.status, 1);
	assert.match(report(result).error.message, /was not verified on/);
});

test("re-installing the applied version is a no-op, and another tree needs --force", (t) => {
	const fixture = buildReleaseFixture(t);
	assert.equal(fixture.install([]).status, 0);
	const again = fixture.install(["--json"]);
	assert.equal(again.status, 0, again.stderr);
	assert.equal(report(again).status, "unchanged");

	// A modified release directory is not silently accepted as the installed version.
	writeFileSync(join(fixture.prefix, "releases", "1.0.0", "runtime", "dist", "index.js"), "tampered\n");
	const tampered = fixture.install(["--json"]);
	assert.equal(tampered.status, 1);
	assert.match(report(tampered).reason, /different tree/);
	assert.equal(currentTarget(fixture.prefix), "1.0.0");

	const forced = fixture.install(["--force", "--json"]);
	assert.equal(forced.status, 0, forced.stderr);
	assert.equal(report(forced).status, "installed");
	assert.ok(!readFileSync(join(fixture.prefix, "releases", "1.0.0", "runtime", "dist", "index.js"), "utf8").includes("tampered"));
});

test("--no-switch installs a verified version without touching current", (t) => {
	const fixture = buildReleaseFixture(t);
	assert.equal(fixture.install([]).status, 0);
	fixture.addVersion("1.1.0");
	assert.equal(fixture.manifest(["--version", "1.1.0"]).status, 0);
	const result = fixture.install(["--manifest", join(fixture.repoRoot, "releases", "pitsien-v1.1.0.json"), "--no-switch", "--json"]);
	assert.equal(result.status, 0, result.stderr);
	assert.equal(report(result).switched, false);
	assert.equal(currentTarget(fixture.prefix), "1.0.0");
	assert.deepEqual(versions(fixture.prefix), ["1.0.0", "1.1.0"]);
});

test("--prune keeps the current version and at least one rollback version", (t) => {
	const fixture = buildReleaseFixture(t, { versions: ["1.0.0"] });
	assert.equal(fixture.install([]).status, 0);
	for (const version of ["1.1.0", "1.2.0", "1.3.0"]) {
		fixture.addVersion(version);
		assert.equal(fixture.manifest(["--version", version]).status, 0);
		const result = fixture.install(["--manifest", join(fixture.repoRoot, "releases", `pitsien-v${version}.json`)]);
		assert.equal(result.status, 0, result.stderr);
	}
	assert.deepEqual(versions(fixture.prefix), ["1.0.0", "1.1.0", "1.2.0", "1.3.0"]);
	assert.equal(currentTarget(fixture.prefix), "1.3.0");

	const pruned = fixture.install(["--prune", "--keep", "2", "--json"]);
	assert.equal(pruned.status, 0, pruned.stderr);
	const body = report(pruned);
	assert.equal(body.status, "pruned");
	assert.deepEqual(body.kept, ["1.2.0", "1.3.0"]);
	assert.deepEqual(body.removed, ["1.0.0", "1.1.0"]);
	assert.deepEqual(versions(fixture.prefix), ["1.2.0", "1.3.0"]);
	assert.equal(currentTarget(fixture.prefix), "1.3.0");

	// Two versions plus `--keep 2` is a no-op: the only rollback target stays.
	const noop = fixture.install(["--prune", "--json"]);
	assert.equal(noop.status, 0);
	assert.deepEqual(report(noop).removed, []);
	assert.deepEqual(versions(fixture.prefix), ["1.2.0", "1.3.0"]);
});

test("--prune can never delete the current version, even with a low --keep", (t) => {
	const fixture = buildReleaseFixture(t);
	assert.equal(fixture.install([]).status, 0);
	const result = fixture.install(["--prune", "--keep", "1"]);
	assert.equal(result.status, 2, "--keep below 2 is a usage error");
	assert.equal(currentTarget(fixture.prefix), "1.0.0");
	const single = fixture.install(["--prune", "--json"]);
	assert.equal(single.status, 0);
	assert.deepEqual(report(single).removed, []);
	assert.deepEqual(versions(fixture.prefix), ["1.0.0"]);
});

test("the installer never copies or prints a secret, and the layout has no env file", (t) => {
	const fixture = buildReleaseFixture(t);
	fixture.write("repo/.env", "PI_FIXTURE_KEY=super-secret-value\n");
	fixture.write("repo/apps/dashboard/dashboard.env", "PI_DASH_KEY=super-secret-value\n");
	const result = fixture.install(["--json"]);
	assert.equal(result.status, 0, result.stderr);
	assert.doesNotMatch(result.stdout, /super-secret-value/);
	assert.equal(existsSync(join(fixture.prefix, "releases", "1.0.0", ".env")), false);
	assert.equal(existsSync(join(fixture.prefix, "releases", "1.0.0", "dashboard", "dashboard.env")), false);
});

test("--prefix wins over PI_STACK_ROOT, and the environment alone decides the install root", (t) => {
	const fixture = buildReleaseFixture(t);
	const other = join(fixture.sandbox, "prefix-from-env");

	// Both are given: --prefix is the explicit choice and wins.
	const both = fixture.install(["--json"], { PI_STACK_ROOT: other });
	assert.equal(both.status, 0, both.stderr);
	assert.equal(report(both).prefix, fixture.prefix);
	assert.equal(existsSync(join(fixture.prefix, "releases", "1.0.0")), true);
	assert.equal(existsSync(other), false, "--prefix must leave PI_STACK_ROOT untouched");

	// Only the environment is given: it is the install root (never the default ~/pi-stack).
	const viaEnv = fixture.installFromEnv(["--json"], { PI_STACK_ROOT: other });
	assert.equal(viaEnv.status, 0, viaEnv.stderr);
	assert.equal(report(viaEnv).prefix, other);
	assert.equal(currentTarget(other), "1.0.0");
});

test("a missing manifest is refused with the command that generates one", (t) => {
	const fixture = buildReleaseFixture(t, { versions: [] });
	const result = fixture.install(["--json"]);
	assert.equal(result.status, 1);
	assert.match(report(result).error.message, /npm run release:manifest/);
	assert.equal(existsSync(join(fixture.prefix, "releases")), false);
});

test("unknown flags are usage errors, not verdicts", (t) => {
	const fixture = buildReleaseFixture(t);
	const result = fixture.install(["--nonsense"]);
	assert.equal(result.status, 2);
	assert.equal(currentTarget(fixture.prefix), undefined);
	assert.equal(fixture.install(["--rollback", "--prune"]).status, 2);
});