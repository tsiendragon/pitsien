/**
 * Where the doctor looks: repository root, agent directory, install root, and the environment
 * variables that decide them.
 *
 * All of it is resolved once from the process environment and can be overridden by flags, so a test
 * can point the doctor at a fixture tree instead of the machine. Nothing here reads secret files:
 * `dashboard.env` is only ever checked for existence and parsed for *names*, never for values.
 */
import { homedir } from "node:os";
import { isAbsolute, join, resolve } from "node:path";

/** The releases layout from the design (§14.1): `~/pi-stack/pitsien/releases/<version>/`. */
export const DEFAULT_INSTALL_ROOT = join(homedir(), "pi-stack", "pitsien");

/**
 * Resolved locations.
 *
 * `piStackRoot` is the directory that holds `releases/`; it is *not* assumed to exist. When it does
 * not, the install check reports "versioned install not enabled" instead of a failure, because that
 * layout arrives in stage E.
 */
export function locations({ repoRoot, agentDir, installRoot, env = process.env }) {
	const agent = agentDir ?? env.PI_CODING_AGENT_DIR?.trim() ?? join(homedir(), ".pi", "agent");
	const stack = installRoot ?? env.PI_STACK_ROOT?.trim() ?? DEFAULT_INSTALL_ROOT;
	return {
		repoRoot: resolve(repoRoot),
		agentDir: isAbsolute(agent) ? agent : resolve(agent),
		installRoot: isAbsolute(stack) ? stack : resolve(stack),
		env,
	};
}

/** The dashboard's own environment files, in the order `backend/env-file.ts` applies them. */
export function dashboardEnvCandidates({ repoRoot, agentDir, env }) {
	const paths = [];
	const explicit = env.PI_DASH_ENV_FILE?.trim();
	if (explicit) paths.push({ path: explicit, reason: "PI_DASH_ENV_FILE", explicit: true });
	paths.push({ path: join(repoRoot, ".env"), reason: "checkout .env" });
	paths.push({ path: join(agentDir, "dashboard.env"), reason: "agent dir dashboard.env" });
	return paths;
}

/** The pi data directories the extensions use, with the variable that moves each one. */
export function dataDirectories({ agentDir, env }) {
	return [
		{ name: "sessions", path: join(agentDir, "sessions"), variable: "PI_CODING_AGENT_DIR" },
		{ name: "traces", path: env.PI_TRACE_DIR?.trim() || join(agentDir, "pi-traces"), variable: "PI_TRACE_DIR" },
		{ name: "timing", path: env.PI_TIMING_DIR?.trim() || join(agentDir, "pi-timing"), variable: "PI_TIMING_DIR" },
		{
			name: "observation archive",
			path: env.PI_OBSERVATION_DIR?.trim() || join(agentDir, "archiv"),
			variable: "PI_OBSERVATION_DIR",
		},
		{ name: "capability ledger", path: join(agentDir, "capability"), variable: "PI_CODING_AGENT_DIR" },
	];
}