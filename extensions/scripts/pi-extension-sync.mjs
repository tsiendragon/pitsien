#!/usr/bin/env node

/**
 * Command line front end for the configuration-sync service.
 *
 * This file owns two things and nothing else: turning `argv` into a service request, and printing the
 * result. Every write goes through `config-sync/service.mjs`, so the CLI shares the cross-process lock,
 * the fingerprint conflict check, the backup and the atomic rename with the Dashboard — a second writer
 * here would be a second set of those rules, which is exactly the bug the service exists to prevent.
 *
 * The planner (`buildSyncPlan`) stays exported from this module because it is the pure, synchronous part:
 * tests and `scripts/doctor` build a plan without touching the lock or the disk. `applySyncPlan` is kept
 * for the planner's own tests; the CLI does not use it.
 */

import {
	copyFileSync,
	existsSync,
	mkdirSync,
	readFileSync,
	readdirSync,
	renameSync,
	writeFileSync,
} from "node:fs";
import { homedir } from "node:os";
import { basename, dirname, isAbsolute, join, relative, resolve, sep } from "node:path";
import { fileURLToPath } from "node:url";

import { describeError } from "./config-sync/errors.mjs";
import { planConfigSync, readConfigState, summarizePlan, syncConfig } from "./config-sync/service.mjs";

const SCRIPT_PATH = fileURLToPath(import.meta.url);
const DEFAULT_REPO_ROOT = resolve(dirname(SCRIPT_PATH), "..");
const EXTENSION_FILE = /\.(?:[cm]?[jt]s)$/;
const PACKAGE_ID = /^[a-z][a-z0-9-]*$/;

/** Raised for arguments the CLI itself rejects; exits 2, never 1 (see `run`). */
class UsageError extends Error {}

function readJson(path) {
	return JSON.parse(readFileSync(path, "utf8"));
}

function packageSource(entry) {
	if (typeof entry === "string") return entry;
	if (entry && typeof entry === "object" && typeof entry.source === "string") return entry.source;
	throw new Error(`Invalid package entry: ${JSON.stringify(entry)}`);
}

function npmName(source) {
	const spec = source.slice(4);
	if (spec.startsWith("@")) {
		const versionAt = spec.indexOf("@", spec.indexOf("/") + 1);
		return versionAt === -1 ? spec : spec.slice(0, versionAt);
	}
	const versionAt = spec.lastIndexOf("@");
	return versionAt <= 0 ? spec : spec.slice(0, versionAt);
}

function stripRef(path) {
	const refAt = path.lastIndexOf("@");
	return refAt > path.lastIndexOf("/") ? path.slice(0, refAt) : path;
}

