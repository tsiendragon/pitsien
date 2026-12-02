import { readFile, stat } from "node:fs/promises";
import { PitsienConfigError } from "./errors.ts";
import { withPitsienConfigLock } from "./lock.ts";
import {
	type LegacyConfigPaths,
	PITSIEN_CONFIG_SECTION_VERSION,
	resolveLegacyConfigPaths,
	UNIFIED_CONFIG_FORMAT_VERSION,
} from "./paths.ts";
import {
	type ConfigRecord,
	createPrivateConfigTemp,
	type PitsienConfigDocument,
	publishConfigExclusive,
} from "./store.ts";

export const MIGRATION_REPORT_VERSION = 1;
export const MIGRATION_EXCLUSIONS = ["pi.lastChangelogVersion", "models.json", "auth.json"] as const;

export interface MigrationSourcePreview {
	path: string;
	present: boolean;
	/** Top-level setting names only, never values. */
	fields: string[];
}

export interface MigrationPreview {
	reportVersion: typeof MIGRATION_REPORT_VERSION;
	targetPath: string;
	targetExists: boolean;
	canImport: boolean;
	pi: MigrationSourcePreview;
	dashboard: MigrationSourcePreview;
	excluded: typeof MIGRATION_EXCLUSIONS;
	warnings: string[];
}

export interface MigrationImportResult extends MigrationPreview {
	outcome: "imported" | "target-exists" | "nothing-to-import";
}

export interface MigrationOptions {
	configPath?: string;
	agentDir?: string;
	dashboardPath?: string;
	homeDir?: string;
	env?: Record<string, string | undefined>;
	timeoutMs?: number;
	staleMs?: number;
	heartbeatMs?: number;
}

interface MigrationPlan {
	preview: MigrationPreview;
	document: PitsienConfigDocument;
}

/** Plan a migration using only source presence, field names and target conflict status. */
export async function previewPitsienConfigMigration(options: MigrationOptions = {}): Promise<MigrationPreview> {
	return (await planMigration(resolveLegacyConfigPaths(options))).preview;
}

/** Import legacy settings into a newly-created target; an existing target is never changed. */
export async function importPitsienConfigMigration(options: MigrationOptions = {}): Promise<MigrationImportResult> {
	const paths = resolveLegacyConfigPaths(options);
	const initial = await previewPitsienConfigMigration(options);
	if (initial.targetExists) return { ...initial, outcome: "target-exists" };
	if (!initial.canImport) return { ...initial, outcome: "nothing-to-import" };

	return withPitsienConfigLock(paths.lockPath, options, async (assertHeld) => {
		const { preview, document } = await planMigration(paths);
		if (preview.targetExists) return { ...preview, outcome: "target-exists" };
		if (!preview.canImport) return { ...preview, outcome: "nothing-to-import" };
		const temporary = await createPrivateConfigTemp(paths.configPath, document);
		assertHeld();
		try {
			await publishConfigExclusive(temporary, paths.configPath);
		} catch (error) {
			if (error instanceof PitsienConfigError && error.code === "target-exists") {
				return { ...preview, targetExists: true, canImport: false, outcome: "target-exists" };
			}
			throw error;
		}
		return { ...preview, outcome: "imported" };
	});
}

async function planMigration(paths: LegacyConfigPaths): Promise<MigrationPlan> {
	const [targetExists, pi, dashboard] = await Promise.all([
		pathExists(paths.configPath),
		readSource(paths.piSettingsPath, "pi"),
		readSource(paths.dashboardPath, "dashboard"),
	]);
	const document: PitsienConfigDocument = { version: UNIFIED_CONFIG_FORMAT_VERSION };
	if (pi.settings !== undefined) {
		const settings = { ...pi.settings };
		delete settings.lastChangelogVersion;
		document.pi = { version: PITSIEN_CONFIG_SECTION_VERSION, settings };
	}
	if (dashboard.settings !== undefined) {
		document.dashboard = { version: PITSIEN_CONFIG_SECTION_VERSION, settings: dashboard.settings };
	}
	return { preview: previewOf(paths, targetExists, document), document };
}

function previewOf(paths: LegacyConfigPaths, targetExists: boolean, document: PitsienConfigDocument): MigrationPreview {
	const pi = document.pi?.settings;
	const dashboard = document.dashboard?.settings;
	const warnings: string[] = [];
	if (isRecord(dashboard?.liveSessions) && isRecord(dashboard.liveSessions.launch)) {
		warnings.push("Review dashboard.liveSessions.launch before switching; its values are not displayed or rewritten");
	}
	return {
		reportVersion: MIGRATION_REPORT_VERSION,
		targetPath: paths.configPath,
		targetExists,
		canImport: !targetExists && (pi !== undefined || dashboard !== undefined),
		pi: sourceSummary(paths.piSettingsPath, pi),
		dashboard: sourceSummary(paths.dashboardPath, dashboard),
		excluded: MIGRATION_EXCLUSIONS,
		warnings,
	};
}

function sourceSummary(path: string, settings: ConfigRecord | undefined): MigrationSourcePreview {
	return {
		path,
		present: settings !== undefined,
		fields: settings === undefined ? [] : Object.keys(settings).sort(),
	};
}

async function readSource(path: string, section: "pi" | "dashboard"): Promise<{ settings: ConfigRecord | undefined }> {
	let source: string;
	try {
		source = await readFile(path, "utf8");
	} catch (error) {
		if (errorCode(error) === "ENOENT") return { settings: undefined };
		throw new PitsienConfigError("io", `Cannot read legacy ${section} configuration`, path);
	}
	let parsed: unknown;
	try {
		parsed = JSON.parse(stripBom(source));
	} catch {
		throw new PitsienConfigError("invalid-source", `Legacy ${section} configuration is not valid JSON`, path);
	}
	if (!isRecord(parsed)) {
		throw new PitsienConfigError("invalid-source", `Legacy ${section} configuration must be a JSON object`, path);
	}
	return { settings: parsed };
}

async function pathExists(path: string): Promise<boolean> {
	try {
		await stat(path);
		return true;
	} catch (error) {
		if (errorCode(error) === "ENOENT") return false;
		throw new PitsienConfigError("io", "Cannot inspect the unified configuration target", path);
	}
}

function stripBom(value: string): string {
	return value.charCodeAt(0) === 0xfeff ? value.slice(1) : value;
}

function isRecord(value: unknown): value is ConfigRecord {
	return typeof value === "object" && value !== null && !Array.isArray(value);
}

function errorCode(error: unknown): string | undefined {
	return typeof error === "object" && error !== null && "code" in error && typeof error.code === "string"
		? error.code
		: undefined;
}
