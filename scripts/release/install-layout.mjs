/**
 * What goes into one installed release directory (design §14.1).
 *
 * The install directory is not a copy of the checkout. It holds the built output of the two
 * runnable components (the Pi runtime and the dashboard), the extension sources the agent loads, the
 * product manifest that was verified, and the documents a user needs to identify the install.
 * Dependency trees, secrets, data and logs stay out:
 *
 * - `node_modules` is deliberately excluded. It is 789 MB of workspace links and third-party
 *   packages, it is not reproducible from the release bytes, and a copy would silently mix the
 *   checkout's hoisting with the installed version. Hydrating dependencies into a release is the job
 *   of the (not yet written) `pitsien update`, which runs the recorded package manager.
 * - `.env`, `dashboard.env`, `stack.json` and the agent directory are never read or copied; the
 *   installer only creates `<prefix>/shared/`, which is where the machine keeps those.
 *
 * Every source path is relative to the repository root, so one layout describes a checkout, a test
 * fixture and the tree an install produces.
 */
import { createHash } from "node:crypto";
import { execFileSync } from "node:child_process";
import { existsSync, readdirSync, readFileSync, statSync } from "node:fs";
import { join, resolve } from "node:path";

/** File recording what one release directory contains; written by the installer, read by doctor/rollback. */
export const INSTALL_STATE_FILE = "install.json";

/** The `current` entry point, relative to the install prefix. */
export const CURRENT_LINK = "current";

/** Directory a machine keeps across a switch (§14.1): created, never pruned, never inspected. */
export const SHARED_DIRECTORY = "shared";

/** Directory holding the user-facing entry points of one release, relative to the release directory. */
export const BIN_DIRECTORY = "bin";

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
		{ name: "pi", target: RELEASE_CLI_PATH, source: RELEASE_CLI_SOURCE, what: "Pi coding agent" },
		{ name: "pitsien", target: RELEASE_CLI_PATH, source: RELEASE_CLI_SOURCE, what: "Pitsien product entry point (same CLI)" },
		{
			name: "pitsien-dashboard",
			target: RELEASE_DASHBOARD_SERVER,
			source: "apps/dashboard/dist-selfhost/server.mjs",
			what: "Pitsien dashboard server",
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
 */
export function binScript(target, { environment = [] } = {}) {
	const envDefaults = { PI_DASH_PORT: "7777" };
	const envComment = environment.map((name) => {
		const fallback = envDefaults[name];
		return `#   ${name}=${fallback ?? ""}${fallback === undefined ? "" : " (default when unset)"}`;
	});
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
		`exec node "$release/${target}" "$@"`,
		"",
	].join("\n");
}

/**
 * The copy list: `from` is relative to the repository, `to` relative to the release directory.
 * `exclude` drops top-level entries of a copied directory — the extensions' `test` directories are
 * megabytes of fixtures that no install runs.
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
		{ from: "extensions/packages", to: "extensions", what: "extension sources", exclude: ["test"] },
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
	return {
		repoRoot: root,
		files,
		bin: binEntries(),
		missing,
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

/** Digest over the build inputs an install copies: relative path, then bytes, in sorted order. */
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
	for (const entry of files) walk(join(repoRoot, entry.from), entry.from, entry.exclude);
	for (const entry of binEntries()) {
		hash.update(`f\0${BIN_DIRECTORY}/${entry.name}\0`);
		hash.update(binScript(entry.target, { environment: entry.environment }));
		hash.update("\0");
	}
	return hash.digest("hex");
}