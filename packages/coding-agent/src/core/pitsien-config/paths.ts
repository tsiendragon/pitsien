import { homedir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { pathsEqual, resolvePath } from "../../utils/paths.ts";
import { PitsienConfigError } from "./errors.ts";

export const PITSIEN_CONFIG_ENV = "PITSIEN_CONFIG_FILE";
export const PITSIEN_CONFIG_SECTION_VERSION = 1;
export const UNIFIED_CONFIG_FORMAT_VERSION = 1;
export const UNIFIED_CONFIG_FILENAME = "config.json";
export const UNIFIED_CONFIG_DIRECTORY = "pitsien";

/** True when agentDir is the default Pi agent directory for homeDir. */
export function isDefaultPitsienAgentDir(agentDir: string, homeDir: string = homedir()): boolean {
	return pathsEqual(resolvePath(agentDir), resolvePath(join(homeDir, ".pi", "agent")));
}

export type ConfigEnvironment = Record<string, string | undefined>;

export interface ConfigPathOptions {
	/** Explicit target path. Takes precedence over environment variables. */
	configPath?: string;
	/** Environment to read at operation time; defaults to process.env. */
	env?: ConfigEnvironment;
	/** Home directory override for isolated fixtures. */
	homeDir?: string;
}

export interface ConfigPaths {
	configPath: string;
	lockPath: string;
}

export interface LegacyConfigPathOptions extends ConfigPathOptions {
	/** Explicit legacy Pi agent directory, equivalent to PI_CODING_AGENT_DIR. */
	agentDir?: string;
	/** Explicit legacy Dashboard file. Useful when its target is unrelated to Pi's agent directory. */
	dashboardPath?: string;
}

export interface LegacyConfigPaths extends ConfigPaths {
	agentDir: string;
	piSettingsPath: string;
	dashboardPath: string;
}

/** Resolve the shared configuration and sidecar lock paths without touching the filesystem. */
export function resolvePitsienConfigPaths(options: ConfigPathOptions = {}): ConfigPaths {
	const configPath = resolveConfigPath(options);
	return { configPath, lockPath: join(dirname(configPath), ".config.lock") };
}

/** Resolve legacy sources; only the target honors PITSIEN_CONFIG_FILE/XDG_CONFIG_HOME. */
export function resolveLegacyConfigPaths(options: LegacyConfigPathOptions = {}): LegacyConfigPaths {
	const env = options.env ?? process.env;
	const homeDir = options.homeDir ?? homedir();
	const agentDir = resolveInputPath(
		options.agentDir ?? env.PI_CODING_AGENT_DIR ?? join(homeDir, ".pi", "agent"),
		homeDir,
	);
	const dashboardPath = resolveInputPath(options.dashboardPath ?? join(homeDir, ".pi", "dashboard.json"), homeDir);
	return {
		...resolvePitsienConfigPaths(options),
		agentDir,
		piSettingsPath: join(agentDir, "settings.json"),
		dashboardPath,
	};
}

function resolveConfigPath(options: ConfigPathOptions): string {
	const env = options.env ?? process.env;
	const homeDir = options.homeDir ?? homedir();
	const explicit = options.configPath ?? env[PITSIEN_CONFIG_ENV];
	if (explicit !== undefined && explicit.trim() !== "") return resolveInputPath(explicit, homeDir);
	if (options.configPath !== undefined) {
		throw new PitsienConfigError("invalid-argument", "configPath must not be empty");
	}
	const xdgConfigHome = env.XDG_CONFIG_HOME;
	const baseDir =
		xdgConfigHome !== undefined && xdgConfigHome.trim() !== "" ? xdgConfigHome : join(homeDir, ".config");
	return join(resolveInputPath(baseDir, homeDir), UNIFIED_CONFIG_DIRECTORY, UNIFIED_CONFIG_FILENAME);
}

function resolveInputPath(path: string, homeDir: string): string {
	const expanded = path === "~" ? homeDir : path.startsWith("~/") ? join(homeDir, path.slice(2)) : path;
	return resolve(expanded);
}
