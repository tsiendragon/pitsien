/**
 * What goes into one installed release directory (design §14.1).
 *
 * The install directory is not a copy of the checkout. It holds the built output of the two
 * runnable components (the Pi runtime and the dashboard), the extension sources the agent loads, the
 * product manifest that was verified, and the documents a user needs to identify the install.
 * Secrets, data and logs stay out.
 *
 * `node_modules` is not the checkout's (789 MB of workspace links and third-party packages), it is the
 * *closure* the installed tree needs at run time, resolved and flattened by `deps.mjs`: `jiti` (loaded
 * by the runtime bundle with a run-time `createRequire`), the third-party specifiers the extension
 * sources import, and this repository's extension packages, which the extensions import by bare name.
 * Without it every extension fails to load with `Cannot find module` (see
 * `reports/JITI_PLACEMENT_EXPERIMENT.md`).
 *
 * `.env`, `dashboard.env`, `stack.json` and the agent directory are never read or copied; the
 * installer only creates `<prefix>/shared/`, which is where the machine keeps those.
 *
 * Every source path is relative to the repository root, so one layout describes a checkout, a test
 * fixture and the tree an install produces.
 */
import { createHash } from "node:crypto";
import { execFileSync } from "node:child_process";
import { existsSync, readdirSync, readFileSync, statSync } from "node:fs";
import { join, resolve } from "node:path";

import { DEPENDENCY_DIRECTORY, describeDependencies, dependencyRecord, writeDependencies } from "./deps.mjs";

/** File recording what one release directory contains; written by the installer, read by doctor/rollback. */
export const INSTALL_STATE_FILE = "install.json";

/** The `current` entry point, relative to the install prefix. */
export const CURRENT_LINK = "current";

/** Directory a machine keeps across a switch (§14.1): created, never pruned, never inspected. */
export const SHARED_DIRECTORY = "shared";

/** Directory holding the user-facing entry points of one release, relative to the release directory. */
export const BIN_DIRECTORY = "bin";

/**
 * Extension root of one installed release, relative to the release directory.
 *
 * The extensions are installed as `<release>/extensions/packages/<pkg>` (the `packages` level is kept,
 * because the dashboard resolves `goalExtensionPath` and the supervisor extension from
 * `extensionRoot/packages/...`), so pointing the wrappers at `<release>/extensions` makes the release
 * self-sufficient: no `~/repos/pi-tsien-extension` and no absolute build path is involved.
 */
export const RELEASE_EXTENSIONS_DIRECTORY = "extensions";

/** The file inside a release directory that a `bin/` entry point runs, relative to the release directory. */
export const RELEASE_CLI_PATH = "runtime/dist/bundle/cli.js";

/**
 * The self-hosted dashboard bundle inside a release directory, relative to the release directory.
 *
 * `server.mjs` is one esbuild bundle with every dependency inlined except `node-pty`, whose native
 * binding ships alongside it in `node_modules/node-pty/build/Release/*.node`. It needs no
 * `node_modules` tree, no `tsx` and no sources, so the installed dashboard starts as-is.
 */
export const RELEASE_DASHBOARD_DIRECTORY = "dashboard";

/** The entry point of the self-hosted dashboard bundle, relative to the release directory. */
export const RELEASE_DASHBOARD_SERVER = `${RELEASE_DASHBOARD_DIRECTORY}/server.mjs`;

/**
 * The built dashboard SPA inside a release directory, relative to the release directory.
 *
 * The bundle resolves it as `join(__dirname, "..", "frontend", "dist")` from
 * `dashboard/server.mjs`, so the install must put it at `<release>/frontend/dist` — beside
 * `dashboard/`, not inside it. A `dashboard/frontend-dist` copy would exist on disk and never be
 * served (every `GET /` would 404 with ENOENT on `frontend/dist/index.html`).
 */
export const RELEASE_DASHBOARD_FRONTEND_DIRECTORY = "frontend/dist";

/** The SPA entry point inside a release directory, relative to the release directory. */
export const RELEASE_DASHBOARD_INDEX = `${RELEASE_DASHBOARD_FRONTEND_DIRECTORY}/index.html`;

