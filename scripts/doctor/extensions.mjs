/**
 * Checks about the extension configuration: does `settings.json` still say what the declaration
 * declares, and will Pi load anything twice?
 *
 * Nothing about the declaration format is implemented here. The comparison is delegated to
 * `extensions/scripts/config-sync/index.mjs`, which owns the declaration schema (`{version, packages:
 * [{id, source}], loadOrder, prune}`), `${VAR}` expansion, package identity and prune policy — and to
 * `planConfigSync`/`summarizePlan`, which are pure reads: no lock, no write. Reusing them is what keeps
 * this check from drifting from the writer; a private parser would go stale the first time the
 * declaration grows a field.
 *
 * Two consequences worth naming:
 *
 * - the doctor never *applies* anything: the fix for a non-empty plan is the sync CLI, which takes
 *   the lock and writes a backup;
 * - entries that exist in `settings.json` but not in the declaration are reported as `unmanaged`,
 *   exactly as the sync service reports them. They are legal, so they warn instead of failing.
 *
 * `settings-match` compares only what the declaration manages: every declared package present with
 * the declared shape, every declared extension present, in the declared order. Extra (unmanaged)
 * entries cannot make it warn — they are counted once, under `extensions.unmanaged`. That distinction
 * is the difference between "28 entries where 26 are declared plus 2 extras" (fine) and "the
 * declaration lost an entry" (a real drift).
 *
 * The config-sync modules are loaded with a dynamic `import()`: the doctor must still run on an
 * installation without `node_modules`, and there the check degrades to `skip` with the reason.
 */
import { realpathSync } from "node:fs";
import { join, resolve } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

import { FAIL, PASS, SKIP, WARN, present, readJsonOrNull, result } from "./util.mjs";

/**
 * Where the config-sync service lives.
 *
 * It sits in the extension checkout, not in `node_modules`, so the checkout is the input that moves it:
 * `PI_DOCTOR_CONFIG_SYNC` names the module outright (the self-test uses this to prove the degradation
 * path), `PI_TSIEN_EXTENSION_ROOT` names the checkout, and `import.meta.url` is the last fallback for a
 * plain worktree where neither variable is set — the same fallback the sync service itself uses.
 */
function configSyncEntry(env) {
	const explicit = env?.PI_DOCTOR_CONFIG_SYNC?.trim();
	if (typeof explicit === "string" && explicit.length > 0) return pathToFileURL(resolve(explicit)).href;
	const root = env?.PI_TSIEN_EXTENSION_ROOT?.trim();
	if (typeof root === "string" && root.length > 0 && !root.includes("${")) {
		const fromEnv = join(resolve(root), "scripts", "config-sync", "index.mjs");
		if (present(fromEnv)) return pathToFileURL(fromEnv).href;
	}
	return new URL("../../extensions/scripts/config-sync/index.mjs", import.meta.url).href;
}

/**
 * `extensions/scripts/config-sync/index.mjs`, or `{error}` when the module tree is not there.
 *
 * The import is dynamic because a broken or absent checkout must produce a `skip`, not a crash of the
 * whole doctor run: `node scripts/doctor.mjs` is the command a user runs *because* something is broken.
 */
async function loadConfigSync(env) {
	const entry = configSyncEntry(env);
	try {
		return { module: await import(entry), entry };
	} catch (error) {
		return { error, entry };
	}
}

/**
 * The root a declared source points at: `${PI_TSIEN_EXTENSION_ROOT}/packages/<id>` in the declaration,
 * and the already-expanded absolute form in `settings.json` — both end in `/packages/<id>`.
 */
function rootFromSource(source, id) {
	if (typeof source !== "string" || id === undefined) return undefined;
	const suffix = `/packages/${id}`;
	if (!source.endsWith(suffix)) return undefined;
	const root = source.slice(0, source.length - suffix.length);
	return root.length === 0 || root.includes("${") ? undefined : root;
}

/**
 * Roots the declaration's `${PI_TSIEN_EXTENSION_ROOT}` could mean, most authoritative first.
 *
 * The variable is unset in a plain shell, and then the sync service falls back to its own checkout —
 * which is `repoRoot/extensions` for this worktree but `~/pi-stack/pi-tsien-extension` on an installed
 * machine. Guessing wrong makes every entry look unmanaged, so the declared-vs-settings sources are
 * also read as evidence: they name the root that was actually written.
 */
