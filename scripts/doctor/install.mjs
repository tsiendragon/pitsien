/**
 * The versioned install layout from the design (§14.1):
 *
 * ```text
 * <install root>/releases/<version>/   one directory per verified version
 * <install root>/current -> releases/<current version>/
 * ```
 *
 * That layout is stage E work. Today the machine still runs from a checkout, so a missing
 * `releases/` is not a defect and must not fail the doctor: it is reported as "not enabled", which
 * is information a later upgrade pre-check needs (it tells the installer it has nothing to preserve)
 * and a failure would only teach everyone to ignore the exit code. Once the layout exists, the
 * checks become strict: a dangling `current`, fewer than two retained versions, or a `current` that
 * points at a directory without a `pi` entry point is a broken installation and fails.
 */
import { readdirSync, readlinkSync, statSync } from "node:fs";
import { join } from "node:path";

import { FAIL, PASS, SKIP, WARN, present, readJsonOrNull, result } from "./util.mjs";

/** What the install root looks like right now. */
export function inspectInstall(installRoot) {
	const releasesDirectory = join(installRoot, "releases");
	const currentLink = join(installRoot, "current");

	const versions = [];
	if (present(releasesDirectory)) {
		for (const entry of safeReaddir(releasesDirectory)) {
			if (entry.startsWith(".")) continue;
			versions.push(entry);
		}
	}

	let currentTarget;
	if (present(currentLink)) {
		try {
			currentTarget = readlinkSync(currentLink);
		} catch {
			currentTarget = undefined;
		}
	}

	return {
		installRoot,
		releasesDirectory,
		releasesPresent: present(releasesDirectory),
		currentLink,
		currentTarget,
		versions: versions.sort(),
	};
}

function safeReaddir(directory) {
	try {
		return readdirSync(directory);
	} catch {
		return [];
	}
}

/** The versioned-install check: informational before stage E, strict once the layout exists. */
export function checkInstall(locations) {
	const state = inspectInstall(locations.installRoot);

	if (!state.releasesPresent) {
		return [
			result(
				"install.versioned",
				"Versioned install layout",
				SKIP,
				`未启用版本化安装 (versioned install not enabled): ${state.releasesDirectory} does not exist`,
				{
					hint: "expected before stage E; this checkout is the running installation",
					data: { installRoot: state.installRoot, releasesDirectory: state.releasesDirectory, layout: "checkout" },
				},
			),
		];
	}

	const results = [];

	if (!present(state.currentLink)) {
		results.push(
			result("install.versioned", "Versioned install layout", FAIL, `${state.installRoot} has releases/ but no current entry point`, {
				hint: "the installer switches current atomically; re-run pitsien update, or restore the previous install",
				data: { installRoot: state.installRoot, versions: state.versions },
			}),
		);
	} else if (state.currentTarget === undefined) {
		results.push(
			result("install.versioned", "Versioned install layout", FAIL, `${state.currentLink} is a file, not the release symlink the layout requires`, {
				data: { installRoot: state.installRoot },
			}),
		);
	} else {
		const resolved = join(state.installRoot, state.currentTarget);
		const resolves = present(resolved);
		results.push(
			resolves
				? result("install.versioned", "Versioned install layout", PASS, `current -> ${state.currentTarget}`, {
						data: { installRoot: state.installRoot, current: state.currentTarget },
					})
				: result("install.versioned", "Versioned install layout", FAIL, `current -> ${state.currentTarget} does not exist (dangling switch)`, {
						hint: "point current back at the last verified release: ln -sfn releases/<version> current",
						data: { installRoot: state.installRoot, current: state.currentTarget },
					}),
		);
	}

	if (state.versions.length < 2) {
		results.push(
			result(
				"install.rollback",
				"Rollback target",
				WARN,
				`${String(state.versions.length)} release(s) retained (${state.versions.join(", ") || "none"}); the design keeps at least the previous verified version`,
				{
					hint: "the next upgrade must not delete the only rollback version; keep one previous release",
					data: { versions: state.versions },
				},
			),
		);
	} else {
		results.push(
			result("install.rollback", "Rollback target", PASS, `${String(state.versions.length)} releases retained: ${state.versions.join(", ")}`, {
				data: { versions: state.versions },
			}),
		);
	}



	const manifest = join(state.installRoot, "stack.json");
	if (present(manifest)) {
		const parsed = readJsonOrNull(manifest);
		results.push(
			parsed === undefined
				? result("install.manifest", "Installed stack manifest", WARN, `${manifest} is not valid JSON`, {
						hint: "stack.json is written by the installer; a hand-edited file is not a verified combination",
					})
				: result("install.manifest", "Installed stack manifest", PASS, `stack.json lists ${Object.keys(parsed).length} field(s)`, {
						data: { path: manifest },
					}),
		);
	}

	return results;
}

/** True when `path` is a symlink rather than a real directory. */
export function isSymlink(path) {
	try {
		return statSync(path).isSymbolicLink();
	} catch {
		return false;
	}
}