/** The same file in the checkout, relative to the repository root. */
export const RELEASE_CLI_SOURCE = "packages/coding-agent/dist/bundle/cli.js";

/**
 * The entry points a complete release must have, as data: `name` (file in `bin/`) and the script it
 * runs.
 *
 * They are shell wrappers, not symlinks, because the wrapper locates the release directory from `$0`
 * at run time: a release directory keeps working after the prefix is moved or copied, and no absolute
 * path of the build machine ends up in the installed tree. `exec node` (never an absolute node path)
 * keeps the interpreter the operator chose: the version in `PATH`, as `env` would resolve it.
 *
 * `pi` is the coding agent (the command users type); `pitsien` is the product entry point and is the
 * same CLI, so an operator who only knows the product name can still run it. `pitsien-dashboard` is
 * the dashboard service: a wrapper, not a unit file, so a supervisor (systemd `ExecStart`, launchd
 * `ProgramArguments`) can point at a stable path and the port still comes from the environment.
 */
export function binEntries() {
	return [
		{ name: "pi", target: RELEASE_CLI_PATH, source: RELEASE_CLI_SOURCE, what: "Pi coding agent", extensions: true },
		{
			name: "pitsien",
			target: RELEASE_CLI_PATH,
			source: RELEASE_CLI_SOURCE,
			what: "Pitsien product entry point (same CLI)",
			extensions: true,
		},
		{
			name: "pitsien-dashboard",
			target: RELEASE_DASHBOARD_SERVER,
			source: "apps/dashboard/dist-selfhost/server.mjs",
			what: "Pitsien dashboard server",
			extensions: true,
			environment: ["PI_DASH_PORT"],
		},
	];
}

/**
 * The content of one `bin/` wrapper. `$0` is the wrapper's own path, so the release directory is
 * derived from it (see `binEntries`); nothing is hardcoded and nothing depends on the caller's cwd.
 *
 * A wrapper for an entry with `environment` documents the variables it honours and their default,
 * because those are the knobs an operator sets in the supervisor's unit — they are read from the
 * environment at run time, never baked into the wrapper (`PI_DASH_PORT` defaults to the dashboard's
 * own 7777 when unset, so the wrapper stays correct on any machine and any port).
 *
 * `extensions: true` exports `PI_TSIEN_EXTENSION_ROOT` as the release's own `extensions/` directory,
 * derived from `$0` like everything else. Both sides read it: Pi expands the `${PI_TSIEN_EXTENSION_ROOT}`
 * placeholders of `settings.json`/`extensions.config.json`, and the dashboard's supervisor resolves its
 * default extension paths from it. The `:=` form keeps an explicit operator value, so a deployment can
 * still point at a checkout of the extensions while the release keeps working out of the box.
 */
export function binScript(target, { environment = [], extensions = false } = {}) {
	const envDefaults = { PI_DASH_PORT: "7777" };
	const envComment = environment.map((name) => {
		const fallback = envDefaults[name];
		return `#   ${name}=${fallback ?? ""}${fallback === undefined ? "" : " (default when unset)"}`;
	});
	if (extensions) {
		envComment.push(`#   PI_TSIEN_EXTENSION_ROOT=<release>/${RELEASE_EXTENSIONS_DIRECTORY} (default when unset; an explicit value wins)`);
	}
	return [
		"#!/bin/sh",
		`# Generated by scripts/release/install.mjs: runs ${target} of the release this file was installed in.`,
		...(envComment.length > 0 ? ["# Environment:", ...envComment] : []),
		"set -eu",
		`self=$0`,
		`# Resolve the bin/ directory, following a symlink that points at this wrapper.`,
		`while [ -L "$self" ]; do`,
		`  link=$(readlink "$self")`,
		`  case $link in`,
		`    /*) self=$link ;;`,
		`    *) self=$(dirname "$self")/$link ;;`,
		`  esac`,
		`done`,
		`release=$(cd -- "$(dirname -- "$self")/.." && pwd -P)`,
		...(extensions
			? [
					"# The release carries its own extension sources; this is what Pi and the dashboard resolve.",
					// `${...}` is shell syntax here, not a JS template placeholder.
					': "${PI_TSIEN_EXTENSION_ROOT:=$release/' + RELEASE_EXTENSIONS_DIRECTORY + '}"',
					`export PI_TSIEN_EXTENSION_ROOT`,
				]
			: []),
		`exec node "$release/${target}" "$@"`,
		"",
	].join("\n");
}

