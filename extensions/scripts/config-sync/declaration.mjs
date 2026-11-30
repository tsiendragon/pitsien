/**
 * Reads the declaration and the current `settings.json`, and derives what a sync would change.
 *
 * The declaration (`extensions.config.json`) is the source of truth for the *managed* packages and the
 * extension load order; `settings.json` keeps everything else. That split is the reason this module
 * exists: the planner in `pi-extension-sync.mjs` computes the managed set, and this layer decides what
 * happens to entries that are in `settings.json` but not declared — today's Dashboard "install" button
 * writes exactly those entries.
 *
 * The rule is: entries outside the declaration are *reported* as `unmanaged` and kept. Dropping them is
 * an explicit request (`pruneUnmanaged`), so a strict sync can never silently delete an extension a user
 * added through another writer. Auto-discovered files under `<agent dir>/extensions` are the one thing
 * the declaration itself decides (`prune.autoDiscoveredExtensions: "quarantine"`), so they keep their
 * declared treatment.
 *
 * Everything here is a pure read plus an in-memory plan: no file is written and no lock is taken. The
 * service calls it while it holds the lock.
 */

import { readFileSync } from "node:fs";
import { join, resolve } from "node:path";

import { buildSyncPlan } from "../pi-extension-sync.mjs";
import { ConfigSyncError, ERROR_CODES } from "./errors.mjs";

/**
 * Plan a sync without touching the disk.
 *
 * Returns the managed sets, the entries kept only because they are unmanaged, the declared auto-extension
 * quarantine and the exact `nextSettings` the service would write.
 */
export function planSync(options) {
	const agentDir = resolve(requireAgentDir(options.agentDir));
	const configPath = resolve(options.configPath ?? join(agentDir, "extensions.config.json"));
	const settingsPath = join(agentDir, "settings.json");
	const settings = readSettingsDocument(settingsPath);
	const declaration = readDeclarationDocument(configPath);
	validateDeclaration(declaration);

	let plan;
	try {
		plan = buildSyncPlan({ configPath, agentDir, repoRoot: options.repoRoot, env: options.env });
	} catch (error) {
		if (error instanceof ConfigSyncError) throw error;
		throw new ConfigSyncError(ERROR_CODES.invalidDeclaration, errorMessage(error), {
			path: configPath,
		});
	}

	const pruneUnmanaged = options.pruneUnmanaged === true;
	const keptPackages = pruneUnmanaged ? [] : plan.packageRemovals;
	const keptExtensions = pruneUnmanaged ? [] : plan.extensionRemovals;
	const nextSettings = {
		...settings,
		packages: [...plan.desiredPackages, ...keptPackages],
		extensions: [...plan.desiredExtensions, ...keptExtensions, ...plan.preservedOverrides],
	};

	return {
		agentDir,
		configPath,
		settingsPath,
		settings,
		declaration,
		desiredPackages: plan.desiredPackages,
		desiredExtensions: plan.desiredExtensions,
		preservedOverrides: plan.preservedOverrides,
		orderedExtensions: plan.orderedExtensions,
		packageAdds: plan.packageAdds,
		packageUpdates: plan.packageUpdates,
		extensionAdds: plan.extensionAdds,
		extensionMoves: plan.extensionMoves,
		overrideMoves: plan.overrideMoves,
		unmanagedPackages: plan.packageRemovals,
		unmanagedExtensions: plan.extensionRemovals,
		prunedPackages: pruneUnmanaged ? plan.packageRemovals : [],
		prunedExtensions: pruneUnmanaged ? plan.extensionRemovals : [],
		autoExtensionRemovals: plan.autoExtensionRemovals,
		nextSettings,
		changed:
			!sameJsonValue(nextSettings.packages, settings.packages) ||
			!sameJsonValue(nextSettings.extensions, settings.extensions) ||
			plan.autoExtensionRemovals.length > 0,
	};
}

/** Parsed `settings.json`; a missing file is an empty document, malformed JSON is `invalid-settings`. */
export function readSettingsDocument(settingsPath) {
	let raw;
	try {
		raw = readFileSyncOrNull(settingsPath);
	} catch (error) {
		throw new ConfigSyncError(ERROR_CODES.io, `cannot read ${settingsPath}: ${errorMessage(error)}`, {
			path: settingsPath,
		});
	}
	if (raw === null) return {};
	let parsed;
	try {
		parsed = JSON.parse(raw);
	} catch (error) {
		throw new ConfigSyncError(ERROR_CODES.invalidSettings, `${settingsPath} is not valid JSON: ${errorMessage(error)}`, {
			path: settingsPath,
		});
	}
	if (parsed === null || typeof parsed !== "object" || Array.isArray(parsed)) {
		throw new ConfigSyncError(ERROR_CODES.invalidSettings, `${settingsPath} must hold a JSON object`, {
			path: settingsPath,
		});
	}
	return parsed;
}

