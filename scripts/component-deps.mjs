/**
 * Install state of the projects that live inside this repository.
 *
 * `extensions/` and `apps/dashboard/` (plus `apps/dashboard/frontend/`) have their own lockfile and
 * are not root workspace members, so `npm ci` at the root does not install them. The root checks
 * hand each of them to `scripts/check-components.mjs`, which runs the component's own command; that
 * command cannot start without the component's install. This module answers "is that install
 * there?" so the checks can fail with the reason and the fix, instead of a `tsc: not found` from a
 * subshell, or worse, a silent skip.
 *
 * The answer is deliberately about presence, not freshness: a stale but populated install may fail
 * the component check on its own terms, which is what we want. `scripts/bootstrap.mjs` owns
 * freshness (it reinstalls when the lockfile changed).
 */
import { existsSync, readFileSync } from "node:fs";
import { join } from "node:path";

/**
 * The independent projects inside this repository.
 *
 * `bins` are the `node_modules/.bin` entries the component's own `check`-adjacent scripts start;
 * `packages` are modules those scripts load by bare specifier (`node --import tsx`, `require("node-pty")`)
 * and which therefore must resolve from the component's own `node_modules`.
 */
export const componentProjects = [
	{
		name: "extensions",
		directory: "extensions",
		bins: ["tsc", "tsx", "vitest"],
		packages: ["tsx"],
	},
	{
		name: "dashboard",
		directory: "apps/dashboard",
		bins: ["tsc", "tsx", "vitest"],
		packages: ["tsx"],
	},
	{
		name: "dashboard-frontend",
		directory: "apps/dashboard/frontend",
		bins: ["tsc", "vitest"],
		packages: [],
	},
];

/** The command that makes a missing install non-missing. Printed by every failure below. */
export const BOOTSTRAP_HINT = "run `npm run bootstrap` (see scripts/bootstrap.mjs), then re-run the check";

/** Absolute directory of a component inside `repoRoot`. */
export function componentDirectory(repoRoot, project) {
	return join(repoRoot, project.directory);
}

/** Why `project`'s dependency install is unusable in `repoRoot`, or `undefined` when it is usable. */
export function projectDependencyProblem(repoRoot, project) {
	const directory = componentDirectory(repoRoot, project);
	if (!existsSync(join(directory, "package.json"))) return undefined;

	const modules = join(directory, "node_modules");
	if (!existsSync(modules)) return `${project.name}: ${project.directory}/node_modules is missing`;

	const missingBins = project.bins.filter((bin) => !existsSync(join(modules, ".bin", bin)));
	if (missingBins.length > 0) {
		return `${project.name}: ${project.directory}/node_modules/.bin lacks ${missingBins.join(", ")}`;
	}

	const missingPackages = project.packages.filter((name) => !existsSync(join(modules, name, "package.json")));
	if (missingPackages.length > 0) {
		return `${project.name}: ${project.directory}/node_modules lacks ${missingPackages.join(", ")}`;
	}

	return undefined;
}

/** Every unusable component install in `repoRoot`; empty when the component checks can run. */
export function componentDependencyProblems(repoRoot = process.cwd()) {
	const problems = [];
	for (const project of componentProjects) {
		const problem = projectDependencyProblem(repoRoot, project);
		if (problem !== undefined) problems.push(problem);
	}
	return problems;
}

/** A lockfile's bytes, or `undefined` when the directory has no lockfile. */
export function lockfileDigest(directory) {
	const path = join(directory, "package-lock.json");
	if (!existsSync(path)) return undefined;
	return readFileSync(path);
}

/**
 * Component scripts whose own `check` cannot pass today, so the component check covers less than
 * the project's own gate. They are reported on every run: a gap that stops being visible is a
 * passing check that no longer means anything.
 */
export const uncoveredComponentScripts = [
	{
		component: "dashboard-frontend",
		script: "lint",
		reason:
			"apps/dashboard/frontend has no eslint.config.* (ESLint 9 reads flat config only), so its `npm run lint` exits 2",
	},
];