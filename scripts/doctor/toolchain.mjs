/**
 * Checks about the toolchain and the four dependency installs of the repository.
 *
 * The install layout is the one `scripts/bootstrap.mjs` creates: the root install plus three
 * projects that are *not* workspace members (`extensions/`, `apps/dashboard/`,
 * `apps/dashboard/frontend/`), each with its own lockfile. `scripts/component-deps.mjs` owns which
 * bins and modules each of them needs; this file asks it rather than keeping a second list.
 *
 * "Installed" here means present, not fresh: freshness needs a network round trip, and the check
 * that a component's own `npm run check` runs is the authority on whether an install is usable.
 */
import { execFileSync } from "node:child_process";
import { existsSync, readdirSync } from "node:fs";
import { join } from "node:path";

import { componentProjects, projectDependencyProblem } from "../component-deps.mjs";
import { FAIL, PASS, SKIP, WARN, countEntries, present, readJsonOrNull, result, satisfiesVersion } from "./util.mjs";

/** Directories whose `node_modules` the root workspace install should populate. */
function workspaceNames(repoRoot) {
	const manifest = readJsonOrNull(join(repoRoot, "package.json"));
	const patterns = Array.isArray(manifest?.workspaces) ? manifest.workspaces : [];
	const names = [];
	for (const pattern of patterns) {
		if (!pattern.includes("*")) {
			if (present(join(repoRoot, pattern, "package.json"))) names.push(pattern);
			continue;
		}
		const prefix = pattern.slice(0, pattern.indexOf("*")).replace(/\/$/, "");
		const directory = join(repoRoot, prefix);
		if (!existsSync(directory)) continue;
		for (const entry of readdirSyncNames(directory)) {
			if (present(join(directory, entry, "package.json"))) names.push(`${prefix}/${entry}`);
		}
	}
	return names;
}

/** Entry names of a directory, or an empty list when it cannot be read. */
function readdirSyncNames(directory) {
	try {
		return readdirSync(directory);
	} catch {
		return [];
	}
}

/** A `node`/`npm` version string, or `undefined` when the command cannot be run. */
function binaryVersion(command, args) {
	try {
		return execFileSync(command, args, { encoding: "utf8", timeout: 10_000 }).trim();
	} catch {
		return undefined;
	}
}

/** Node, npm and the lockfile the root install is generated from. */
export function checkToolchain({ repoRoot }) {
	const nodeVersion = process.versions.node;
	const manifest = readJsonOrNull(join(repoRoot, "package.json"));
	const engine = manifest?.engines?.node;
	const npmVersion = binaryVersion("npm", ["--version"]);
	const lockfile = join(repoRoot, "package-lock.json");
	const lock = readJsonOrNull(lockfile);

	const results = [];

	results.push(
		engine === undefined || satisfiesVersion(nodeVersion, engine)
			? result("toolchain.node", "Node.js version", PASS, `node ${nodeVersion}`, { data: { node: nodeVersion } })
			: result("toolchain.node", "Node.js version", FAIL, `node ${nodeVersion} does not satisfy engines.node ${engine}`, {
					hint: `install a Node.js that satisfies ${engine}`,
					data: { node: nodeVersion, required: engine },
				}),
	);

	results.push(
		npmVersion === undefined
			? result("toolchain.npm", "npm version", FAIL, "npm is not on PATH", { hint: "install npm and re-run" })
			: result("toolchain.npm", "npm version", PASS, `npm ${npmVersion}`, { data: { npm: npmVersion } }),
	);

	if (!present(lockfile)) {
		results.push(
			result("toolchain.lockfile", "Root lockfile", FAIL, "package-lock.json is missing", {
				hint: "restore package-lock.json from git; the root install is not reproducible without it",
			}),
		);
	} else if (lock === undefined) {
		results.push(
			result("toolchain.lockfile", "Root lockfile", FAIL, "package-lock.json is not valid JSON", {
				hint: "restore package-lock.json from git",
			}),
		);
	} else {
		const lockfileVersion = lock.lockfileVersion;
		const rootVersion = lock.packages?.[""]?.version;
		results.push(
			result(
				"toolchain.lockfile",
				"Root lockfile",
				PASS,
				`lockfileVersion ${String(lockfileVersion)}${rootVersion ? `, root manifest ${rootVersion}` : ""}`,
				{ data: { lockfileVersion, rootVersion } },
			),
		);
		if (manifest?.version !== undefined && rootVersion !== undefined && manifest.version !== rootVersion) {
			results.push(
				result(
					"toolchain.lockfile-root-version",
					"Root lockfile matches package.json",
					WARN,
					`package.json says ${manifest.version}, package-lock.json says ${rootVersion}`,
					{ hint: "npm install --package-lock-only --ignore-scripts" },
				),
			);
		}
	}

	return results;
}

/**
 * Every project's dependency install.
 *
 * The root install must be there (the checks, `tsc` and this script all need it). Component installs
 * are reported as a warning instead of a failure: a checkout that only builds the CLI is a legal
 * state, it just cannot run the component checks, and `npm run bootstrap` fixes it.
 */
