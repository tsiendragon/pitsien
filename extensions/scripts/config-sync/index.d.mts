/**
 * Hand-written types for `index.mjs`.
 *
 * Why a declaration file instead of TypeScript sources: the Dashboard is type-checked by its own
 * `tsc -p backend/tsconfig.json`, whose `rootDir` is the dashboard directory. A `.ts` copy in
 * `extensions/` would fail with `TS6059`; a `.mjs` implementation plus this `.d.mts` is emitted by
 * nothing and type-checks cleanly from the Dashboard. Keep the exported names in sync with
 * `index.mjs` — `test/config-sync-declaration.test.mjs` fails when they drift.
 */

export type ConfigSyncErrorCode =
	| "conflict"
	| "locked"
	| "invalid-settings"
	| "invalid-declaration"
	| "invalid-request"
	| "io"
	| "operation-failed"
	| "backup-not-found";

export const ERROR_CODES: {
	readonly conflict: "conflict";
	readonly locked: "locked";
	readonly invalidSettings: "invalid-settings";
	readonly invalidDeclaration: "invalid-declaration";
	readonly invalidRequest: "invalid-request";
	readonly io: "io";
	readonly operationFailed: "operation-failed";
	readonly backupNotFound: "backup-not-found";
};

export class ConfigSyncError extends Error {
	constructor(code: ConfigSyncErrorCode | string, message: string, details?: Record<string, unknown>);
	readonly code: ConfigSyncErrorCode | string;
	readonly details: Record<string, unknown>;
}

export function isConfigSyncError(error: unknown): error is ConfigSyncError;

export function describeError(error: unknown): {
	code: string;
	message: string;
	details: Record<string, unknown>;
};

/** Fingerprints of the two documents the service owns; `null` means the file does not exist. */
export interface Fingerprints {
	settings: string | null;
	extensionConfig: string | null;
}

export interface BackupInfo {
	/** `<agent dir>/backups/settings-<stamp>.json`, the shape the Dashboard's rollback route accepts. */
	settingsPath: string;
	/** Declaration copy for the same operation, or `null` for settings-only writes. */
	configPath: string | null;
	hadSettings: boolean;
	operation: string;
	/** Set when the file that was backed up was not parsable and had to be replaced anyway. */
	malformed?: boolean;
}

export interface QuarantineInfo {
	directory: string;
	moved: { from: string; to: string }[];
}

export interface SyncPlanSummary {
	packageAdds: unknown[];
	packageUpdates: unknown[];
	extensionAdds: unknown[];
	extensionMoves: { from: string; to: string; label: string }[];
	overrideMoves: { from: string; to: string }[];
	unmanagedPackages: unknown[];
	unmanagedExtensions: unknown[];
	prunedPackages: unknown[];
	prunedExtensions: unknown[];
	preservedOverrides: string[];
	autoExtensionRemovals: string[];
}
/** The declaration planner's plan, extended with what happens to undeclared entries. */
export interface SyncPlan {
	agentDir: string;
	configPath: string;
	settingsPath: string;
	settings: Record<string, unknown>;
	declaration: Record<string, unknown>;
	desiredPackages: { source: string; autoload: boolean }[];
	desiredExtensions: string[];
	preservedOverrides: string[];
	orderedExtensions: { absolute: string; label: string }[];
	packageAdds: unknown[];
	packageUpdates: unknown[];
	extensionAdds: unknown[];
	/** Declared packages whose entry exists at a different path (e.g. after an install moved the sources). */
	extensionMoves: { from: string; to: string; label: string }[];
	/** Allow-list overrides rewritten to a moved source, keeping their verdict. */
	overrideMoves: { from: string; to: string }[];
	unmanagedPackages: unknown[];
	unmanagedExtensions: string[];
	prunedPackages: unknown[];
	prunedExtensions: string[];
	autoExtensionRemovals: { name: string; path: string }[];
	nextSettings: Record<string, unknown>;
	changed: boolean;
}

export interface ConfigTarget {
	agentDir: string;
	configPath?: string;
	/** Lock wait before the operation reports `locked`. */
	timeoutMs?: number;
	/** Heartbeat age after which a dead holder's lock may be taken over. */
	staleMs?: number;
}

export interface SyncConfigOptions extends ConfigTarget {
	repoRoot?: string;
	env?: Record<string, string | undefined>;
	/** Remove entries that only exist in `settings.json`. Off unless explicitly requested. */
	pruneUnmanaged?: boolean;
	expectedFingerprint?: Fingerprints | null;
	now?: Date;
}

export interface SyncConfigResult {
	changed: boolean;
	agentDir: string;
	configPath: string;
	settingsPath: string;
	plan: SyncPlanSummary;
	backup: BackupInfo | null;
	quarantine: QuarantineInfo | null;
	fingerprints: Fingerprints;
}

export function syncConfig(options: SyncConfigOptions): Promise<SyncConfigResult>;

