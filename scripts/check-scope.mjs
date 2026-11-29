/**
 * Scan scope for the repository-wide source checks (`check:pinned-deps`, `check:ts-imports`).
 *
 * The repository root holds three kinds of code:
 *
 * - the pi core (`packages/`, `scripts/`, root manifests, `.pi/` extensions) and the apps that are
 *   root workspace members (`apps/p2`, `apps/p3`): covered here;
 * - `extensions/` and `apps/dashboard/`: independent projects with their own lock, tsconfig and
 *   `npm run check`. They are verified by `scripts/check-components.mjs`, which runs each project's
 *   own command and fails on its exit code. The root checks must not descend into them: their
 *   upstream conventions (caret ranges, `.js` relative imports in `.ts`) are legal in those
 *   projects and would otherwise be reported as root violations that the root repo cannot fix.
 *
 * Each scan root is walked recursively; a root that does not exist is skipped.
 */
import { existsSync, readdirSync } from "node:fs";
import { join } from "node:path";

/** Files at the repository root that belong to the core scope. */
export const coreRootFiles = ["package.json", "vitest.base.ts"];

/** Directories that belong to the core scope; `extensions/` and `apps/dashboard/` are excluded. */
export const coreRootDirectories = ["packages", "scripts", ".pi", "apps/p2", "apps/p3"];

const alwaysIgnoredDirectories = new Set([".git", "node_modules"]);

/** Yields every core-scope file whose basename matches, walking each root directory recursively. */
export function* coreScopeFiles(match, ignoredDirectories = []) {
	const ignored = new Set([...alwaysIgnoredDirectories, ...ignoredDirectories]);

	for (const file of coreRootFiles) if (match(file)) yield file;

	function* walk(directory) {
		for (const entry of readdirSync(directory, { withFileTypes: true })) {
			if (entry.isDirectory()) {
				if (!ignored.has(entry.name)) yield* walk(join(directory, entry.name));
				continue;
			}
			if (entry.isFile() && match(entry.name)) yield join(directory, entry.name);
		}
	}

	for (const directory of coreRootDirectories) {
		if (existsSync(directory)) yield* walk(directory);
	}
}