function candidateRoots({ repoRoot, env, declaration, settings }) {
	const roots = [];
	const push = (value) => {
		if (typeof value !== "string" || value.length === 0 || value.includes("${")) return;
		const absolute = resolve(value);
		if (!roots.includes(absolute)) roots.push(absolute);
	};

	push(env?.PI_TSIEN_EXTENSION_ROOT?.trim());
	for (const pkg of Array.isArray(declaration.packages) ? declaration.packages : []) {
		if (pkg === null || typeof pkg !== "object") continue;
		for (const settingsEntry of Array.isArray(settings.packages) ? settings.packages : []) {
			if (settingsEntry === null || typeof settingsEntry !== "object") continue;
			push(rootFromSource(settingsEntry.source, pkg.id));
		}
	}
	push(join(repoRoot, "extensions"));
	return roots;
}

/** Pending work of one plan: how far a sync would move `settings.json` away from the declaration. */
function pendingCount(plan, summarizePlan) {
	const summary = summarizePlan(plan);
	return (
		summary.packageAdds.length +
		summary.packageUpdates.length +
		summary.extensionAdds.length +
		summary.unmanagedPackages.length +
		summary.unmanagedExtensions.length
	);
}

/**
 * Declaration-versus-settings consistency.
 *
 * `agentDir`/`configPath`/`repoRoot` come from the flags or the environment, so a test can point the
 * check at a fixture pair of files.
 */
export async function checkExtensionConfig({ repoRoot, agentDir, configPath, env }) {
	const declarationPath = configPath ?? join(agentDir, "extensions.config.json");
	const settingsPath = join(agentDir, "settings.json");
	const results = [];

	if (!present(settingsPath)) {
		results.push(
			result("extensions.settings", "Pi settings document", WARN, `${settingsPath} does not exist`, {
				hint: "start pi once, or point --agent-dir at the real agent directory",
				data: { settingsPath },
			}),
		);
	}
	if (!present(declarationPath)) {
		results.push(
			result("extensions.declaration", "Extension declaration", WARN, `${declarationPath} does not exist`, {
				hint: "copy extensions/config/examples/extensions.config.example.json to <agent dir>/extensions.config.json",
				data: { declarationPath },
			}),
		);
		return results;
	}

	const loaded = await loadConfigSync(env);
	const modulePath = fileURLToPath(loaded.entry);
	if (loaded.module === undefined) {
		results.push(
			result(
				"extensions.config-sync",
				"Config-sync service",
				SKIP,
				`cannot load ${modulePath}: ${errorMessage(loaded.error)}; the declaration and settings.json cannot be compared`,
				{
					hint: "run the doctor from a full checkout (the service lives in extensions/scripts/config-sync)",
					data: { module: modulePath },
				},
			),
		);
		return results;
	}

	const { planConfigSync, readConfigState, readDeclarationDocument, summarizePlan, describeError } = loaded.module;

	let state;
	let declaration;
	try {
		state = await readConfigState({ agentDir, configPath: declarationPath });
		declaration = readDeclarationDocument(declarationPath);
	} catch (error) {
		const described = describeError(error);
		const isSettingsProblem = described.code === "invalid-settings";
		results.push(
			result(
				isSettingsProblem ? "extensions.settings" : "extensions.declaration",
				isSettingsProblem ? "Pi settings document" : "Extension declaration",
				FAIL,
				`${described.code}: ${described.message}`,
				{ hint: "inspect the file, fix the JSON, then re-run pi-extension-sync.mjs", data: { code: described.code } },
			),
		);
		return results;
	}

	const settings = readJsonOrNull(settingsPath) ?? {};
	// The counts come from the two source documents and from them only: `packages`/`loadOrder` as the
	// declaration file holds them, and the arrays in `settings.json`. A plan is never used as a count —
	// its desired set is expanded (`${VAR}` resolved) and its kept entries include the unmanaged ones,
	// which is how "28 package(s) declared" appeared next to a 26-entry declaration.
	const declaredPackages = Array.isArray(declaration.packages) ? declaration.packages : [];
	const declaredLoadOrder = Array.isArray(declaration.loadOrder) ? declaration.loadOrder : [];

	let plan;
	let root;
	try {
		({ plan, root } = bestPlan({ planConfigSync, summarizePlan, repoRoot, agentDir, declarationPath, declaration, settings, env }));
	} catch (error) {
		const described = describeError(error);
		const isSettingsProblem = described.code === "invalid-settings";
		results.push(
			result(
				isSettingsProblem ? "extensions.settings" : "extensions.declaration",
				isSettingsProblem ? "Pi settings document" : "Extension declaration",
				FAIL,
				`${described.code}: ${described.message}`,
				{ hint: "inspect the file, fix the JSON, then re-run pi-extension-sync.mjs", data: { code: described.code } },
			),
		);
		return results;
	}

	const summary = summarizePlan(plan);
	const settingsPackageCount = Array.isArray(settings.packages) ? settings.packages.length : 0;
	const settingsExtensionCount = Array.isArray(settings.extensions) ? settings.extensions.length : 0;

	results.push(
		result(
			"extensions.declaration",
			"Extension declaration",
			PASS,
			`${String(declaredPackages.length)} package(s) and ${String(declaredLoadOrder.length)} loadOrder entry(ies) in ${declarationPath}; settings.json holds ${String(settingsPackageCount)} package(s) and ${String(settingsExtensionCount)} extension(s); extension root ${root}`,
			{
				data: {
					configPath: state.configPath,
					extensionRoot: root,
					declaredPackages: declaredPackages.length,
					declaredLoadOrder: declaredLoadOrder.length,
					settingsPackages: settingsPackageCount,
					settingsExtensions: settingsExtensionCount,
				},
			},
		),
	);

	results.push(...checkSettingsMatch({ plan, summary, declaredPackages, settingsPackageCount, settingsExtensionCount }));

	if (summary.unmanagedPackages.length > 0 || summary.unmanagedExtensions.length > 0) {
		results.push(
			result(
				"extensions.unmanaged",
				"Entries outside the declaration",
				WARN,
				`${String(summary.unmanagedPackages.length)} package(s) and ${String(summary.unmanagedExtensions.length)} extension(s) are in settings.json but not declared; another writer went around the sync service`,
				{
					hint: "declare them in extensions.config.json (preferred) or remove them, then re-run the sync",
					data: {
						packages: summary.unmanagedPackages.map((entry) => packageSource(entry)),
						extensions: summary.unmanagedExtensions,
					},
				},
			),
		);
	}

	results.push(...checkDuplicateLoading({ plan, settingsPath }));
	results.push(...(await checkWriterLock(state)));
	results.push(...checkLegacyConfigFiles({ repoRoot }));

	return results;
}

