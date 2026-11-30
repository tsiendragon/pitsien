#!/usr/bin/env node
/**
 * Versioned install, atomic switch and rollback (design §14.1, stage E).
 *
 * Layout, all below `--prefix` (default `~/pi-stack/pitsien`, overridable with `PI_STACK_ROOT`):
 *
 * ```text
 * <prefix>/releases/<version>/         one directory per installed version, complete or absent
 * <prefix>/current -> releases/<version>
 * <prefix>/stack.json                  the applied selection (for humans and for `pitsien doctor`)
 * <prefix>/shared/                     config and data that survive a switch; created, never pruned
 * ```
 *
 * The rules this script keeps:
 *
 * - Install, never mutate: a version directory is built in `<prefix>/.tmp-<version>-<pid>`, completed
 *   with its `install.json`, then `rename`d into `releases/<version>`. A reader that sees the
 *   directory sees a finished version; an interrupted install leaves only a dot-prefixed temporary
 *   that no reader counts.
 * - Switch atomically: `current` is replaced by symlinking a fresh name and `rename`ing it over the
 *   old link, so `current` is at every instant either the old version or the new one.
 * - Fail safe: everything before the switch runs while `current` still points at the old version, and
 *   a failed switch restores the previous target before the error escapes. The tests assert this by
 *   breaking the manifest and the build output.
 * - Keep the rollback version: nothing is deleted unless `--prune` is explicit, and `--prune` always
 *   keeps `current` plus at least one more version (`--keep`, minimum 2).
 * - `--rollback` resolves the target from `stack.json`'s `previous` and verifies the directory still
 *   exists, instead of trusting a recorded number alone (the defect the old `stack-update.sh` had,
 *   see docs/MIGRATION_BASELINE.md §0.9).
 *
 * Secrets: this script reads the manifest, `package.json`, `package-lock.json`, the built trees and
 * `git`. It never opens an env file, the agent directory or a key file, and prints no secrets.
 *
 * Usage:
 *   node scripts/release/install.mjs                        # install this checkout, switch current
 *   node scripts/release/install.mjs --prefix /tmp/pitsien   # another install root (tests do this)
 *   node scripts/release/install.mjs --manifest releases/pitsien-v1.0.0.json
 *   node scripts/release/install.mjs --no-switch             # install and verify, keep current
 *   node scripts/release/install.mjs --rollback              # switch back to the previous version
 *   node scripts/release/install.mjs --prune --keep 2        # delete older versions, keep two
 *   node scripts/release/install.mjs --json                  # one JSON report on stdout
 *
 * Exit codes: 0 success, 1 refused or failed (current unchanged or restored), 2 usage error.
 */
