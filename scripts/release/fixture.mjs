/**
 * Fixture checkout and install root for the release tests (`manifest.test.mjs`, `install.test.mjs`).
 *
 * The tests must not depend on this machine's `~/pi-stack`, on a built checkout, or on the refs of
 * the repository they run in. Everything here is created below `os.tmpdir()`:
 *
 * ```text
 * <sandbox>/home                   fake HOME (git config, nothing else)
 * <sandbox>/repo                   the "checkout": package.json files, lockfile, built dist trees
 * <sandbox>/prefix                 the install root the installer writes into
 * ```
 *
 * The checkout is a real git repository with `official_pi` and an upstream `v1.7.0` tag, because
 * manifest generation reads both. Every git call — from the test and from the spawned scripts — uses
 * `isolatedGitEnv`, so an inherited `GIT_DIR` from a hook in a linked worktree cannot make a fixture
 * script read or write the surrounding checkout instead.
 *
 * The `releases/schema.json` of the real repository is copied in rather than restated, so the
 * fixture registry is validated against the schema document that ships.
 */
import { spawnSync } from "node:child_process";
import { copyFileSync, existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, realpathSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

import { isolatedGitEnv, runGit } from "../test/git-isolation.mjs";
import { DEPENDENCY_ROOTS } from "./deps.mjs";

const releaseDirectory = fileURLToPath(new URL(".", import.meta.url));
const repositoryRoot = dirname(dirname(releaseDirectory));

/** The scripts under test, as the paths a user (and npm run) would invoke. */
export const MANIFEST_SCRIPT = join(releaseDirectory, "manifest.mjs");
export const INSTALL_SCRIPT = join(releaseDirectory, "install.mjs");

/** The upstream release the fixture claims to be based on; the commit is a fixed 40-hex value. */
const UPSTREAM_TAG = "v1.7.0";

function write(path, contents) {
	mkdirSync(dirname(path), { recursive: true });
	writeFileSync(path, contents, "utf8");
}

function writeJson(path, value) {
	write(path, `${JSON.stringify(value, null, 2)}\n`);
}

/** The lockfile the fixture checkout carries; any change to it must invalidate a manifest. */
function lockfileFor(version) {
	return { name: "pitsien-fixture", version, lockfileVersion: 3, requires: true, packages: {} };
}

/** Version recorded for every fixture dependency package, so an assertion can name it. */
export const FIXTURE_DEPENDENCY_VERSION = "99.0.0";

/**
 * The dependency closure the installer resolves (`deps.mjs`) has to exist in any installable checkout:
 * every root package, plus one dependency that only the flat search root provides, plus the directories
 * the closure must skip. Stand-ins are enough — the closure walk reads `package.json` and the copy is
 * byte-wise — and they keep the release tests from needing a real `npm ci`.
 */
function writeFixtureDependencies(repoRoot) {
	const projectModules = join(repoRoot, "extensions", "node_modules");
	for (const root of DEPENDENCY_ROOTS) {
		const directory = join(projectModules, root.name);
		writeJson(join(directory, "package.json"), {
			name: root.name,
			version: FIXTURE_DEPENDENCY_VERSION,
			dependencies: { "fixture-leaf": "^1.0.0" },
		});
		write(join(directory, "index.js"), `module.exports = ${JSON.stringify(root.name)};\n`);
		// Directories the closure must not install: no release runs a dependency's tests or docs.
		write(join(directory, "test", "index.test.js"), "throw new Error('not installed');\n");
		write(join(directory, "docs", "guide.md"), "# not installed\n");
	}
	// A dependency of a dependency, present only in the flat root: the "package-local first, root
	// fallback" rule has to find it, and the installed tree has to carry it.
	writeJson(join(projectModules, "fixture-leaf", "package.json"), {
		name: "fixture-leaf",
		version: FIXTURE_DEPENDENCY_VERSION,
	});
	write(join(projectModules, "fixture-leaf", "index.js"), "module.exports = 1;\n");
}

/**
 * Builds the sandbox, the fixture checkout and its first product manifest.
 *
 * `versions` are the product versions the fixture checkout has manifests for. Each one differs only
 * in the root `package.json` version and a byte inside the runtime bundle, so an install of a second
 * version produces a different tree without needing a different lockfile.
 */
export function buildReleaseFixture(t, { versions = ["1.0.0"], extensions } = {}) {
	const sandbox = realpathSync(mkdtempSync(join(tmpdir(), "pitsien-release-fixture-")));
	t.after(() => rmSync(sandbox, { recursive: true, force: true }));
	const env = isolatedGitEnv({ home: join(sandbox, "home") });
	const repoRoot = join(sandbox, "repo");
	const prefix = join(sandbox, "prefix");

	const extensionVersions = extensions ?? { "pi-tsien-fixture-a": "0.1.1", "pi-tsien-fixture-b": "0.2.0" };

	writeJson(join(repoRoot, "package.json"), { name: "pitsien-fixture", version: versions[0], private: true });
	writeJson(join(repoRoot, "package-lock.json"), lockfileFor(versions[0]));
	writeJson(join(repoRoot, "packages", "coding-agent", "package.json"), {
		name: "@earendil-works/pi-coding-agent",
		version: "1.7.0-tsien.1",
	});
	writeJson(join(repoRoot, "apps", "dashboard", "package.json"), { name: "pi-dashboard", version: "1.0.0" });
	writeJson(join(repoRoot, "packages", "tsien-protocol", "package.json"), {
		name: "@earendil-works/pi-tsien-protocol",
		version: "0.1.0",
		private: true,
	});
	for (const [name, version] of Object.entries(extensionVersions)) {
		writeJson(join(repoRoot, "extensions", "packages", name, "package.json"), { name, version });
		write(join(repoRoot, "extensions", "packages", name, "src", "index.ts"), `export const name = "${name}";\n`);
		write(join(repoRoot, "extensions", "packages", name, "test", "index.test.ts"), "// not installed\n");
	}

	// Built output, as `npm run build` would leave it.
	write(join(repoRoot, "packages", "coding-agent", "dist", "bundle", "cli.js"), "export const version = \"1.7.0-tsien.1\";\n");
	write(join(repoRoot, "packages", "coding-agent", "dist", "index.js"), "export {};\n");
	write(join(repoRoot, "packages", "coding-agent", "docs", "index.md"), "# Fixture documentation\n");
	// The extension project the release copies beside its packages: the supervisor extension the
	// dashboard loads, vendored sources and the configuration a secret-guard extension reads.
	write(join(repoRoot, "extensions", "extensions", "supervisor", "index.ts"), "export default () => {};\n");
	write(join(repoRoot, "extensions", "vendor", "pi-web-tools", "VENDORED.md"), "# vendored\n");
	writeJson(join(repoRoot, "extensions", "config", "extensions.standalone.json"), { version: 1, packages: [] });
	writeFixtureDependencies(repoRoot);
	// The release copies the dashboard's self-host bundle (not the `tsc` output): one ESM file with
	// every dependency inlined except node-pty, whose native binding travels beside it.
	write(join(repoRoot, "apps", "dashboard", "dist-selfhost", "server.mjs"), `console.log("fixture dashboard");\n`);
	write(join(repoRoot, "apps", "dashboard", "dist-selfhost", "node_modules", "node-pty", "build", "Release", "pty.node"), "fixture-binding\n");
	write(
		join(repoRoot, "apps", "dashboard", "frontend", "dist", "index.html"),
		'<!doctype html>\n<html>\n  <body>\n    <div id="root"></div>\n    <script type="module" src="/assets/index.js"></script>\n  </body>\n</html>\n',
	);

	mkdirSync(join(repoRoot, "releases"), { recursive: true });
	copyFileSync(join(repositoryRoot, "releases", "schema.json"), join(repoRoot, "releases", "schema.json"));

	runGit(sandbox, ["init", "--quiet", "--initial-branch=main", repoRoot], env);
	runGit(repoRoot, ["config", "user.email", "fixture@example.com"], env);
	runGit(repoRoot, ["config", "user.name", "Fixture"], env);
	runGit(repoRoot, ["add", "--all"], env);
	runGit(repoRoot, ["commit", "--quiet", "-m", "fixture checkout"], env);
	const upstreamCommit = runGit(repoRoot, ["rev-parse", "HEAD"], env).trim();
	runGit(repoRoot, ["branch", "official_pi", "HEAD"], env);
	runGit(repoRoot, ["tag", "-a", UPSTREAM_TAG, "-m", UPSTREAM_TAG], env);

	const fixture = {
		sandbox,
		repoRoot,
		prefix,
		env,
		upstreamCommit,
		upstreamTag: UPSTREAM_TAG,
		extensionVersions,
		/** Runs `scripts/release/manifest.mjs` in the fixture checkout; returns the spawnSync result. */
		manifest(args, extraEnv = {}) {
			return spawnSync(process.execPath, [MANIFEST_SCRIPT, "--repo-root", repoRoot, ...args], {
				encoding: "utf8",
				env: { ...env, ...extraEnv },
			});
		},
		/** Runs `scripts/release/install.mjs` against the fixture prefix; returns the spawnSync result. */
		install(args, extraEnv = {}) {
			return spawnSync(
				process.execPath,
				[INSTALL_SCRIPT, "--repo-root", repoRoot, "--prefix", prefix, ...args],
				{ encoding: "utf8", env: { ...env, ...extraEnv } },
			);
		},
		/**
		 * Runs `scripts/release/install.mjs` *without* `--prefix`, so the install root comes from
		 * `PI_STACK_ROOT` exactly as it does for a user who exports it. The resolved root must stay inside
		 * the sandbox: a test that forgot to set `PI_STACK_ROOT` would otherwise install into the real
		 * `~/pi-stack/pitsien`, which the suite must never touch.
		 */
		installFromEnv(args, extraEnv = {}) {
			const root = extraEnv.PI_STACK_ROOT ?? env.PI_STACK_ROOT;
			if (typeof root !== "string" || !resolve(root).startsWith(`${sandbox}/`)) {
				throw new Error(
					`installFromEnv needs a PI_STACK_ROOT inside ${sandbox}, got ${JSON.stringify(root)}: ` +
						"the tests never write the real install root",
				);
			}
			return spawnSync(process.execPath, [INSTALL_SCRIPT, "--repo-root", repoRoot, ...args], {
				encoding: "utf8",
				env: { ...env, ...extraEnv },
			});
		},
		readJson(relative) {
			return JSON.parse(readFileSync(join(sandbox, relative), "utf8"));
		},
		read(relative) {
			return readFileSync(join(sandbox, relative), "utf8");
		},
		writeJson(relative, value) {
			writeJson(join(sandbox, relative), value);
		},
		write(relative, contents) {
			write(join(sandbox, relative), contents);
		},
		remove(relative) {
			rmSync(join(sandbox, relative), { recursive: true, force: true });
		},
		/**
		 * Makes `version` installable from this checkout: the product version (root `package.json` and
		 * every published `packages/*` workspace, which the release scripts keep in lockstep) and a
		 * runtime bundle byte change, so the installed tree differs per version while the manifest stays
		 * content-verified.
		 */
		addVersion(version) {
			const root = JSON.parse(fixture.read("repo/package.json"));
			root.version = version;
			fixture.writeJson("repo/package.json", root);
			for (const directory of readdirSync(join(repoRoot, "packages"), { withFileTypes: true })) {
				if (!directory.isDirectory()) continue;
				const path = join(repoRoot, "packages", directory.name, "package.json");
				if (!existsSync(path)) continue;
				const pkg = JSON.parse(readFileSync(path, "utf8"));
				if (pkg.private === true) continue;
				fixture.writeJson(`repo/packages/${directory.name}/package.json`, { ...pkg, version });
			}
			fixture.write("repo/packages/coding-agent/dist/bundle/cli.js", `export const version = "${version}";\n`);
			return version;
		},
	};

	const manifestFiles = [];
	for (const version of versions) {
		fixture.addVersion(version);
		const result = fixture.manifest(["--version", version, "--json"]);
		if (result.status !== 0) {
			throw new Error(`fixture manifest generation failed for ${version}:\n${result.stdout}\n${result.stderr}`);
		}
		manifestFiles.push(`releases/pitsien-v${version}.json`);
	}
	// Leave the checkout at its first version, the state a fresh install starts from. A fixture built
	// with no version at all keeps the packages' own lockstep version untouched.
	if (versions.length > 0) fixture.addVersion(versions[0]);
	return Object.assign(fixture, { manifestFiles });
}