/** Parsed declaration; malformed JSON is `invalid-declaration` (a missing file is not: the planner reports it). */
export function readDeclarationDocument(configPath) {
	let raw;
	try {
		raw = readFileSyncOrNull(configPath);
	} catch (error) {
		throw new ConfigSyncError(ERROR_CODES.io, `cannot read ${configPath}: ${errorMessage(error)}`, {
			path: configPath,
		});
	}
	if (raw === null) {
		throw new ConfigSyncError(ERROR_CODES.invalidDeclaration, `declaration not found: ${configPath}`, {
			path: configPath,
		});
	}
	let parsed;
	try {
		parsed = JSON.parse(raw);
	} catch (error) {
		throw new ConfigSyncError(
			ERROR_CODES.invalidDeclaration,
			`${configPath} is not valid JSON: ${errorMessage(error)}`,
			{ path: configPath },
		);
	}
	if (parsed === null || typeof parsed !== "object" || Array.isArray(parsed)) {
		throw new ConfigSyncError(ERROR_CODES.invalidDeclaration, `${configPath} must hold a JSON object`, {
			path: configPath,
		});
	}
	return parsed;
}

/**
 * Shape checks the planner would report as a bare `Error`.
 *
 * Only the checks that produce a useful message here are duplicated; the planner still owns the semantic
 * rules (prune policy, source identity, paths escaping a package) and its errors are re-coded as
 * `invalid-declaration`.
 */
export function validateDeclaration(declaration) {
	const fail = (message) => {
		throw new ConfigSyncError(ERROR_CODES.invalidDeclaration, message, {});
	};
	if (declaration.version !== 1) fail(`unsupported declaration version: ${String(declaration.version)}`);
	if (!Array.isArray(declaration.packages)) fail("declaration must contain a packages array");
	if (!Array.isArray(declaration.loadOrder)) fail("declaration must contain a loadOrder array");
	const ids = new Set();
	for (const [index, entry] of declaration.packages.entries()) {
		if (entry === null || typeof entry !== "object" || typeof entry.id !== "string" || typeof entry.source !== "string") {
			fail(`invalid package declaration at index ${index}`);
		}
		if (ids.has(entry.id)) fail(`duplicate package id: ${entry.id}`);
		ids.add(entry.id);
	}
	for (const [index, entry] of declaration.loadOrder.entries()) {
		if (entry === null || typeof entry !== "object" || typeof entry.path !== "string") {
			fail(`invalid loadOrder entry at index ${index}`);
		}
		if (entry.package !== undefined && typeof entry.package !== "string") {
			fail(`invalid package reference in loadOrder at index ${index}`);
		}
	}
	if (declaration.prune === null || typeof declaration.prune !== "object") fail("declaration must contain a prune object");
}

/** Structured clone of plain JSON data; the settings documents are nothing else. */
export function cloneJson(value) {
	return value === undefined ? undefined : JSON.parse(JSON.stringify(value));
}

/** Recursive value comparison: arrays by index, objects by key set, everything else by identity. */
export function sameJsonValue(left, right) {
	if (left === right) return true;
	if (typeof left !== "object" || typeof right !== "object" || left === null || right === null) return false;
	if (Array.isArray(left) !== Array.isArray(right)) return false;
	if (Array.isArray(left)) {
		if (left.length !== right.length) return false;
		return left.every((entry, index) => sameJsonValue(entry, right[index]));
	}
	const keys = Object.keys(left);
	if (keys.length !== Object.keys(right).length) return false;
	return keys.every((key) => Object.hasOwn(right, key) && sameJsonValue(left[key], right[key]));
}

function requireAgentDir(agentDir) {
	if (typeof agentDir !== "string" || agentDir.length === 0) {
		throw new ConfigSyncError(ERROR_CODES.invalidRequest, "config-sync needs an explicit agentDir", {
			name: "agentDir",
		});
	}
	return agentDir;
}

/** File contents, or `null` when absent: `planSync` is synchronous because its planner is. */
function readFileSyncOrNull(path) {
	try {
		return readFileSync(path, "utf8");
	} catch (error) {
		if (error?.code === "ENOENT") return null;
		throw error;
	}
}

function errorMessage(error) {
	return error instanceof Error ? error.message : String(error);
}