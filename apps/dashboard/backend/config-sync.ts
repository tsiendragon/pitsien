/**
 * Typed bridge from the Dashboard backend to the config-sync service.
 *
 * The service lives in `extensions/scripts/config-sync/` (plain ESM + `index.d.mts`) because
 * `extensions/` is an independent project with its own lockfile: a TypeScript copy here would have to
 * be duplicated, and a TypeScript copy there would break the dashboard's `rootDir` (`TS6059`).
 *
 * Every writer of `settings.json` goes through these functions, so all of them share one thing: the
 * cross-process lock, the fingerprint captured under it, the pre-rename re-check and the backup in
 * `<agent dir>/backups/settings-<stamp>.json` that the rollback route already validates.
 */
import {
	backupSettings,
	installPackage,
	mutateSettings,
	readConfigState,
	restoreBackup,
	runPiCommand,
	syncConfig,
	ConfigSyncError,
	type ConfigState,
	type Fingerprints,
	type InstallPackageResult,
	type MutateSettingsResult,
	type PiRunResult,
	type PiRunSpec,
	type SyncConfigResult,
} from '../../../extensions/scripts/config-sync/index.mjs'

export {
	backupSettings,
	installPackage,
	mutateSettings,
	readConfigState,
	restoreBackup,
	runPiCommand,
	syncConfig,
	ConfigSyncError,
}
export type { ConfigState, Fingerprints, InstallPackageResult, MutateSettingsResult, PiRunResult, PiRunSpec, SyncConfigResult }

/**
 * HTTP status for a service error code.
 *
 * A `conflict` is the caller's fault (it acted on a stale read) and a retry with a fresh fingerprint
 * succeeds, so it must not read as a server failure; `locked` is a busy writer (503, retryable);
 * everything else is either bad input (400) or a real 500.
 */
export function statusForError(error: unknown): number {
	const code = error instanceof ConfigSyncError ? error.code : undefined
	switch (code) {
		case 'conflict':
			return 409
		case 'locked':
			return 423
		case 'invalid-request':
		case 'invalid-settings':
		case 'invalid-declaration':
		case 'backup-not-found':
			return 400
		default:
			return 500
	}
}

/** `{error, code, details}` body for a failed service call, so the UI can branch on `code`. */
export function errorBody(error: unknown): { error: string; code?: string; details?: Record<string, unknown> } {
	if (error instanceof ConfigSyncError) {
		return { error: error.message, code: error.code, details: error.details }
	}
	return { error: error instanceof Error ? error.message : String(error) }
}