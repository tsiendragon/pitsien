import { createHash, randomUUID } from "node:crypto";
import { chmod, type FileHandle, link, mkdir, open, readFile, rename, unlink } from "node:fs/promises";
import { dirname } from "node:path";
import { PitsienConfigError } from "./errors.ts";
import { type LockOptions, withPitsienConfigLock } from "./lock.ts";
import { PITSIEN_CONFIG_SECTION_VERSION, resolvePitsienConfigPaths, UNIFIED_CONFIG_FORMAT_VERSION } from "./paths.ts";

export type PitsienConfigSectionName = "pi" | "dashboard";
export type ConfigRecord = Record<string, unknown>;

export interface PitsienConfigSection {
	version: number;
	settings: ConfigRecord;
}

export interface PitsienConfigDocument {
	version: number;
	pi?: PitsienConfigSection;
	dashboard?: PitsienConfigSection;
	/** Future application-owned top-level sections survive locked updates unchanged. */
	[key: string]: unknown;
}

export type ConfigReadResult =
	| { kind: "absent"; path: string }
	| { kind: "present"; path: string; document: PitsienConfigDocument };

export interface UnifiedConfigStoreOptions extends LockOptions {
	configPath?: string;
	lockPath?: string;
}

export interface UnifiedConfigStore {
	readonly path: string;
	read: () => Promise<ConfigReadResult>;
	readSection: (section: PitsienConfigSectionName) => Promise<PitsienConfigSection | undefined>;
	updateSection: (
		section: PitsienConfigSectionName,
		mutate: (settings: ConfigRecord | undefined) => ConfigRecord | undefined | Promise<ConfigRecord | undefined>,
	) => Promise<PitsienConfigSection | undefined>;
}

/** Create a file-backed store. Paths stay explicit or resolved by the caller's factory. */
export function createPitsienConfigStore(
	options: UnifiedConfigStoreOptions & { configPath: string },
): UnifiedConfigStore {
	return {
		path: options.configPath,
		read: () => readPitsienConfig(options.configPath),
		readSection: (section) => readPitsienConfigSection(options.configPath, section),
		updateSection: (section, mutate) => updatePitsienConfigSection(section, mutate, options),
	};
}

/** Read the full document; absent means no opt-in and does not create directories or files. */
export async function readPitsienConfig(path: string): Promise<ConfigReadResult> {
	const source = await readOptionalFile(path);
	return source === undefined
		? { kind: "absent", path }
		: { kind: "present", path, document: parseDocument(source, path) };
}

/** Return one section, or undefined when neither the file nor section exists. */
export async function readPitsienConfigSection(
	path: string,
	section: PitsienConfigSectionName,
): Promise<PitsienConfigSection | undefined> {
	const result = await readPitsienConfig(path);
	return result.kind === "absent" ? undefined : result.document[section];
}

/** Re-read, mutate and replace only one section while holding the cross-process lock. */
export async function updatePitsienConfigSection(
	section: PitsienConfigSectionName,
	mutate: (settings: ConfigRecord | undefined) => ConfigRecord | undefined | Promise<ConfigRecord | undefined>,
	options: UnifiedConfigStoreOptions & { configPath: string },
): Promise<PitsienConfigSection | undefined> {
	const lockPath = options.lockPath ?? resolvePitsienConfigPaths({ configPath: options.configPath }).lockPath;
	return withPitsienConfigLock(lockPath, options, async (assertHeld) => {
		const before = await readOptionalFile(options.configPath);
		const document = before === undefined ? emptyDocument() : parseDocument(before, options.configPath);
		const previous = document[section];
		const settings = await mutate(previous?.settings);
		if (settings === undefined) return previous;
		assertRecord(settings, "Section mutators must return a JSON object or undefined");
		assertJsonValue(settings, "Section settings");
		const next: PitsienConfigSection = { version: PITSIEN_CONFIG_SECTION_VERSION, settings };
		await replaceDocument(options.configPath, { ...document, [section]: next }, before, assertHeld);
		return next;
	});
}

/** Parse and validate only structural/version boundaries; application settings remain application-owned. */
export function parsePitsienConfigDocument(source: string, path = "unified config"): PitsienConfigDocument {
	return parseDocument(source, path);
}

/** Create an exclusively-owned temporary file containing a private, serialized JSON document. */
export async function createPrivateConfigTemp(path: string, document: PitsienConfigDocument): Promise<string> {
	validateDocument(document, path);
	await mkdir(dirname(path), { recursive: true, mode: 0o700 });
	const temporary = `${path}.tmp-${process.pid}-${randomUUID()}`;
	let handle: FileHandle | undefined;
	try {
		handle = await open(temporary, "wx", 0o600);
		await handle.writeFile(serializeDocument(document), "utf8");
		await handle.sync();
		await handle.close();
		return temporary;
	} catch (error) {
		await handle?.close().catch(() => {});
		await unlink(temporary).catch(() => {});
		if (error instanceof PitsienConfigError) throw error;
		throw new PitsienConfigError("io", "Cannot prepare the unified configuration file", path);
	}
}