import { createHash } from "node:crypto";
import {
	chmodSync,
	cpSync,
	existsSync,
	mkdirSync,
	readdirSync,
	readFileSync,
	readlinkSync,
	renameSync,
	rmSync,
	symlinkSync,
	writeFileSync,
} from "node:fs";
import { homedir } from "node:os";
import { basename, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

import { CURRENT_LINK, INSTALL_STATE_FILE, SHARED_DIRECTORY, binEntries, binScript, describeInstalledTree } from "./install-layout.mjs";
import { dependencyRecord, writeDependencies } from "./deps.mjs";
import { DEFAULT_REPO_ROOT, currentPlatform, manifestPath, readProductVersion, sha256File, validateManifestSchema, verifyManifestContent } from "./manifest.mjs";

/** Default install root from the design (§14.1). */
export const DEFAULT_PREFIX = join(homedir(), "pi-stack", "pitsien");

/** File holding the applied selection, relative to the install prefix. */
export const STATE_FILE = "stack.json";

/**
 * Directory at the prefix that holds the entry points a user puts on `PATH`, relative to the prefix.
 *
 * Each entry is a relative symlink into `current/bin/`, so it keeps working across a switch and a
 * rollback without being rewritten, and a copied or moved prefix still resolves.
 */
export const PREFIX_BIN_DIRECTORY = "bin";

class UsageError extends Error {}

const OPTION_HANDLERS = {
	"--json": (options) => {
		options.json = true;
	},
	"--rollback": (options) => {
		options.rollback = true;
	},
	"--prune": (options) => {
		options.prune = true;
	},
	"--no-switch": (options) => {
		options.switch = false;
	},
	"--force": (options) => {
		options.force = true;
	},
	"--prefix": (options, value) => {
		options.prefix = resolve(value);
	},
	"--repo-root": (options, value) => {
		options.repoRoot = resolve(value);
	},
	"--manifest": (options, value) => {
		options.manifest = resolve(value);
	},
	"--keep": (options, value) => {
		options.keep = Number.parseInt(value, 10);
	},
	"--help": (options) => {
		options.help = true;
	},
};

const OPTIONS_TAKING_A_VALUE = new Set(["--prefix", "--repo-root", "--manifest", "--keep"]);

/** Parses the CLI. Usage errors are thrown, never turned into a verdict about the install. */
export function readOptions(argv, env = process.env) {
	const options = {
		repoRoot: DEFAULT_REPO_ROOT,
		prefix: env.PI_STACK_ROOT?.trim() ? resolve(env.PI_STACK_ROOT.trim()) : DEFAULT_PREFIX,
		json: false,
		keep: 2,
	};
	for (let index = 0; index < argv.length; index += 1) {
		const arg = argv[index];
		const handler = OPTION_HANDLERS[arg];
		if (handler === undefined) throw new UsageError(`Unknown argument: ${arg} (see --help)`);
		if (OPTIONS_TAKING_A_VALUE.has(arg)) {
			const value = argv[++index];
			if (value === undefined || value.startsWith("--")) throw new UsageError(`${arg} needs a value`);
			handler(options, value);
		} else {
			handler(options);
		}
	}
	if (!Number.isInteger(options.keep) || options.keep < 2) {
		throw new UsageError("--keep must be an integer of at least 2: the current version plus one rollback version");
	}
	if (options.help) return options;
	if (options.rollback && (options.prune || options.manifest !== undefined || options.force)) {
		throw new UsageError("--rollback cannot be combined with --prune, --manifest or --force");
	}
	if (options.prune && (options.manifest !== undefined || options.force || options.switch === false)) {
		throw new UsageError("--prune cannot be combined with --manifest, --force or --no-switch");
	}
	return options;
}

function printHelp() {
	console.log(`Usage: node scripts/release/install.mjs [options]

Installs this checkout into <prefix>/releases/<version>/ and switches <prefix>/current atomically.

Options:
  --prefix <path>     Install root (default $PI_STACK_ROOT or ~/pi-stack/pitsien)
  --repo-root <path>  Checkout to install (default: this script's repository)
  --manifest <path>   Manifest to record (default releases/pitsien-v<checkout version>.json)
  --no-switch         Install and verify only; leave current where it is
  --rollback          Switch back to the version applied before the current one
  --prune             Delete versions beyond --keep (keeps current plus at least one previous)
  --keep <n>          How many versions --prune keeps; minimum 2
  --force             Replace an existing version directory or an unverified manifest
  --json              Machine-readable report on stdout
  -h, --help          This help

Exit codes: 0 success, 1 refused or failed (current unchanged or restored), 2 usage error.`);
}

/* --------------------------------------------------------------------------------------------- */
/* Reading and writing the install root                                                           */
/* --------------------------------------------------------------------------------------------- */

/** Version directory names under `<prefix>/releases`, sorted. Dot-prefixed temporaries are ignored. */
export function listVersions(prefix) {
	const directory = join(prefix, "releases");
	if (!existsSync(directory)) return [];
	return readdirSync(directory, { withFileTypes: true })
		.filter((entry) => entry.isDirectory() && !entry.name.startsWith("."))
		.map((entry) => entry.name)
		.sort();
}

/** The version `current` points at, or `undefined` when the link is missing or dangling. */
export function readCurrentVersion(prefix) {
	let target;
	try {
		target = readlinkSync(join(prefix, CURRENT_LINK));
	} catch {
		return undefined;
	}
	const name = basename(target);
	return existsSync(join(prefix, "releases", name)) ? name : undefined;
}

/** `<prefix>/stack.json`, the applied selection; `undefined` when absent or not valid JSON. */
export function readState(prefix) {
	const path = join(prefix, STATE_FILE);
	if (!existsSync(path)) return undefined;
	try {
		return JSON.parse(readFileSync(path, "utf8"));
	} catch {
		return undefined;
	}
}

function writeState(prefix, state) {
	const path = join(prefix, STATE_FILE);
	const temporary = `${path}.tmp-${String(process.pid)}`;
	writeFileSync(temporary, `${JSON.stringify(state, null, 2)}\n`, "utf8");
	renameSync(temporary, path);
}

/** The release directory's own state file, `undefined` when it is not a complete install. */
export function readInstallState(prefix, version) {
	const path = join(prefix, "releases", version, INSTALL_STATE_FILE);
	if (!existsSync(path)) return undefined;
	try {
		return JSON.parse(readFileSync(path, "utf8"));
	} catch {
		return undefined;
	}
}

/** SHA-256 over every file in `directory` (path, then bytes, sorted), excluding `install.json`. */
export function digestTree(directory) {
	const hash = createHash("sha256");
	const walk = (current, relative) => {
		const entries = readdirSync(current, { withFileTypes: true }).sort((left, right) =>
			left.name < right.name ? -1 : left.name > right.name ? 1 : 0,
		);
		for (const entry of entries) {
			if (relative === "" && entry.name === INSTALL_STATE_FILE) continue;
			const childRelative = relative === "" ? entry.name : `${relative}/${entry.name}`;
			const child = join(current, entry.name);
			if (entry.isDirectory()) walk(child, childRelative);
			else digestFile(hash, child, childRelative);
		}
	};
	walk(directory, "");
	return hash.digest("hex");
}

function digestFile(hash, path, relative) {
	hash.update(`f\0${relative}\0`);
	hash.update(readFileSync(path));
	hash.update("\0");
}

/* --------------------------------------------------------------------------------------------- */
/* The switch                                                                                     */
/* --------------------------------------------------------------------------------------------- */

/**
 * Points `<prefix>/current` at `releases/<version>`, atomically.
 *
 * `symlink` to a fresh name then `rename` over the existing entry: `rename` replaces the directory
 * entry in one step, so `current` is never absent. The target is relative, so a moved or copied
 * prefix keeps working. A failed rename restores the previous target before rethrowing.
 */
export function switchCurrent(prefix, version) {
	const link = join(prefix, CURRENT_LINK);
	let previous;
	try {
		previous = readlinkSync(link);
	} catch {
		previous = undefined;
	}
	const staging = join(prefix, `.current-${String(process.pid)}-${String(Date.now())}`);
	symlinkSync(join("releases", version), staging, "dir");
	try {
		renameSync(staging, link);
	} catch (error) {
		rmSync(staging, { force: true });
		if (previous !== undefined) {
			const restore = join(prefix, `.current-restore-${String(process.pid)}`);
			symlinkSync(previous, restore, "dir");
			renameSync(restore, link);
		}
		throw error;
	}
	return { version, previous: previous === undefined ? undefined : basename(previous) };
}

/* --------------------------------------------------------------------------------------------- */
/* Install                                                                                        */
/* --------------------------------------------------------------------------------------------- */

function checkoutVersion(repoRoot) {
	return readProductVersion(repoRoot);
}

/** The manifest to install: the explicit one, else the registry entry for the checkout's version. */
export function resolveManifest({ repoRoot, manifest: explicit }) {
	const path = explicit ?? manifestPath(repoRoot, checkoutVersion(repoRoot));
	if (!existsSync(path)) {
		throw new Error(
			`no manifest at ${path}; run 'npm run release:manifest' first. A version is installed from its ` +
				"recorded combination, never from an unrecorded checkout",
		);
	}
	let manifest;
	try {
		manifest = JSON.parse(readFileSync(path, "utf8"));
	} catch (error) {
		throw new Error(`${path}: not valid JSON (${error instanceof Error ? error.message : String(error)})`);
	}
	return { path, manifest };
}

/**
 * Copies the release tree into a temporary directory below `<prefix>` and writes the state file.
 *
 * Every step that can fail happens here, while `current` still points at the old version and no
 * `releases/<version>` exists yet.
 */
function stageRelease({ prefix, version, repoRoot, layout, state, manifestPath: manifestFile }) {
	mkdirSync(join(prefix, "releases"), { recursive: true });
	const staging = join(prefix, `.tmp-${version}-${String(process.pid)}`);
	rmSync(staging, { recursive: true, force: true });
	try {
		mkdirSync(staging, { recursive: true });
		copyEntries(repoRoot, layout.files, staging, layout.dependencies);
		const bin = writeBinEntries(staging, layout.bin);
		cpSync(manifestFile, join(staging, "manifest.json"), { dereference: true });
		writeFileSync(join(staging, INSTALL_STATE_FILE), `${JSON.stringify({ ...state, bin }, null, 2)}\n`, "utf8");
		return staging;
	} catch (error) {
		rmSync(staging, { recursive: true, force: true });
		throw error;
	}
}

/**
 * Writes one `bin/` wrapper per entry point into a staged release and returns their relative paths.
 *
 * The wrappers are generated, not copied: their content is the same for every release (it is derived
 * from `$0` at run time), so the only per-release fact is which scripts exist. Mode 0o755 makes them
 * executable for the owner, the group and others, like any installed command.
 */
function writeBinEntries(releaseDirectory, entries) {
	const directory = join(releaseDirectory, PREFIX_BIN_DIRECTORY);
	mkdirSync(directory, { recursive: true });
	for (const entry of entries) {
		const target = join(directory, entry.name);
		writeFileSync(target, binScript(entry.target, { environment: entry.environment, extensions: entry.extensions }), {
			encoding: "utf8",
			mode: 0o755,
		});
		chmodSync(target, 0o755);
	}
	return entries.map((entry) => `${PREFIX_BIN_DIRECTORY}/${entry.name}`).sort();
}

function copyEntries(repoRoot, files, destination, dependencies) {
	if (typeof repoRoot !== "string" || repoRoot === "") {
		throw new Error("the install layout has no source checkout; refusing to copy an undefined path");
	}
	for (const entry of files) {
		if (entry.dependencies === true) {
			// The dependency closure has no single source directory: it is resolved package by package
			// from the checkout's `node_modules` and written flat into `<release>/node_modules`.
			if (dependencies === undefined) throw new Error("the install layout has no resolved dependencies");
			writeDependencies({ packages: dependencies.packages, destination });
			continue;
		}
		const target = join(destination, entry.to);
		mkdirSync(join(target, ".."), { recursive: true });
		cpSync(join(repoRoot, entry.from), target, {
			recursive: true,
			dereference: true,
			filter: (source) => entry.exclude === undefined || !entry.exclude.includes(basename(source)),
		});
	}
}

/**
 * Refusals, in the order they must be checked: manifest well-formed, manifest matching this checkout,
 * platform recorded, build output present, dependencies installed. Each one leaves the install root
 * untouched.
 *
 * The two manifest checks are deliberately different. A manifest that violates the schema can never be
 * installed (`--force` does not exist to override a malformed contract), while a well-formed manifest
 * whose content does not match this checkout — lockfile digest, component versions, upstream base — is
 * exactly what `--force` is for: installing a combination the operator accepts as unverified.
 */
function preflight(options) {
	const { path: manifestFile, manifest } = resolveManifest({ repoRoot: options.repoRoot, manifest: options.manifest });

	const fileName = basename(manifestFile);
	const schemaErrors = validateManifestSchema(manifest, { fileName });
	if (schemaErrors.length > 0) throw new Error(`${fileName} is not valid: ${schemaErrors.join("; ")}`);

	const contentErrors = verifyManifestContent(manifest, { repoRoot: options.repoRoot });
	const verified = contentErrors.length === 0;
	if (!verified && !options.force) {
		throw new Error(
			`${fileName} was not verified against this checkout (lockfile digest or component versions differ): ` +
				`${contentErrors.join("; ")}. Regenerate it with 'npm run release:manifest', or pass --force to install ` +
				"a combination you accept as unverified",
		);
	}

	const platformName = currentPlatform();
	if (!manifest.platforms.includes(platformName)) {
		throw new Error(`${manifest.product} was not verified on ${platformName} (recorded: ${manifest.platforms.join(", ")})`);
	}

	const layout = describeInstalledTree({ repoRoot: options.repoRoot });
	if (layout.missing.length > 0) {
		throw new Error(
			`the checkout has no built output: ${layout.missing.join(", ")}. Run 'npm run build' before installing`,
		);
	}
	if (layout.missingDependencies.length > 0) {
		throw new Error(
			`the checkout has no installed dependencies: ${layout.missingDependencies.join(", ")}. Run 'npm run bootstrap' ` +
				"before installing: the release carries its own node_modules, resolved from this checkout's dependencies",
		);
	}
	return { manifestFile, manifest, layout, verified };
}

function installVersion(options) {
	const { manifestFile, manifest, layout, verified } = preflight(options);
	const version = manifest.product;
	const existing = join(options.prefix, "releases", version);
	const current = readCurrentVersion(options.prefix);

	if (existsSync(existing) && !options.force) {
		// Re-running the installer for the version that is already applied is a no-op, not a
		// failure: only an intact tree whose manifest matches, and which `current` points at, counts.
		const recorded = readInstallState(options.prefix, version);
		const intact = recorded?.treeSha256 !== undefined && recorded.treeSha256 === digestTree(existing);
		const sameManifest = recorded?.manifestSha256 === sha256File(manifestFile);
		if (intact && sameManifest && current === version) {
			return { status: "unchanged", version, prefix: options.prefix, previous: current, switched: false };
		}
		return {
			status: "refused",
			version,
			prefix: options.prefix,
			previous: current,
			reason: intact
				? `releases/${version} is already installed but current points at ${current ?? "nothing"}; ` +
					"pass --force to reinstall it"
				: `releases/${version} exists with a different tree; pass --force to replace it`,
		};
	}

	const staging = stageRelease({
		prefix: options.prefix,
		version,
		repoRoot: options.repoRoot,
		layout,
		manifestPath: manifestFile,
		state: {
			kind: "pitsien-install-state",
			stateVersion: 1,
			version,
			product: manifest.product,
			manifest: basename(manifestFile),
			manifestSha256: sha256File(manifestFile),
			manifestVerified: verified,
			sourceCommit: layout.sourceCommit,
			buildTreeSha256: layout.buildTreeSha256,
			installedAt: new Date().toISOString(),
			previous: current,
			...dependencyRecord(layout.dependencies),
		},
	});

	if (options.force) rmSync(existing, { recursive: true, force: true });
	renameSync(staging, existing);
	const treeSha256 = digestTree(existing);
	recordTreeDigest(join(existing, INSTALL_STATE_FILE), treeSha256);

	let switched;
	let entryPoints;
	if (options.switch !== false) {
		switched = switchCurrent(options.prefix, version);
		mkdirSync(join(options.prefix, SHARED_DIRECTORY), { recursive: true });
		entryPoints = linkEntryPoints(options.prefix, version);
		writeState(options.prefix, {
			kind: "pitsien-stack-state",
			stateVersion: 1,
			applied: version,
			previous: switched.previous,
			manifest: basename(manifestFile),
			bin: entryPoints,
			updatedAt: new Date().toISOString(),
		});
	}

	return {
		status: "installed",
		version,
		prefix: options.prefix,
		manifest: basename(manifestFile),
		previous: switched?.previous ?? current,
		switched: switched !== undefined,
		bin: entryPoints ?? [],
		treeSha256,
		verified,
		depsBytes: layout.dependencies.bytes,
		dependencyCount: layout.dependencies.packages.length,
	};
}

function recordTreeDigest(stateFile, treeSha256) {
	const state = JSON.parse(readFileSync(stateFile, "utf8"));
	writeFileSync(stateFile, `${JSON.stringify({ ...state, treeSha256 }, null, 2)}\n`, "utf8");
}

/**
 * Entry point names of one installed release: what its `install.json` records, or — for a release
 * produced before `bin/` existed — the names this installer generates.
 */
function releaseBinNames(prefix, version) {
	const recorded = readInstallState(prefix, version)?.bin;
	if (Array.isArray(recorded) && recorded.length > 0) {
		return recorded.map((path) => basename(String(path))).sort();
	}
	return binEntries().map((entry) => entry.name).sort();
}

/**
 * Points `<prefix>/bin/<name>` at `../current/bin/<name>` for every entry point of the release.
 *
 * A link through `current` (not through `releases/<version>`) is what makes an entry point survive a
 * switch and a rollback without being rewritten, and the relative target keeps a copied or moved
 * prefix working. Each link is created under a fresh name and `rename`d over the old one, so a link is
 * never absent. Links this installer did not create (a user's own script in `bin/`) are left alone.
 */
export function linkEntryPoints(prefix, version) {
	const directory = join(prefix, PREFIX_BIN_DIRECTORY);
	mkdirSync(directory, { recursive: true });
	const names = releaseBinNames(prefix, version);
	const linked = [];
	for (const name of names) {
		const link = join(directory, name);
		const target = join("..", CURRENT_LINK, PREFIX_BIN_DIRECTORY, name);
		const staging = join(directory, `.${name}-${String(process.pid)}-${String(Date.now())}`);
		rmSync(staging, { force: true });
		symlinkSync(target, staging);
		renameSync(staging, link);
		linked.push(`${PREFIX_BIN_DIRECTORY}/${name}`);
	}
	for (const entry of readdirSync(directory, { withFileTypes: true })) {
		if (!entry.isSymbolicLink() || linked.includes(`${PREFIX_BIN_DIRECTORY}/${entry.name}`)) continue;
		const target = readlinkSync(join(directory, entry.name));
		if (target.startsWith(join("..", CURRENT_LINK, PREFIX_BIN_DIRECTORY))) {
			rmSync(join(directory, entry.name), { force: true });
		}
	}
	return linked.sort();
}

/* --------------------------------------------------------------------------------------------- */
/* Rollback and prune                                                                             */
/* --------------------------------------------------------------------------------------------- */

/**
 * The version `current` was switched from. The recorded `previous` is used only when that release
 * directory still exists; otherwise the newest remaining release is the fallback, so a rollback can
 * never switch to a directory that is gone.
 */
function resolveRollbackTarget(prefix) {
	const current = readCurrentVersion(prefix);
	const recorded = readState(prefix)?.previous;
	const available = listVersions(prefix).filter((version) => version !== current);
	if (typeof recorded === "string" && recorded !== current && available.includes(recorded)) {
		return { target: recorded, source: "state" };
	}
	if (available.length > 0) return { target: available[available.length - 1], source: "releases" };
	return { target: undefined, source: "none" };
}

function rollback(options) {
	const current = readCurrentVersion(options.prefix);
	if (current === undefined) {
		return { status: "refused", reason: `${options.prefix} has no current version to roll back from`, prefix: options.prefix };
	}
	const { target, source } = resolveRollbackTarget(options.prefix);
	if (target === undefined) {
		return {
			status: "refused",
			reason: `no previous version to roll back to (current ${current}); an upgrade must keep at least one older release`,
			prefix: options.prefix,
			previous: current,
		};
	}
	switchCurrent(options.prefix, target);
	const entryPoints = linkEntryPoints(options.prefix, target);
	writeState(options.prefix, {
		kind: "pitsien-stack-state",
		stateVersion: 1,
		applied: target,
		previous: current,
		bin: entryPoints,
		rollbackSource: source,
		updatedAt: new Date().toISOString(),
	});
	return { status: "rolled-back", version: target, previous: current, source, prefix: options.prefix, bin: entryPoints };
}

/**
 * Deletes old versions. `current` is always kept, and at least one other version is kept, so
 * `--prune` can never remove the only rollback target. With two installed versions `--prune --keep 2`
 * is a no-op by design: deleting the previous version during an upgrade is what the design forbids.
 */
function prune(options) {
	const versions = listVersions(options.prefix);
	const current = readCurrentVersion(options.prefix);
	const keep = new Set(current === undefined ? [] : [current]);
	const older = versions.filter((version) => version !== current);
	while (keep.size < Math.max(2, options.keep)) {
		const next = older.pop();
		if (next === undefined) break;
		keep.add(next);
	}
	const removed = versions.filter((version) => !keep.has(version));
	for (const version of removed) rmSync(join(options.prefix, "releases", version), { recursive: true, force: true });
	return {
		status: "pruned",
		prefix: options.prefix,
		removed,
		kept: versions.filter((version) => keep.has(version)),
		current,
	};
}

/* --------------------------------------------------------------------------------------------- */
/* CLI                                                                                            */
/* --------------------------------------------------------------------------------------------- */

/** Summary of an install root; the shape `pitsien doctor` consumes. Read-only. */
export function inspectPrefix(prefix) {
	return { prefix, versions: listVersions(prefix), current: readCurrentVersion(prefix), state: readState(prefix) };
}

const SUCCESSFUL = new Set(["installed", "rolled-back", "pruned", "unchanged"]);

function describeOutcome(outcome) {
	if (outcome.status === "unchanged") {
		return `${outcome.version} is already installed at ${join(outcome.prefix, "releases", outcome.version)}`;
	}
	if (outcome.status === "installed") {
		const switchNote =
			outcome.switched === true
				? `; current -> releases/${outcome.version}${outcome.previous ? ` (was ${outcome.previous})` : ""}`
				: "; current unchanged (--no-switch)";
		const binNote = outcome.bin?.length > 0 ? `; ${join(outcome.prefix, "bin", "pi")} runs it` : "";
		return `installed ${outcome.version} into ${join(outcome.prefix, "releases", outcome.version)}${switchNote}${binNote}`;
	}
	if (outcome.status === "rolled-back") {
		return (
			`rolled back ${outcome.previous} -> ${outcome.version} (current -> releases/${outcome.version}; ` +
			`${join(outcome.prefix, "bin", "pi")} follows)\n` +
			`re-apply with: node scripts/release/install.mjs --prefix ${outcome.prefix}`
		);
	}
	if (outcome.status === "pruned") {
		const removed = outcome.removed.length > 0 ? `: ${outcome.removed.join(", ")}` : " (nothing to delete)";
		return `pruned ${String(outcome.removed.length)} version(s)${removed}; kept ${outcome.kept.join(", ") || "none"}`;
	}
	return `refused: ${outcome.reason}`;
}

/** Runs the requested action and returns the process exit code. Exported for the tests. */
export function run(argv, env = process.env) {
	const options = readOptions(argv, env);
	if (options.help) {
		printHelp();
		return 0;
	}
	let outcome;
	try {
		if (options.rollback) outcome = rollback(options);
		else if (options.prune) outcome = prune(options);
		else outcome = installVersion(options);
	} catch (error) {
		if (options.json) {
			process.stdout.write(
				`${JSON.stringify(
					{
						kind: "pitsien-release-install-report",
						reportVersion: 1,
						ok: false,
						error: { kind: "refused", message: String(error?.message ?? error) },
					},
					null,
					2,
				)}\n`,
			);
		} else {
			console.error(`refused: ${String(error?.message ?? error)}`);
		}
		return 1;
	}

	const ok = SUCCESSFUL.has(outcome.status);
	if (options.json) {
		process.stdout.write(
			`${JSON.stringify({ kind: "pitsien-release-install-report", reportVersion: 1, ok, ...outcome }, null, 2)}\n`,
		);
	} else {
		const text = describeOutcome(outcome);
		if (ok) console.log(text);
		else console.error(text);
	}
	return ok ? 0 : 1;
}

function main() {
	try {
		return run(process.argv.slice(2));
	} catch (error) {
		const usage = error instanceof UsageError;
		if (process.argv.includes("--json")) {
			process.stdout.write(
				`${JSON.stringify(
					{
						kind: "pitsien-release-install-report",
						reportVersion: 1,
						ok: false,
						exitCode: 2,
						error: { kind: usage ? "usage" : "internal", message: String(error?.message ?? error) },
					},
					null,
					2,
				)}\n`,
			);
		} else {
			console.error(`${usage ? "usage error" : "error"}: ${String(error?.message ?? error)}`);
		}
		return 2;
	}
}

if (process.argv[1] !== undefined && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
	process.exitCode = main();
}