/**
 * The copy list: `from` is relative to the repository, `to` relative to the release directory.
 * `exclude` drops top-level entries of a copied directory — the extensions' `test` directories are
 * megabytes of fixtures that no install runs.
 *
 * An entry with `dependencies: true` has no single source directory in the checkout: `describeInstalledTree`
 * resolves the closure (`deps.mjs`) and `copyEntries` writes it. It is listed here so `layout.files`
 * describes the whole installed tree, which is what the tests and `pitsien doctor` read.
 */
export function requiredCopies() {
	return [
		{ from: "packages/coding-agent/dist", to: "runtime/dist", what: "Pi runtime bundle" },
		{ from: "packages/coding-agent/package.json", to: "runtime/package.json", what: "Pi runtime manifest" },
		// `getDocsPath()` resolves `<package dir>/docs` from the bundle's location, i.e. `runtime/docs`.
		// Without it `--help`'s documentation pointers dangle in an installed release.
		{ from: "packages/coding-agent/docs", to: "runtime/docs", what: "Pi runtime documentation" },
		{ from: "package.json", to: "workspace/package.json", what: "workspace package.json" },
		{ from: "package-lock.json", to: "workspace/package-lock.json", what: "workspace lockfile" },
		{
			from: "apps/dashboard/dist-selfhost",
			to: RELEASE_DASHBOARD_DIRECTORY,
			what: "dashboard self-host bundle (server.mjs + node-pty)",
		},
		{ from: "apps/dashboard/frontend/dist", to: RELEASE_DASHBOARD_FRONTEND_DIRECTORY, what: "dashboard frontend build" },
		{ from: "apps/dashboard/package.json", to: "dashboard/package.json", what: "dashboard manifest" },
		{
			// Keeps the `packages/` level: the dashboard resolves extension paths as
			// `extensionRoot/packages/<pkg>/src/index.ts` (supervisor/config.ts), and `extensionRoot`
			// is the `extensions/` directory the wrappers export.
			from: "extensions/packages",
			to: `${RELEASE_EXTENSIONS_DIRECTORY}/packages`,
			what: "extension package sources",
			exclude: ["test"],
		},
		{
			// `extensions/supervisor/index.ts` is loaded by the dashboard's supervisor, not by Pi's
			// extension list. It lives in `extensions/extensions/` in the checkout, which becomes
			// `<release>/extensions/extensions/supervisor/index.ts` — the path `supervisor/config.ts`
			// derives from `extensionRoot`. Renaming it to `supervisor/` would need a logic change there.
			from: "extensions/extensions",
			to: `${RELEASE_EXTENSIONS_DIRECTORY}/extensions`,
			what: "supervisor extension source",
			exclude: ["test"],
		},
		{
			// The extension packages import each other's modules by package name
			// (`pi-tsien-shared/src/lib/live-observer.ts`), which Node resolves through `node_modules`.
			// The checkout satisfies that with workspace symlinks under `extensions/node_modules`; an
			// installed tree cannot (a symlink breaks the tree digest and points at the build machine),
			// so the extension project gets real copies of its own packages, one level up from
			// `extensions/packages/<pkg>/src`. `extensions/node_modules` is not published, so an
			// extension cannot pin a stale copy of another one.
			from: "extensions/packages",
			to: `${RELEASE_EXTENSIONS_DIRECTORY}/${DEPENDENCY_DIRECTORY}`,
			what: "extension packages, resolvable by bare name",
			exclude: ["test"],
		},
		{
			// Vendored sources an extension reaches with a relative path (`../../vendor/...`), which the
			// per-package dependency closure does not see.
			from: "extensions/vendor",
			to: `${RELEASE_EXTENSIONS_DIRECTORY}/vendor`,
			what: "vendored extension sources",
			exclude: ["test"],
		},
		{
			// `pi-tsien-secret-guard` reads its own `config/` from the repository root of the extension
			// project (secretGuardRoot), not from `node_modules`.
			from: "extensions/config",
			to: `${RELEASE_EXTENSIONS_DIRECTORY}/config`,
			what: "extension configuration",
		},
		{
			dependencies: true,
			to: DEPENDENCY_DIRECTORY,
			what: "runtime and extension dependencies (node_modules)",
		},
	];
}