function gitParts(source) {
	let raw = source.startsWith("git:") ? source.slice(4) : source;
	let host;
	let path;
	const scp = raw.match(/^[^@]+@([^:]+):(.+)$/);
	if (scp) {
		host = scp[1];
		path = scp[2];
	} else if (/^[a-z]+:\/\//i.test(raw)) {
		const parsed = new URL(raw);
		host = parsed.hostname;
		path = parsed.pathname.replace(/^\//, "");
	} else {
		const slash = raw.indexOf("/");
		if (slash <= 0) throw new Error(`Invalid git source: ${source}`);
		host = raw.slice(0, slash);
		path = raw.slice(slash + 1);
	}
	path = stripRef(path).replace(/\.git$/, "");
	if (!host || !path || path.includes("..")) throw new Error(`Invalid git source: ${source}`);
	return { host, path };
}

function packageIdentity(source, baseDir) {
	if (source.startsWith("npm:")) return `npm:${npmName(source)}`;
	if (/^(?:git:|https?:|ssh:|git:\/\/)/.test(source)) {
		const { host, path } = gitParts(source);
		return `git:${host}/${path}`;
	}
	return `local:${resolve(baseDir, source)}`;
}

/**
 * The directory name of a *local* package source, or `null` for npm/git sources.
 *
 * This is the second matching key: a managed install that moved from one checkout to another (the
 * migration off a legacy repository checkout onto the release tree) keeps its directory name,
 * which is the declaration's package id. Matching on that reports the move as an update instead of a
 * removal plus an addition, so the plan says "this entry now points at the release" rather than
 * "delete everything and add everything".
 */
function localDirectoryName(identity) {
	return identity.startsWith("local:") ? basename(identity.slice("local:".length)) : null;
}

/** Does `absolute` sit at `<...>/<packageId>/<relPath>`? The relocation test for load-order entries. */
function relocatesTo(absolute, entry) {
	if (typeof entry.packageId !== "string" || typeof entry.path !== "string") return false;
	return absolute.replaceAll("\\", "/").endsWith(`/${entry.packageId}/${entry.path.replaceAll("\\", "/")}`);
}

function packageInstallRoot(source, agentDir) {
	if (source.startsWith("npm:")) return join(agentDir, "npm", "node_modules", npmName(source));
	if (/^(?:git:|https?:|ssh:|git:\/\/)/.test(source)) {
		const { host, path } = gitParts(source);
		return join(agentDir, "git", host, path);
	}
	return resolve(agentDir, source);
}

function firstExisting(candidates, label) {
	const found = candidates.filter(Boolean).find((candidate) => existsSync(candidate));
	if (!found) throw new Error(`Cannot resolve ${label}`);
	return resolve(found);
}

function createContext({ repoRoot, agentDir, env }) {
	const piTsienRoot = firstExisting(
		[env.PI_TSIEN_EXTENSION_ROOT, repoRoot],
		"${PI_TSIEN_EXTENSION_ROOT}; set PI_TSIEN_EXTENSION_ROOT",
	);
	let marketplaceRoot;
	return {
		piTsienRoot,
		get marketplaceRoot() {
			marketplaceRoot ??= firstExisting(
				[env.PI_MARKETPLACE_ROOT, resolve(piTsienRoot, "..", "pi-marketplace")],
				"${PI_MARKETPLACE_ROOT}; set PI_MARKETPLACE_ROOT or clone pi-marketplace beside pi-tsien-extension",
			);
			return marketplaceRoot;
		},
		agentDir,
		home: env.HOME ? resolve(env.HOME) : homedir(),
	};
}

function expandString(value, context) {
	const expanded = value
		.replaceAll("${PI_TSIEN_EXTENSION_ROOT}", context.piTsienRoot)
		.replaceAll("${PI_AGENT_DIR}", context.agentDir)
		.replaceAll("${HOME}", context.home);
	if (!expanded.includes("${PI_MARKETPLACE_ROOT}")) return expanded;
	return expanded.replaceAll("${PI_MARKETPLACE_ROOT}", context.marketplaceRoot);
}

function normalizePackages(entries, context, agentDir) {
	const seenIds = new Set();
	const seenSources = new Set();
	return entries.map((entry) => {
		if (!entry || typeof entry !== "object" || typeof entry.id !== "string" || typeof entry.source !== "string") {
			throw new Error(`Invalid package declaration: ${JSON.stringify(entry)}`);
		}
		if (!PACKAGE_ID.test(entry.id)) throw new Error(`Invalid package id: ${entry.id}`);
		if (seenIds.has(entry.id)) throw new Error(`Duplicate package id: ${entry.id}`);
		seenIds.add(entry.id);
		const source = expandString(entry.source, context);
		const identity = packageIdentity(source, agentDir);
		if (seenSources.has(identity)) throw new Error(`Duplicate package source: ${source}`);
		seenSources.add(identity);
		if (isAbsolute(source) && !existsSync(source)) throw new Error(`Local package does not exist: ${source}`);
		return { id: entry.id, source, root: packageInstallRoot(source, agentDir) };
	});
}

function normalizeLoadOrder(entries, packages, context) {
	const packageById = new Map(packages.map((entry) => [entry.id, entry]));
	const seen = new Set();
	return entries.map((entry, index) => {
		if (!entry || typeof entry !== "object" || typeof entry.path !== "string") {
			throw new Error(`Invalid loadOrder entry at index ${index}`);
		}
		let absolute;
		let label;
		if (entry.package !== undefined) {
			if (typeof entry.package !== "string" || !packageById.has(entry.package)) {
				throw new Error(`Unknown package in loadOrder: ${String(entry.package)}`);
			}
			if (isAbsolute(entry.path) || entry.path.split(/[\\/]/).includes("..")) {
				throw new Error(`Package extension path must stay inside its package: ${entry.path}`);
			}
			const pkg = packageById.get(entry.package);
			absolute = resolve(pkg.root, entry.path);
			if (relative(pkg.root, absolute).startsWith(`..${sep}`)) {
				throw new Error(`Package extension escapes its package: ${entry.path}`);
			}
			label = `${entry.package}:${entry.path}`;
			if (existsSync(pkg.root) && !existsSync(absolute)) throw new Error(`Extension does not exist: ${label}`);
		} else {
			const expanded = expandString(entry.path, context);
			if (!isAbsolute(expanded)) throw new Error(`Direct extension must resolve to an absolute path: ${entry.path}`);
			absolute = resolve(expanded);
			label = absolute;
			if (!existsSync(absolute)) throw new Error(`Direct extension does not exist: ${absolute}`);
		}
		if (!EXTENSION_FILE.test(absolute)) throw new Error(`Unsupported extension file: ${label}`);
		if (seen.has(absolute)) throw new Error(`Duplicate extension in loadOrder: ${label}`);
		seen.add(absolute);
		return { absolute, label, packageId: entry.package, path: entry.path };
	});
}

function sameEntry(left, right) {
	return JSON.stringify(left) === JSON.stringify(right);
}

function timestamp(date = new Date()) {
	return date.toISOString().replace(/[:.]/g, "-");
}

/**
 * Pure plan builder: reads the declaration and `settings.json`, writes nothing, takes no lock.
 *
 * Matching is two-staged. First by package identity (npm name, git host/path, absolute local path), which
 * is what makes a changed `autoload` flag show up as an update. Then — only for entries that found no
 * identity match — by the declared package id against the local directory name, and by
 * `<packageId>/<relPath>` for load-order entries. The second stage is what turns a checkout move into
 * `package ~ managed install: <old> -> <new>` instead of a full delete/re-add.
 */
export function buildSyncPlan({
	configPath,
	agentDir = join(homedir(), ".pi", "agent"),
	repoRoot = DEFAULT_REPO_ROOT,
	env = process.env,
} = {}) {
	const absoluteAgentDir = resolve(agentDir);
	const absoluteRepoRoot = resolve(repoRoot);
	const absoluteConfigPath = resolve(configPath ?? join(absoluteAgentDir, "extensions.config.json"));
	const config = readJson(absoluteConfigPath);
	if (config.version !== 1) throw new Error(`Unsupported config version: ${String(config.version)}`);
	if (!Array.isArray(config.packages) || !Array.isArray(config.loadOrder)) {
		throw new Error("Config must contain ordered packages and loadOrder arrays");
	}
	if (
		config.prune?.packages !== true ||
		config.prune?.extensions !== true ||
		config.prune?.autoDiscoveredExtensions !== "quarantine"
	) {
		throw new Error("Strict management requires package/extension pruning and auto-extension quarantine");
	}

	const context = createContext({ repoRoot: absoluteRepoRoot, agentDir: absoluteAgentDir, env });
	const packages = normalizePackages(config.packages, context, absoluteAgentDir);
	const orderedExtensions = normalizeLoadOrder(config.loadOrder, packages, context);
	const desiredPackages = packages.map(({ source }) => ({ source, autoload: false }));
	const desiredExtensions = orderedExtensions.map(({ absolute }) => absolute);

	const settingsPath = join(absoluteAgentDir, "settings.json");
	const settings = existsSync(settingsPath) ? readJson(settingsPath) : {};
	const currentPackages = Array.isArray(settings.packages) ? settings.packages : [];
	const currentExtensions = Array.isArray(settings.extensions) ? settings.extensions : [];
	const currentByIdentity = new Map(
		currentPackages.map((entry) => [packageIdentity(packageSource(entry), absoluteAgentDir), entry]),
	);
	const desiredByIdentity = new Map(
		desiredPackages.map((entry) => [packageIdentity(entry.source, absoluteAgentDir), entry]),
	);
	const idByIdentity = new Map(packages.map(({ id, source }) => [packageIdentity(source, absoluteAgentDir), id]));

	const packageAdds = [];
	const packageUpdates = [];
	const claimedCurrent = new Set();
	for (const [identity, entry] of desiredByIdentity) {
		const current = currentByIdentity.has(identity) ? currentByIdentity.get(identity) : undefined;
		if (current !== undefined) {
			claimedCurrent.add(identity);
			if (!sameEntry(current, entry)) packageUpdates.push({ from: current, to: entry });
			continue;
		}
		const id = idByIdentity.get(identity);
		const relocated = id === undefined
			? undefined
			: [...currentByIdentity.keys()].find(
				(candidate) => !claimedCurrent.has(candidate) && localDirectoryName(candidate) === id,
			);
		if (relocated !== undefined) {
			claimedCurrent.add(relocated);
			packageUpdates.push({ from: currentByIdentity.get(relocated), to: entry });
			continue;
		}
		packageAdds.push(entry);
	}
	const packageRemovals = [];
	for (const [identity, entry] of currentByIdentity) {
		if (!claimedCurrent.has(identity)) packageRemovals.push(entry);
	}

	// Pi supports `-path` (disabled), `+path` (force enabled) and `!path` (excluded) override entries.
	// They are user intent written by Pi's own /config UI or the dashboard, so strict pruning must
	// keep them verbatim instead of treating them as unknown paths and dropping them.
	const isOverrideEntry = (entry) => typeof entry === "string" && /^[!+-]/.test(entry);

	// An override can name a path that moved with the checkout (`-/old/packages/x/src/index.ts`). Pi
	// treats it as "this exact path is off", so leaving it pointed at the old tree would silently
	// re-enable the extension in the new one. The sign is kept and only the path is rewritten.
	const relocatedOverride = (absolute) =>
		orderedExtensions.find((candidate) => candidate.absolute !== absolute && relocatesTo(absolute, candidate));
	const overrideMoves = [];
	const preservedOverrides = currentExtensions.filter(isOverrideEntry).map((entry) => {
		const absolute = resolve(absoluteAgentDir, entry.slice(1));
		if (desiredExtensions.includes(absolute)) return entry;
		const relocated = relocatedOverride(absolute);
		if (relocated === undefined) return entry;
		const moved = `${entry[0]}${relocated.absolute}`;
		overrideMoves.push({ from: entry, to: moved });
		return moved;
	});
	const disabledByOverride = new Set(
		preservedOverrides
			.filter((entry) => entry.startsWith("-") || entry.startsWith("!"))
			.map((entry) => resolve(absoluteAgentDir, entry.slice(1))),
	);
	const managedCurrentExtensions = currentExtensions.filter((entry) => !isOverrideEntry(entry));
	const effectiveExtensions = desiredExtensions.filter((entry) => !disabledByOverride.has(entry));
	const normalizedCurrentExtensions = managedCurrentExtensions.map((entry) => resolve(absoluteAgentDir, entry));
	const effectiveSet = new Set(effectiveExtensions);

	const claimedDesired = new Set();
	const extensionMoves = [];
	const extensionRemovals = [];
	for (const [index, entry] of managedCurrentExtensions.entries()) {
		const absolute = normalizedCurrentExtensions[index];
		if (effectiveSet.has(absolute)) {
			claimedDesired.add(absolute);
			continue;
		}
		const relocated = orderedExtensions.find(
			(candidate) => effectiveSet.has(candidate.absolute) && !claimedDesired.has(candidate.absolute) && relocatesTo(absolute, candidate),
		);
		if (relocated !== undefined) {
			claimedDesired.add(relocated.absolute);
			extensionMoves.push({ from: absolute, to: relocated.absolute, label: relocated.label });
			continue;
		}
		if (disabledByOverride.has(absolute)) continue;
		extensionRemovals.push(entry);
	}
	const extensionAdds = orderedExtensions.filter(
		(entry) => effectiveSet.has(entry.absolute) && !claimedDesired.has(entry.absolute),
	);
	const packageOrderChanged = !sameEntry(currentPackages, desiredPackages);
	const loadOrderChanged = !sameEntry(normalizedCurrentExtensions, effectiveExtensions);

	const autoExtensionsDir = join(absoluteAgentDir, "extensions");
	const autoExtensionKeep = new Set(
		(Array.isArray(config.prune?.autoExtensionKeep) ? config.prune.autoExtensionKeep : [])
			.filter((name) => typeof name === "string"),
	);
	const autoExtensionRemovals = existsSync(autoExtensionsDir)
		? readdirSync(autoExtensionsDir, { withFileTypes: true })
			.filter((entry) => entry.isFile() && /\.(?:[cm]?[jt]s)(?:\.disabled)?$/.test(entry.name))
			.map((entry) => ({ name: entry.name, path: join(autoExtensionsDir, entry.name) }))
			.filter((entry) => !effectiveSet.has(resolve(entry.path)))
			.filter((entry) => !autoExtensionKeep.has(entry.name))
			.sort((left, right) => left.name.localeCompare(right.name))
		: [];

	return {
		configPath: absoluteConfigPath,
		agentDir: absoluteAgentDir,
		settingsPath,
		settings,
		desiredPackages,
		desiredExtensions: effectiveExtensions,
		preservedOverrides,
		orderedExtensions,
		packageAdds,
		packageUpdates,
		packageRemovals,
		extensionAdds,
		extensionRemovals,
		extensionMoves,
		overrideMoves,
		packageOrderChanged,
		loadOrderChanged,
		autoExtensionRemovals,
		changed: packageOrderChanged || loadOrderChanged || autoExtensionRemovals.length > 0,
	};
}

function atomicWriteJson(path, value) {
	mkdirSync(dirname(path), { recursive: true });
	const temporary = `${path}.tmp-${process.pid}`;
	writeFileSync(temporary, `${JSON.stringify(value, null, 2)}\n`, "utf8");
	renameSync(temporary, path);
}

/**
 * Write a plan built by {@link buildSyncPlan} without the lock.
 *
 * Kept for the planner's own tests and for callers that already hold the lock; the CLI and the
 * Dashboard go through `config-sync/service.mjs`, which is why this function has no conflict check,
 * no quarantine of foreign temp files and no fingerprint.
 */
export function applySyncPlan(plan, { now = new Date() } = {}) {
	if (!plan.changed) return { changed: false };
	const stamp = timestamp(now);
	const backupDir = join(plan.agentDir, "extension-sync-backups", stamp);
	const quarantineDir = join(plan.agentDir, "extension-quarantine", stamp);
	mkdirSync(backupDir, { recursive: true });
	if (existsSync(plan.settingsPath)) copyFileSync(plan.settingsPath, join(backupDir, "settings.json"));
	atomicWriteJson(plan.settingsPath, {
		...plan.settings,
		packages: plan.desiredPackages,
		extensions: [...plan.desiredExtensions, ...(plan.preservedOverrides ?? [])],
	});
	if (plan.autoExtensionRemovals.length > 0) {
		mkdirSync(quarantineDir, { recursive: true });
		for (const removal of plan.autoExtensionRemovals) renameSync(removal.path, join(quarantineDir, removal.name));
	}
	return {
		changed: true,
		backupDir,
		quarantineDir: plan.autoExtensionRemovals.length ? quarantineDir : undefined,
	};
}

function sourceOf(entry) {
	return entry !== null && typeof entry === "object" && typeof entry.source === "string" ? entry.source : packageSource(entry);
}

/**
 * Human-readable plan.
 *
 * Deliberately explicit about the two ways an entry can leave `settings.json`: entries the declaration
 * does not mention are *kept* unless `--prune-unmanaged` was passed, and auto-discovered files the
 * declaration excludes are quarantined — never deleted. A dry run that hid that distinction is how a
 * Dashboard-installed extension would disappear without anyone asking for it.
 */
export function formatSyncPlan(plan, { pruneUnmanaged = false } = {}) {
	const lines = [
		plan.changed ? "Pi extension sync changes:" : "Pi extensions already match the ordered user config.",
	];
	const addCount = plan.packageAdds?.length ?? 0;
	const updateCount = plan.packageUpdates?.length ?? 0;
	const moveCount = (plan.extensionMoves?.length ?? 0) + (plan.overrideMoves?.length ?? 0);
	if (addCount + updateCount + moveCount > 0) {
		lines.push(
			`  summary: ${String(updateCount)} package update(s), ${String(addCount)} package add(s), ${String(moveCount)} extension path rewrite(s)`,
		);
	}
	for (const entry of plan.packageAdds ?? []) lines.push(`  package + ${sourceOf(entry)}`);
	for (const update of plan.packageUpdates ?? []) {
		lines.push(`  package ~ managed install: ${sourceOf(update.from)} -> ${sourceOf(update.to)}`);
	}
	for (const entry of plan.prunedPackages ?? []) lines.push(`  package - ${sourceOf(entry)} (undeclared, pruned)`);
	if (plan.packageOrderChanged !== false && (plan.desiredPackages?.length ?? 0) > 0) {
		lines.push("  package install order:");
		plan.desiredPackages.forEach((entry, index) => lines.push(`    ${String(index + 1)}. ${sourceOf(entry)}`));
	}
	for (const move of plan.extensionMoves ?? []) lines.push(`  extension ~ relocated: ${move.from} -> ${move.to}`);
	for (const move of plan.overrideMoves ?? []) lines.push(`  extension override relocated: ${move.from} -> ${move.to}`);
	for (const entry of plan.extensionAdds ?? []) lines.push(`  extension + ${entry.label ?? String(entry)}`);
	for (const entry of plan.prunedExtensions ?? []) lines.push(`  extension - ${String(entry)} (undeclared, pruned)`);
	for (const entry of plan.preservedOverrides ?? []) lines.push(`  extension override kept: ${entry}`);
	if (plan.loadOrderChanged !== false && (plan.orderedExtensions?.length ?? 0) > 0) {
		lines.push("  extension load order:");
		plan.orderedExtensions.forEach((entry, index) => lines.push(`    ${String(index + 1)}. ${entry.label ?? String(entry)}`));
	}
	for (const removal of plan.autoExtensionRemovals ?? []) {
		const name = typeof removal === "string" ? removal : removal.name;
		lines.push(`  auto extension - ${name} -> quarantine`);
	}
	for (const entry of plan.unmanagedPackages ?? []) lines.push(`  package ~ kept (undeclared): ${sourceOf(entry)}`);
	for (const entry of plan.unmanagedExtensions ?? []) lines.push(`  extension ~ kept (undeclared): ${String(entry)}`);
	const kept = (plan.unmanagedPackages?.length ?? 0) + (plan.unmanagedExtensions?.length ?? 0);
	if (kept > 0) {
		lines.push(
			pruneUnmanaged
				? "  (--prune-unmanaged was given: nothing undeclared stays)"
				: "  undeclared entries above are kept; pass --prune-unmanaged to remove them",
		);
	}
	return lines.join("\n");
}

/** Backwards-compatible name: the Dashboard and `scripts/doctor` import this one. */
export const formatConfigPlan = formatSyncPlan;

/** Everything that changed, as counts, for `--json` consumers that do not render text. */
function changesOf(plan) {
	return {
		packageAdds: plan.packageAdds?.length ?? 0,
		packageUpdates: plan.packageUpdates?.length ?? 0,
		packageRemovals: plan.packageRemovals?.length ?? plan.prunedPackages?.length ?? 0,
		extensionAdds: plan.extensionAdds?.length ?? 0,
		extensionMoves: plan.extensionMoves?.length ?? 0,
		extensionRemovals: plan.extensionRemovals?.length ?? plan.prunedExtensions?.length ?? 0,
		overrideMoves: plan.overrideMoves?.length ?? 0,
		unmanagedPackages: plan.unmanagedPackages?.length ?? 0,
		unmanagedExtensions: plan.unmanagedExtensions?.length ?? 0,
		autoExtensionRemovals: plan.autoExtensionRemovals?.length ?? 0,
	};
}

function takeValue(argv, index, flag) {
	const value = argv[index];
	if (value === undefined || value.startsWith("--")) throw new UsageError(`${flag} needs a value`);
	return value;
}

function parseArgs(argv) {
	const options = {
		apply: false,
		dryRun: false,
		json: false,
		help: false,
		pruneUnmanaged: false,
		configPath: undefined,
		agentDir: join(homedir(), ".pi", "agent"),
		repoRoot: undefined,
		expectSettingsFingerprint: undefined,
		expectConfigFingerprint: undefined,
	};
	for (let index = 0; index < argv.length; index += 1) {
		const arg = argv[index];
		if (arg === "--apply") options.apply = true;
		else if (arg === "--dry-run") options.dryRun = true;
		else if (arg === "--json") options.json = true;
		else if (arg === "--prune-unmanaged") options.pruneUnmanaged = true;
		else if (arg === "--config") options.configPath = takeValue(argv, ++index, "--config");
		else if (arg === "--agent-dir") options.agentDir = takeValue(argv, ++index, "--agent-dir");
		else if (arg === "--repo-root") options.repoRoot = takeValue(argv, ++index, "--repo-root");
		else if (arg === "--expect-fingerprint") {
			options.expectSettingsFingerprint = takeValue(argv, ++index, "--expect-fingerprint");
		}
		else if (arg === "--expect-config-fingerprint") {
			options.expectConfigFingerprint = takeValue(argv, ++index, "--expect-config-fingerprint");
		} else if (arg === "--help" || arg === "-h") options.help = true;
		else throw new UsageError(`unknown argument: ${arg}`);
	}
	if (options.apply && options.dryRun) throw new UsageError("--apply and --dry-run contradict each other; pick one");
	options.configPath = resolve(options.configPath ?? join(options.agentDir, "extensions.config.json"));
	options.agentDir = resolve(options.agentDir);
	return options;
}

function printHelp() {
	console.log(
		`Usage: node scripts/pi-extension-sync.mjs [options]\n\n` +
			"Without --apply this only prints the plan and writes nothing (same as --dry-run).\n\n" +
			"Options:\n" +
			"  --apply                Apply the ordered install/load config\n" +
			"  --dry-run              Plan only; never write (the default)\n" +
			"  --prune-unmanaged      Also remove settings.json entries the declaration does not\n" +
			"                         list (package/extension a Dashboard install added). Off by\n" +
			"                         default: undeclared entries are reported and kept.\n" +
			"  --json                 Machine-readable result on stdout\n" +
			"  --config <path>        Config path (default: <agent dir>/extensions.config.json)\n" +
			"  --agent-dir <path>     Pi agent directory (default: ~/.pi/agent)\n" +
			"  --repo-root <path>     Extension root ${'${PI_TSIEN_EXTENSION_ROOT}'} resolves against\n" +
			"                         (default: this checkout, or $PI_TSIEN_EXTENSION_ROOT)\n" +
			"  --expect-fingerprint <sha256>\n" +
			"                         Fail with 'conflict' unless settings.json still has this\n" +
			"                         fingerprint (see --json output, or `sha256sum`)\n" +
			"  --expect-config-fingerprint <sha256>\n" +
			"                         Same for extensions.config.json\n" +
			"  -h, --help             Show this help\n\n" +
			"Exit codes: 0 applied or nothing to do, 1 conflict/locked/other failure (JSON on stderr,\n" +
			"or on stdout with --json), 2 usage error.\n\n" +
			"Every write takes <agent dir>/config-sync.lock, re-checks the file fingerprint before\n" +
			"renaming, and leaves a backup in <agent dir>/backups/.",
	);
}

/**
 * Repository root the declaration's `${PI_TSIEN_EXTENSION_ROOT}` resolves against.
 *
 * `PI_TSIEN_EXTENSION_ROOT` wins when set, so a sync can run from an installed copy; otherwise this
 * script's own checkout is used, which is what the previous synchronous CLI did.
 */
function resolveRepoRoot(env) {
	return env.PI_TSIEN_EXTENSION_ROOT ? resolve(env.PI_TSIEN_EXTENSION_ROOT) : DEFAULT_REPO_ROOT;
}

/**
 * The `--expect-fingerprint` check the service performs, filled in for the file the caller did not name.
 *
 * The unnamed half is read outside the lock on purpose: it is a passthrough, and a file that changes
 * between that read and the lock produces a `conflict` — the safe direction.
 */
async function expectedFingerprints(options, target) {
	if (options.expectSettingsFingerprint === undefined && options.expectConfigFingerprint === undefined) return undefined;
	const state = await readConfigState({ agentDir: target.agentDir, configPath: target.configPath });
	return {
		settings: options.expectSettingsFingerprint ?? state.fingerprints.settings,
		extensionConfig: options.expectConfigFingerprint ?? state.fingerprints.extensionConfig,
	};
}

/** Dry run: plan only. Returns the exit code (0 even when the plan has changes — nothing failed). */
function dryRun(options, target) {
	const plan = planConfigSync({ ...target, pruneUnmanaged: options.pruneUnmanaged });
	if (options.json) {
		process.stdout.write(
			`${JSON.stringify(
				{
					mode: "dry-run",
					changed: plan.changed,
					pruneUnmanaged: options.pruneUnmanaged,
					agentDir: target.agentDir,
					configPath: target.configPath,
					settingsPath: plan.settingsPath,
					changes: changesOf(plan),
					plan: summarizePlan(plan),
				},
				null,
				2,
			)}\n`,
		);
		return 0;
	}
	console.log(formatSyncPlan(plan, { pruneUnmanaged: options.pruneUnmanaged }));
	console.log(plan.changed ? "Dry-run only. Re-run with --apply to reconcile." : "Nothing to do.");
	return 0;
}

async function applyRun(options, target) {
	const expected = await expectedFingerprints(options, target);
	const result = await syncConfig({ ...target, pruneUnmanaged: options.pruneUnmanaged, expectedFingerprint: expected });
	if (options.json) {
		process.stdout.write(
			`${JSON.stringify(
				{
					mode: "apply",
					...result,
					changes: changesOf(result.plan),
				},
				null,
				2,
			)}\n`,
		);
		return 0;
	}
	console.log(formatSyncPlan(result.plan, { pruneUnmanaged: options.pruneUnmanaged }));
	if (!result.changed) {
		console.log("Nothing to do.");
		return 0;
	}
	console.log(`\nApplied. Backup: ${result.backup?.settingsPath ?? "(none)"}`);
	if (result.backup?.configPath) console.log(`Declaration backup: ${result.backup.configPath}`);
	if (result.quarantine) console.log(`Quarantine: ${result.quarantine.directory}`);
	console.log("Reload or restart Pi to use the ordered extension set.");
	return 0;
}

function targetOf(options) {
	return {
		agentDir: options.agentDir,
		configPath: options.configPath,
		repoRoot: resolve(options.repoRoot ?? resolveRepoRoot(process.env)),
		env: process.env,
	};
}

/**
 * Run the CLI and return its exit code.
 *
 * `0` means applied *or* nothing to do: a sync with no changes is a success, and a script that had to
 * distinguish them reads `changed` from `--json`. `1` is any failure the service or the planner reported
 * (`conflict`, `locked`, invalid files, io), `2` is the caller's own mistake in `argv`.
 */
async function run(argv) {
	let options;
	try {
		options = parseArgs(argv);
	} catch (error) {
		if (error instanceof UsageError) {
			process.stderr.write(`usage error: ${error.message}\nTry --help.\n`);
			return 2;
		}
		throw error;
	}
	if (options.help) {
		printHelp();
		return 0;
	}
	try {
		return options.apply ? await applyRun(options, targetOf(options)) : dryRun(options, targetOf(options));
	} catch (error) {
		const described = describeError(error);
		const body = JSON.stringify({ ok: false, mode: options.apply ? "apply" : "dry-run", ...described }, null, 2);
		if (options.json) {
			process.stdout.write(`${body}\n`);
		} else {
			process.stderr.write(`${body}\n`);
			if (described.code === "conflict") process.stderr.write("Re-read the current state and retry.\n");
			if (described.code === "locked") {
				process.stderr.write("Another writer holds the config-sync lock; try again when it is done.\n");
			}
		}
		return 1;
	}
}

if (process.argv[1] && resolve(process.argv[1]) === SCRIPT_PATH) {
	process.exitCode = await run(process.argv.slice(2));
}

export { run };