/** Publish a prepared file without replacing any existing target, even if one appears concurrently. */
export async function publishConfigExclusive(temporary: string, path: string): Promise<void> {
	try {
		await link(temporary, path);
	} catch (error) {
		if (errorCode(error) === "EEXIST") {
			throw new PitsienConfigError(
				"target-exists",
				"Unified configuration already exists; nothing was imported",
				path,
			);
		}
		throw new PitsienConfigError("io", "Cannot create the unified configuration without overwriting it", path);
	} finally {
		await unlink(temporary).catch(() => {});
	}
	await syncDirectory(dirname(path));
}

async function replaceDocument(
	path: string,
	document: PitsienConfigDocument,
	before: string | undefined,
	assertHeld: () => void,
): Promise<void> {
	const temporary = await createPrivateConfigTemp(path, document);
	try {
		const current = await readOptionalFile(path);
		if (fingerprint(current) !== fingerprint(before)) {
			throw new PitsienConfigError("conflict", "Unified configuration changed during the update; retry", path);
		}
		assertHeld();
		await rename(temporary, path);
		await chmod(path, 0o600);
	} catch (error) {
		await unlink(temporary).catch(() => {});
		throw error;
	}
	await syncDirectory(dirname(path));
}

function parseDocument(source: string, path: string): PitsienConfigDocument {
	let parsed: unknown;
	try {
		parsed = JSON.parse(stripBom(source));
	} catch {
		throw new PitsienConfigError("invalid-config", "Unified configuration is not valid JSON", path);
	}
	validateDocument(parsed, path);
	return parsed as PitsienConfigDocument;
}

function validateDocument(value: unknown, path: string): asserts value is PitsienConfigDocument {
	assertRecord(value, "Unified configuration must be a JSON object", path);
	if (value.version !== UNIFIED_CONFIG_FORMAT_VERSION) {
		throw new PitsienConfigError("invalid-config", "Unsupported unified configuration format version", path);
	}
	for (const section of ["pi", "dashboard"] as const) {
		const valueAtSection = value[section];
		if (valueAtSection === undefined) continue;
		assertRecord(valueAtSection, `Unified ${section} section must be an object`, path);
		if (valueAtSection.version !== PITSIEN_CONFIG_SECTION_VERSION) {
			throw new PitsienConfigError("invalid-config", `Unsupported unified ${section} section version`, path);
		}
		assertRecord(valueAtSection.settings, `Unified ${section} settings must be an object`, path);
	}
}

function emptyDocument(): PitsienConfigDocument {
	return { version: UNIFIED_CONFIG_FORMAT_VERSION };
}

function serializeDocument(document: PitsienConfigDocument): string {
	return `${JSON.stringify(document, null, 2)}\n`;
}

async function readOptionalFile(path: string): Promise<string | undefined> {
	try {
		return await readFile(path, "utf8");
	} catch (error) {
		if (errorCode(error) === "ENOENT") return undefined;
		throw new PitsienConfigError("io", "Cannot read the unified configuration", path);
	}
}

function fingerprint(source: string | undefined): string | undefined {
	return source === undefined ? undefined : createHash("sha256").update(source).digest("hex");
}

function stripBom(value: string): string {
	return value.charCodeAt(0) === 0xfeff ? value.slice(1) : value;
}

function assertRecord(value: unknown, message: string, path?: string): asserts value is ConfigRecord {
	if (typeof value !== "object" || value === null || Array.isArray(value)) {
		throw new PitsienConfigError(path ? "invalid-config" : "invalid-argument", message, path);
	}
}

function assertJsonValue(value: unknown, name: string): void {
	if (value === undefined || (typeof value === "number" && !Number.isFinite(value))) {
		throw new PitsienConfigError("invalid-argument", `${name} must contain only JSON values`);
	}
	if (Array.isArray(value)) {
		for (const entry of value) assertJsonValue(entry, name);
	} else if (typeof value === "object" && value !== null) {
		for (const [key, entry] of Object.entries(value)) {
			if (entry === undefined) {
				throw new PitsienConfigError("invalid-argument", `${name}.${key} cannot be undefined`);
			}
			assertJsonValue(entry, name);
		}
	}
}

async function syncDirectory(path: string): Promise<void> {
	let handle: FileHandle | undefined;
	try {
		handle = await open(path, "r");
		await handle.sync();
	} catch {
		// Directory fsync is unavailable on some supported platforms; rename/link remain atomic there.
	} finally {
		await handle?.close();
	}
}

function errorCode(error: unknown): string | undefined {
	return typeof error === "object" && error !== null && "code" in error && typeof error.code === "string"
		? error.code
		: undefined;
}