export interface MutateSettingsOptions {
	agentDir: string;
	/** Return the next document, or `undefined` to skip the write (no backup, no fingerprint change). */
	mutate: (settings: Record<string, unknown>) => Record<string, unknown> | undefined;
	/** Fingerprint of `settings.json` from an earlier read; a mismatch is `conflict` and writes nothing. */
	expectedFingerprint?: string | null;
	/** Treat a malformed document as empty and rewrite it (the backup keeps the broken bytes). */
	allowMalformedSettings?: boolean;
	operation?: string;
	timeoutMs?: number;
	staleMs?: number;
	now?: Date;
}

export function backupSettings(options: {
	agentDir: string;
	configPath?: string;
	operation?: string;
	timeoutMs?: number;
	staleMs?: number;
	now?: Date;
}): Promise<BackupInfo>;

export interface MutateSettingsResult {
	changed: boolean;
	settingsPath: string;
	backup: BackupInfo | null;
	settings: Record<string, unknown>;
	fingerprint: string | null;
}

export function mutateSettings(options: MutateSettingsOptions): Promise<MutateSettingsResult>;

export interface PiRunSpec {
	command: string;
	args: string[];
	env: Record<string, string | undefined>;
	cwd: string;
	timeoutMs: number;
}

export interface PiRunResult {
	code: number | null;
	stdout: string;
	stderr: string;
}

export interface InstallPackageOptions extends ConfigTarget {
	action?: "install" | "remove" | "update";
	source: string;
	expectedFingerprint?: Fingerprints | null;
	/** Defaults to `PI_BIN` or `pi`. */
	command?: string;
	/** Replaces the default child runner; it is always called with the lock held. */
	run?: (spec: PiRunSpec) => Promise<PiRunResult>;
	childTimeoutMs?: number;
	now?: Date;
}

export interface InstallPackageResult {
	action: string;
	source: string;
	code: number;
	backup: BackupInfo;
	changed: string[];
	fingerprints: Fingerprints;
	/** Tail of the child process stdout (`pi install|remove`), empty when it printed nothing. */
	stdout: string;
	/** Tail of the child process stderr, empty when it printed nothing. */
	stderr: string;
}

export function installPackage(options: InstallPackageOptions): Promise<InstallPackageResult>;

/** Run `pi` without a shell or config lock; the caller owns operation locking. */
export function runPiCommand(spec: PiRunSpec): Promise<PiRunResult>;

export interface RestoreBackupOptions {
	agentDir: string;
	/** Must be a `settings-*.json` inside `<agent dir>/backups`. */
	backupPath: string;
	expectedFingerprint?: string | null;
	timeoutMs?: number;
	staleMs?: number;
	now?: Date;
}

export interface RestoreBackupResult {
	settingsPath: string;
	restoredFrom: string;
	backup: BackupInfo;
	settings: Record<string, unknown>;
	fingerprint: string | null;
}

export function restoreBackup(options: RestoreBackupOptions): Promise<RestoreBackupResult>;

export interface ConfigState {
	agentDir: string;
	configPath: string;
	settingsPath: string;
	fingerprints: Fingerprints;
	/** Who holds the lock right now, so a page can explain a `locked` answer. `null` = free. */
	lock: { path: string; holder: Record<string, unknown> | null; heartbeatMs: number } | null;
}

export function readConfigState(options: { agentDir: string; configPath?: string }): Promise<ConfigState>;

export function planConfigSync(options: {
	agentDir: string;
	configPath?: string;
	repoRoot?: string;
	env?: Record<string, string | undefined>;
	pruneUnmanaged?: boolean;
}): SyncPlan;

export function summarizePlan(plan: SyncPlan | Record<string, unknown>): SyncPlanSummary;

export function captureFingerprints(
	agentDir: string,
	options?: { configPath?: string },
): Promise<Fingerprints>;

export function fileFingerprint(path: string): Promise<string | null>;

export function fingerprintOfBytes(bytes: Uint8Array): string;

export function sameFingerprints(left: Fingerprints | null | undefined, right: Fingerprints | null | undefined): boolean;

export function changedFingerprintNames(
	expected: Fingerprints | null | undefined,
	actual: Fingerprints | null | undefined,
): string[];

export function configLockPath(agentDir: string): string;

export interface LockHandle {
	lockPath: string;
	info: {
		token: string;
		pid: number;
		host: string;
		startedAt: string;
		operation: string;
	};
	readonly held: boolean;
	assertHeld(): void;
	release(): Promise<void>;
}

export interface LockOptions {
	agentDir: string;
	lockPath?: string;
	operation?: string;
	timeoutMs?: number;
	staleMs?: number;
	heartbeatMs?: number;
}

export function acquireConfigLock(options: LockOptions): Promise<LockHandle>;

export function withConfigLock<T>(options: LockOptions, action: (lock: LockHandle) => Promise<T> | T): Promise<T>;

export function readLockInfo(lockPath: string): Promise<{
	path: string;
	raw: string;
	info: Record<string, unknown> | undefined;
	mtimeMs: number;
} | null>;

export function readSettingsDocument(settingsPath: string): Record<string, unknown>;

export function readDeclarationDocument(configPath: string): Record<string, unknown>;

export function validateDeclaration(declaration: Record<string, unknown>): void;

export function sameJsonValue(left: unknown, right: unknown): boolean;