function statKind(path) {
	try {
		const stat = statSync(path);
		if (stat.isDirectory()) return "directory";
		if (stat.isFile()) return "file";
		return "other";
	} catch {
		return undefined;
	}
}

/**
 * The release tree for a checkout, as data: where the source is (`repoRoot`), what to copy, what is
 * missing, the entry points to generate (they have no source file; their bytes are fixed by
 * `binEntries`), and a digest of the copied source bytes. A non-empty `missing` means the checkout was
 * not built, which the installer refuses. `repoRoot` is part of the layout so a consumer of `files`
 * never has to carry the checkout root separately — the installer copies `repoRoot` + `files[i].from`.
 *
 * The generated `bin/` wrappers are part of `digestSources`' input on purpose: a change to the wrapper
 * text must invalidate the build digest of a checkout, so an install can never mix the bytes of one
 * wrapper version with the digest of another.
 */
export function describeInstalledTree({ repoRoot }) {
	const root = resolve(repoRoot);
	const files = [];
	const missing = [];
	for (const entry of requiredCopies()) {
		if (entry.dependencies === true) {
			files.push(entry);
			continue;
		}
		const source = join(root, entry.from);
		if (!existsSync(source)) {
			missing.push(entry.from);
			continue;
		}
		files.push(entry);
	}
	if (missing.length === 0 && !existsSync(join(root, RELEASE_CLI_SOURCE))) {
		missing.push(RELEASE_CLI_SOURCE);
	}
	const dependencies = missing.length === 0 ? describeDependencies({ repoRoot: root }) : undefined;
	return {
		repoRoot: root,
		files,
		bin: binEntries(),
		missing,
		missingDependencies: dependencies === undefined ? [] : dependencies.missing.map((entry) => entry.name),
		dependencies,
		sourceCommit: readGitCommit(root),
		buildTreeSha256: digestSources(root, files),
	};
}

function readGitCommit(repoRoot) {
	try {
		return execFileSync("git", ["-C", repoRoot, "rev-parse", "HEAD"], {
			encoding: "utf8",
			stdio: ["ignore", "pipe", "pipe"],
		}).trim();
	} catch {
		return undefined;
	}
}

/**
 * Digest over the build inputs an install copies: relative path, then bytes, in sorted order.
 *
 * The resolved dependency closure is deliberately not part of it. It is 25 MB of third-party bytes
 * that `install.json` records per name and version (`resolvedDependencies`), and the tree digest the
 * install computes over the installed files (`treeSha256`) already covers them; folding them in here
 * would only make every build digest depend on the version of an indirect dependency.
 */
export function digestSources(repoRoot, files) {
	const hash = createHash("sha256");
	const walk = (path, relative, exclude) => {
		const kind = statKind(path);
		if (kind === "directory") {
			for (const name of readdirSync(path).sort()) {
				if (exclude?.includes(name)) continue;
				walk(join(path, name), `${relative}/${name}`, undefined);
			}
			return;
		}
		if (kind !== "file") return;
		hash.update(`f\0${relative}\0`);
		hash.update(readFileSync(path));
		hash.update("\0");
	};
	for (const entry of files) {
		if (entry.dependencies === true) continue;
		walk(join(repoRoot, entry.from), entry.from, entry.exclude);
	}
	for (const entry of binEntries()) {
		hash.update(`f\0${BIN_DIRECTORY}/${entry.name}\0`);
		hash.update(binScript(entry.target, { environment: entry.environment, extensions: entry.extensions }));
		hash.update("\0");
	}
	return hash.digest("hex");
}