/**
 * The plan for the root that explains `settings.json` best.
 *
 * Every candidate root is planned and the one with the least pending work wins, so a machine whose
 * extension checkout moved is diagnosed by its real drift instead of by the doctor's guess at
 * `${PI_TSIEN_EXTENSION_ROOT}`.
 */
function bestPlan({ planConfigSync, summarizePlan, repoRoot, agentDir, declarationPath, declaration, settings, env }) {
	const roots = candidateRoots({ repoRoot, env, declaration, settings });
	let best;
	let lastError;
	for (const root of roots) {
		try {
			const plan = planConfigSync({ agentDir, configPath: declarationPath, repoRoot: root, env });
			const pending = pendingCount(plan, summarizePlan);
			if (best === undefined || pending < best.pending) best = { plan, root, pending };
			if (pending === 0) break;
		} catch (error) {
			lastError = error;
		}
	}
	if (best === undefined) throw lastError ?? new Error("no extension root could be planned");
	return best;
}

/**
 * Does `settings.json` still hold exactly what the declaration manages?
 *
 * Only managed entries count: a declared package that is missing or has another shape, a declared
 * extension that is gone, or a declared order that moved. Undeclared entries are reported by
 * `extensions.unmanaged`, and a sync that only reorders *those* is not drift.
 */
