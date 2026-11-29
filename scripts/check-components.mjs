#!/usr/bin/env node
/**
 * check-components.mjs — run the checks owned by the repositories that live inside this one.
 *
 * `extensions/` and `apps/dashboard/` are independent projects (own lockfile, tsconfig and `check`
 * script). The root checks skip them (see `check-scope.mjs`), so this script is the other half of
 * that boundary: nothing is silently ignored, every component's own command must pass.
 *
 * Each component is invoked through its own package script, so a component can change its pipeline
 * without touching this file. A component whose directory is absent is skipped (the public
 * pi checkout does not ship `apps/`); a component that fails makes this script exit with the same
 * code, and the failing output is printed in full.
 *
 * A component that is present but not installed fails this script instead of the component: the
 * component's own command would die in `tsc: not found` / `Cannot find module`, which reads like a
 * code defect. `scripts/component-deps.mjs` owns that distinction and the fix hint.
 *
 * Usage: node scripts/check-components.mjs [--quiet]
 */
import { spawnSync } from "node:child_process";
import { existsSync } from "node:fs";
import { join } from "node:path";
import { BOOTSTRAP_HINT, componentDependencyProblems, uncoveredComponentScripts } from "./component-deps.mjs";

/**
 * Environment variables that must not leak into component test runs.
 *
 * They are set when this repo is checked from inside a pi subagent: the component tests then see a
 * child-agent context instead of a root one, and assertions about being the root session fail.
 * CI never sets them, so removing them locally makes the local run match CI. Everything else in
 * `process.env` is passed through untouched, so the tests keep the caller's PATH, HOME and tokens.
 */
const inheritedAgentEnv = ["PI_SUBAGENT_WORKBENCH_CHILD", "PI_SUBAGENT_PARENT_PID", "PI_TRACE_CONTEXT"];

/** Child environment: `process.env` minus `inheritedAgentEnv`. */
function componentEnv() {
	const env = { ...process.env };
	for (const name of inheritedAgentEnv) {
		delete env[name];
	}
	return env;
}

/** Component directories and the package script that verifies each of them. */
const components = [
	{ name: "extensions", directory: "extensions", script: "check" },
	{ name: "dashboard", directory: "apps/dashboard", script: "typecheck" },
	{ name: "dashboard-backend-tests", directory: "apps/dashboard", script: "test" },
];

const npmCommand = process.platform === "win32" ? "npm.cmd" : "npm";
let failed = 0;

/** Scripts a component's own gate runs but this file cannot, printed so the gap stays visible. */
function reportUncoveredScripts() {
	for (const entry of uncoveredComponentScripts) {
		console.log(`[components] not covered: ${entry.component} \`${entry.script}\` (${entry.reason})`);
	}
}

// Missing component installs would surface as `tsc: not found` from inside the component; fail here
// with the reason and the fix instead. Absent directories are a different case and stay a skip.
const dependencyProblems = componentDependencyProblems();
if (dependencyProblems.length > 0) {
	for (const problem of dependencyProblems) console.error(`[components] ${problem}`);
	console.error(`[components] component dependencies are not installed; ${BOOTSTRAP_HINT}`);
	process.exit(1);
}

reportUncoveredScripts();

for (const component of components) {
	if (!existsSync(join(component.directory, "package.json"))) {
		console.log(`[components] skip ${component.name}: ${component.directory}/package.json not present`);
		continue;
	}

	console.log(`[components] ${component.name}: npm run ${component.script} (cwd ${component.directory})`);
	// npm prints the child's output as it runs; a failure surfaces through the exit code below.
	const result = spawnSync(npmCommand, ["run", component.script], {
		cwd: component.directory,
		stdio: "inherit",
		env: componentEnv(),
	});

	if (result.error) {
		console.error(`[components] ${component.name}: could not start npm (${result.error.message})`);
		failed += 1;
		continue;
	}

	if (result.status !== 0) {
		console.error(`[components] ${component.name}: npm run ${component.script} exited ${result.status}`);
		failed += 1;
		continue;
	}

	console.log(`[components] ${component.name}: ok`);
}

if (failed > 0) {
	console.error(`[components] ${failed} component check(s) failed`);
	process.exit(1);
}

console.log("[components] all component checks passed");