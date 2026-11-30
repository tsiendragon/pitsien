/**
 * Checks about where data lives and which environment file wins.
 *
 * The environment order is not a convention the doctor invents: the dashboard loads its env files in
 * exactly this sequence (`apps/dashboard/backend/env-file.ts`: `PI_DASH_ENV_FILE`, then the checkout
 * `.env`, then `<agent dir>/dashboard.env`) and never overrides a variable that is already set. A
 * value set in the wrong file therefore does not fail — it silently loses to the earlier file, which
 * is the failure this check reports.
 *
 * Secret handling is deliberate and narrow: the env files are read for *names* only, so the check can
 * say "OPENAI_API_KEY comes from dashboard.env" without ever putting a value into the report. Nothing
 * in this module returns a value from those files, and the JSON report has no field that could hold
 * one.
 */
import { readFileSync } from "node:fs";

import { PASS, SKIP, WARN, present, result } from "./util.mjs";
import { dashboardEnvCandidates, dataDirectories } from "./paths.mjs";

/** `KEY=value` lines reduced to their keys; blank lines and `#` comments are skipped. */
export function envFileKeys(text) {
	const keys = [];
	for (const rawLine of text.split(/\r?\n/)) {
		const line = rawLine.trim();
		if (!line || line.startsWith("#")) continue;
		const body = line.startsWith("export ") ? line.slice("export ".length).trim() : line;
		const equals = body.indexOf("=");
		if (equals <= 0) continue;
		const key = body.slice(0, equals).trim();
		if (/^[A-Za-z_][A-Za-z0-9_]*$/.test(key)) keys.push(key);
	}
	return keys;
}

/** Which env file each variable would come from, given the load order and the live environment. */
export function resolveEnvOrder({ repoRoot, agentDir, env }) {
	const files = [];
	const seen = new Set();
	for (const candidate of dashboardEnvCandidates({ repoRoot, agentDir, env })) {
		const exists = present(candidate.path);
		let keys = [];
		if (exists) {
			try {
				keys = envFileKeys(readFileSync(candidate.path, "utf8"));
			} catch {
				keys = [];
			}
		}
		const wins = [];
		const shadows = [];
		for (const key of keys) {
			if (env[key] !== undefined && env[key] !== "") {
				if (seen.has(key)) shadows.push(key);
				continue;
			}
			if (seen.has(key)) shadows.push(key);
			else wins.push(key);
			seen.add(key);
		}
		files.push({
			path: candidate.path,
			reason: candidate.reason,
			exists,
			keyCount: keys.length,
			wins,
			shadows,
			explicit: candidate.explicit === true,
		});
	}
	return files;
}

/** The env-file load order and the data directories the extensions resolve. */
export function checkEnvironment(locations) {
	const results = [];
	const files = resolveEnvOrder(locations);

	const existing = files.filter((file) => file.exists);
	const explicitMissing = files.find((file) => file.explicit && !file.exists);
	const order = existing.map((file) => file.path).join(" -> ");

	if (explicitMissing) {
		results.push(
			result("env.file", "Dashboard env files", WARN, `PI_DASH_ENV_FILE=${explicitMissing.path} does not exist`, {
				hint: "unset PI_DASH_ENV_FILE or create the file; the dashboard logs this as an error at startup",
				data: { files: files.map(publicEnvFile) },
			}),
		);
	} else if (existing.length === 0) {
		results.push(
			result("env.file", "Dashboard env files", SKIP, "no env file present (PI_DASH_ENV_FILE unset, no .env, no dashboard.env)", {
				data: { files: files.map(publicEnvFile) },
			}),
		);
	} else {
		results.push(
			result("env.file", "Dashboard env files", PASS, `load order: ${order}`, {
				data: { files: files.map(publicEnvFile) },
			}),
		);
	}

	const shadowed = files.filter((file) => file.shadows.length > 0);
	if (shadowed.length > 0) {
		results.push(
			result(
				"env.shadowed",
				"Shadowed env variables",
				WARN,
				shadowed
					.map((file) => `${file.path}: ${file.shadows.join(", ")} set earlier in the order and ignored`)
					.join("; "),
				{
					hint: "keep a variable in one file only; the earlier file (PI_DASH_ENV_FILE, then .env, then dashboard.env) wins",
					data: { shadowed: shadowed.map((file) => ({ path: file.path, keys: file.shadows })) },
				},
			),
		);
	} else if (existing.length > 0) {
		results.push(result("env.shadowed", "Shadowed env variables", PASS, "no variable is set by two env files"));
	}

	const directories = dataDirectories(locations);
	const missing = directories.filter((entry) => !present(entry.path));
	const overridden = directories.filter((entry) => !entry.path.startsWith(locations.agentDir));
	results.push(
		result(
			"env.data-dirs",
			"Data directories",
			missing.length === 0 ? PASS : WARN,
			missing.length === 0
				? `${String(directories.length)} data directories present${overridden.length > 0 ? `, ${String(overridden.length)} moved out of the agent dir` : ""}`
				: `not created yet: ${missing.map((entry) => `${entry.name} (${entry.variable})`).join(", ")}`,
			{
				hint: missing.length === 0 ? undefined : "these appear on first use; a missing one only means the feature has not run here",
				data: {
					directories: directories.map((entry) => ({
						name: entry.name,
						path: entry.path,
						variable: entry.variable,
						present: present(entry.path),
					})),
				},
			},
		),
	);

	const cwd = process.cwd();
	const stackRoot = locations.installRoot.startsWith(cwd) || cwd.startsWith(locations.installRoot);
	results.push(
		result(
			"env.cwd",
			"Working directory",
			stackRoot ? WARN : PASS,
			stackRoot ? `cwd ${cwd} is inside the install root ${locations.installRoot}` : `cwd ${cwd} is outside the install root`,
			{
				hint: stackRoot ? "run pi and the dashboard from the install root or from a checkout, not from inside it" : undefined,
			},
		),
	);

	return results;
}

/** An env file as the report shows it: path, why it was considered, and variable names. */
function publicEnvFile(file) {
	return { path: file.path, reason: file.reason, exists: file.exists, variables: file.wins.length };
}