function checkSettingsMatch({ plan, summary, declaredPackages, settingsPackageCount, settingsExtensionCount }) {
	// The declared package count is the declaration file's own `packages` array; the unmanaged tail is
	// `settings minus declared`, never a plan number, so the two halves always add up to the settings
	// count the user sees in the file.
	const declaredPackageCount = declaredPackages.length;
	const problems = [];
	if (summary.packageAdds.length > 0) problems.push(`${String(summary.packageAdds.length)} declared package(s) missing`);
	if (summary.packageUpdates.length > 0) problems.push(`${String(summary.packageUpdates.length)} package entry(ies) differ`);
	if (summary.extensionAdds.length > 0) problems.push(`${String(summary.extensionAdds.length)} declared extension(s) missing`);
	if (summary.autoExtensionRemovals.length > 0) {
		problems.push(`${String(summary.autoExtensionRemovals.length)} auto-discovered extension(s) to quarantine`);
	}

	const declaredOrder = plan.desiredExtensions;
	const declaredSet = new Set(declaredOrder);
	const managedInSettings = (Array.isArray(plan.settings.extensions) ? plan.settings.extensions : [])
		.filter((entry) => typeof entry === "string" && !/^[!+-]/.test(entry))
		.filter((entry) => declaredSet.has(resolve(plan.agentDir, entry)));
	const orderMoved = declaredOrder.some((entry, index) => managedInSettings[index] !== entry);
	if (orderMoved && problems.length === 0) problems.push("the declared load order moved");

	// `managedInSettings` is the settings entries the declaration manages; the difference to the whole
	// array is the unmanaged tail, which `extensions.unmanaged` reports on its own.
	const managedExtensionCountInSettings = managedInSettings.length;

	if (problems.length === 0) {
		const unmanagedPackages = settingsPackageCount - declaredPackageCount;
		const unmanagedExtensions = settingsExtensionCount - declaredOrder.length;
		return [
			result(
				"extensions.settings-match",
				"settings.json matches the declaration",
				PASS,
				`all ${String(declaredOrder.length)} declared extension(s) and ${String(declaredPackageCount)} declared package(s) are present in settings.json in the declared order; settings.json holds ${String(settingsPackageCount)} package(s) = ${String(declaredPackageCount)} declared + ${String(unmanagedPackages)} unmanaged, ${String(settingsExtensionCount)} extension(s) = ${String(declaredOrder.length)} declared + ${String(unmanagedExtensions)} unmanaged`,
				{
					data: {
						extensionRoot: plan.agentDir,
						preservedOverrides: summary.preservedOverrides,
						declaredPackages: declaredPackageCount,
						declaredExtensions: declaredOrder.length,
						settingsPackages: settingsPackageCount,
						settingsExtensions: settingsExtensionCount,
						unmanagedPackagesInSettings: unmanagedPackages,
						// Enabled (non-override) settings entries the declaration does not list.
						unmanagedExtensionsInSettings: settingsExtensionCount - managedExtensionCountInSettings,
					},
				},
			),
		];
	}

	return [
		result("extensions.settings-match", "settings.json matches the declaration", WARN, `a sync would change it: ${problems.join(", ")}`, {
			hint: `node ${join("extensions", "scripts", "pi-extension-sync.mjs")} (dry run), then --apply`,
			data: {
				packageAdds: summary.packageAdds.map((entry) => entry.source ?? entry),
				packageUpdates: summary.packageUpdates.map((entry) => entry.to?.source ?? entry),
				extensionAdds: summary.extensionAdds.map((entry) => entry.absolute ?? entry),
				autoExtensionRemovals: summary.autoExtensionRemovals,
			},
		}),
	];
}

/** Enabled entries only: pi treats `-path` and `!path` as "disable this one". */
function enabledExtensionEntries(extensions) {
	return extensions.filter((entry) => typeof entry === "string" && !/^[!+-]/.test(entry));
}

/** Package entries with `autoload !== false`: these load their `pi.extensions` manifest. */
function autoloadingPackages(packages) {
	return packages.filter((entry) => entry !== null && typeof entry === "object" && entry.autoload !== false);
}