export function checkInstalls({ repoRoot }) {
	const results = [];

	const rootModules = join(repoRoot, "node_modules");
	const rootBins = ["tsc", "biome"];
	if (!present(rootModules)) {
		results.push(
			result("install.root", "Root workspace dependencies", FAIL, "node_modules is missing at the repository root", {
				hint: "npm ci --ignore-scripts, or npm run bootstrap",
			}),
		);
	} else {
		const missingBins = rootBins.filter((bin) => !present(join(rootModules, ".bin", bin)));
		const packages = countEntries(rootModules);
		if (missingBins.length > 0) {
			results.push(
				result(
					"install.root",
					"Root workspace dependencies",
					FAIL,
					`node_modules/.bin lacks ${missingBins.join(", ")}`,
					{ hint: "npm ci --ignore-scripts, or npm run bootstrap" },
				),
			);
		} else {
			results.push(
				result("install.root", "Root workspace dependencies", PASS, `node_modules present (${String(packages)} entries, .bin/tsc and .bin/biome found)`),
			);
		}

		const workspaces = workspaceNames(repoRoot).filter((directory) => directory.startsWith("packages/"));
		const unlinked = workspaces.filter((directory) => {
			const manifest = readJsonOrNull(join(repoRoot, directory, "package.json"));
			const name = manifest?.name;
			if (typeof name !== "string") return false;
			const linked = join(rootModules, name);
			return !present(linked) && !present(join(repoRoot, directory, "node_modules"));
		});
		results.push(
			unlinked.length === 0
				? result(
						"install.workspaces",
						"Workspace packages are linked",
						PASS,
						`${String(workspaces.length)} packages/* workspace manifests resolve from node_modules`,
					)
				: result(
						"install.workspaces",
						"Workspace packages are linked",
						WARN,
						`not linked and without a local node_modules: ${unlinked.join(", ")}`,
						{ hint: "npm ci --ignore-scripts, or npm run bootstrap" },
					),
		);
	}

	for (const project of componentProjects) {
		const directory = join(repoRoot, project.directory);
		if (!present(join(directory, "package.json"))) {
			results.push(
				result(`install.${project.name}`, `${project.name} dependencies`, SKIP, `${project.directory} has no package.json`),
			);
			continue;
		}
		const problem = projectDependencyProblem(repoRoot, project);
		results.push(
			problem === undefined
				? result(`install.${project.name}`, `${project.name} dependencies`, PASS, `${project.directory}/node_modules is usable`)
				: result(`install.${project.name}`, `${project.name} dependencies`, WARN, problem, {
						hint: "npm run bootstrap (see scripts/bootstrap.mjs)",
					}),
		);
	}

	return results;
}

/** Whether built output exists for the packages that are supposed to produce it. */
export function checkBuildOutput({ repoRoot }) {
	const results = [];
	const packagesDirectory = join(repoRoot, "packages");
	const withBuild = [];
	for (const entry of readdirSyncNames(packagesDirectory)) {
		const manifest = readJsonOrNull(join(packagesDirectory, entry, "package.json"));
		if (typeof manifest?.scripts?.build !== "string") continue;
		withBuild.push({ entry, name: manifest.name ?? entry });
	}
	if (withBuild.length === 0) {
		return [result("build.dist", "Build output", SKIP, "no packages/*/package.json declares a build script")];
	}

	const built = withBuild.filter((pkg) => present(join(packagesDirectory, pkg.entry, "dist")));
	if (built.length === withBuild.length) {
		results.push(
			result("build.dist", "Build output", PASS, `all ${String(withBuild.length)} buildable packages have dist/`),
		);
	} else if (built.length === 0) {
		results.push(
			result("build.dist", "Build output", WARN, `no buildable package has dist/ (${withBuild.map((pkg) => pkg.entry).join(", ")})`, {
				hint: "npm run build; only needed for tests and benchmarks that import built output",
			}),
		);
	} else {
		const missing = withBuild.filter((pkg) => !present(join(packagesDirectory, pkg.entry, "dist")));
		results.push(
			result(
				"build.dist",
				"Build output",
				WARN,
				`${String(built.length)}/${String(withBuild.length)} packages built; missing: ${missing.map((pkg) => pkg.entry).join(", ")}`,
				{ hint: "npm run build" },
			),
		);
	}

	const dashboardDist = join(repoRoot, "apps", "dashboard", "frontend", "dist");
	if (present(join(repoRoot, "apps", "dashboard", "frontend", "package.json"))) {
		results.push(
			present(join(dashboardDist, "index.html"))
				? result("build.dashboard-spa", "Dashboard SPA bundle", PASS, "apps/dashboard/frontend/dist/index.html exists")
				: result("build.dashboard-spa", "Dashboard SPA bundle", WARN, "apps/dashboard/frontend/dist/index.html is missing", {
						hint: "npm run bootstrap (builds the SPA), or npm --prefix apps/dashboard/frontend run build",
					}),
		);
	}

	return results;
}

/** The `check` gate can only run when the root install carries the TypeScript and Biome binaries. */
export function checkCheckGate({ repoRoot }) {
	const script = readJsonOrNull(join(repoRoot, "package.json"))?.scripts?.check;
	if (typeof script !== "string") {
		return result("check.gate", "Root check gate", WARN, "package.json declares no check script");
	}
	return result("check.gate", "Root check gate", PASS, `npm run check → ${script.split("&&")[0]?.trim() ?? script}`);
}

/** Absolute path of a root `node_modules` binary, or `undefined`. */
export function rootBinary(repoRoot, name) {
	const path = join(repoRoot, "node_modules", ".bin", name);
	return present(path) ? path : undefined;
}