/** Files that would be loaded twice, by whichever route. */
function checkDuplicateLoading({ plan, settingsPath }) {
	const settings = readJsonOrNull(settingsPath) ?? {};
	const results = [];

	const enabled = enabledExtensionEntries(Array.isArray(settings.extensions) ? settings.extensions : []);
	const autoload = autoloadingPackages(Array.isArray(settings.packages) ? settings.packages : []);

	const seen = new Map();
	const duplicates = [];
	for (const entry of enabled) {
		const key = canonical(entry, plan.agentDir);
		if (seen.has(key)) duplicates.push(`${entry} (listed twice)`);
		else seen.set(key, entry);
	}

	for (const pkg of autoload.map((entry) => ({ source: packageSource(entry), extensions: manifestExtensions(entry) }))) {
		for (const extension of pkg.extensions) {
			const key = canonical(resolve(pkg.source, extension), plan.agentDir);
			if (seen.has(key)) duplicates.push(`${extension} in ${pkg.source} (package autoloads it and settings.extensions lists it)`);
		}
	}

	const declared = new Set(plan.desiredExtensions.map((entry) => canonical(entry, plan.agentDir)));
	const autoDiscovered = plan.autoExtensionRemovals.filter((entry) => declared.has(canonical(entry.path, plan.agentDir)));
	for (const entry of autoDiscovered) duplicates.push(`${entry.name} in <agent dir>/extensions (auto-discovered and declared)`);

	results.push(
		duplicates.length === 0
			? result(
					"extensions.duplicates",
					"Duplicate extension loading",
					PASS,
					`${String(enabled.length)} enabled entries resolve to distinct files; ${String(autoload.length)} autoloading package(s)`,
				)
			: result("extensions.duplicates", "Duplicate extension loading", FAIL, duplicates.join("; "), {
					hint: "keep one route per extension: declare it in extensions.config.json and set packages to autoload: false",
					data: { duplicates },
				}),
	);
	return results;
}

/** `pi.extensions` of the package a settings entry points at, as declared; empty when unreadable. */
function packageSource(entry) {
	return typeof entry === "string" ? entry : entry.source;
}

function manifestExtensions(entry) {
	const source = packageSource(entry);
	if (typeof source !== "string" || !source.startsWith("/")) return [];
	const manifest = readJsonOrNull(join(source, "package.json"));
	const list = manifest?.pi?.extensions;
	return Array.isArray(list) ? list.filter((value) => typeof value === "string") : [];
}

/** One path per file: resolved, then symlink-resolved so two routes to one file compare equal. */
function canonical(path, agentDir) {
	const absolute = resolve(agentDir, path);
	try {
		return realpathSync(absolute);
	} catch {
		return absolute;
	}
}

/** Whether another config-sync writer is running, or died holding the lock. */
async function checkWriterLock(state) {
	const holder = state.lock?.holder;
	if (state.lock === null || state.lock === undefined) {
		return [result("extensions.lock", "Config-sync lock", PASS, "no lock file: no writer is running")];
	}
	const lockPath = state.lock.path;
	if (holder === null || holder === undefined) {
		return [result("extensions.lock", "Config-sync lock", WARN, `${lockPath} is unreadable`, { data: { lockPath } })];
	}
	const alive = processIsAlive(Number(holder.pid));
	return [
		alive
			? result("extensions.lock", "Config-sync lock", WARN, `held by pid ${String(holder.pid)} (${String(holder.operation)} since ${String(holder.startedAt)})`, {
					hint: "wait for that writer; a sync run now would exit with code locked",
					data: { lockPath },
				})
			: result("extensions.lock", "Config-sync lock", WARN, `stale lock from pid ${String(holder.pid)} (${String(holder.operation)}); its owner is gone`, {
					hint: "the sync service takes a stale lock over on its next run",
					data: { lockPath },
				}),
	];
}

function processIsAlive(pid) {
	if (!Number.isInteger(pid)) return false;
	try {
		process.kill(pid, 0);
		return true;
	} catch (error) {
		return error?.code === "EPERM";
	}
}

/**
 * Config files that a second writer or an older setup would use.
 *
 * `extensions/AGENTS.md` names `<repo>/config/pi-extensions.json` as the file that must not come
 * back: two declarations mean two answers to "what loads".
 */
function checkLegacyConfigFiles({ repoRoot }) {
	const legacy = join(repoRoot, "extensions", "config", "pi-extensions.json");
	return [
		present(legacy)
			? result("extensions.legacy-config", "Second declaration file", FAIL, `${legacy} exists; two declarations disagree about the load order`, {
					hint: "delete it; extensions.config.json is the only declaration",
				})
			: result("extensions.legacy-config", "Second declaration file", PASS, "extensions.config.json is the only declaration"),
	];
}

function errorMessage(error) {
	return error instanceof Error ? error.message : String(error);
}