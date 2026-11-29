/**
 * Error type shared by every configuration-sync operation.
 *
 * The CLI prints `code` so callers (Dashboard, installers, `pitsien doctor`) can branch on the
 * failure class instead of matching message text: `conflict` means another writer changed the file
 * outside this service and the caller must re-read, everything else is a real failure.
 */

/** Failure classes: each one maps to a distinct recovery action for the caller. */
export const ERROR_CODES = Object.freeze({
	// The caller's snapshot is stale: re-read, then retry.
	conflict: "conflict",
	// Could not take the cross-process lock within the timeout.
	locked: "locked",
	// settings.json / extensions.config.json is not what the schema allows.
	invalidSettings: "invalid-settings",
	invalidDeclaration: "invalid-declaration",
	// Bad arguments from the caller (missing path, unknown entry, bad permutation).
	invalidRequest: "invalid-request",
	// File-system failure while reading, backing up or writing.
	io: "io",
	// A delegated `pi install/remove/update` run failed.
	operationFailed: "operation-failed",
	// The referenced backup file is missing or outside the backup directories.
	backupNotFound: "backup-not-found",
});

export class ConfigSyncError extends Error {
	/**
	 * @param {string} code one of {@link ERROR_CODES}
	 * @param {string} message human-readable, shown as-is
	 * @param {Record<string, unknown>} [details] structured context for JSON consumers
	 */
	constructor(code, message, details = {}) {
		super(message);
		this.name = "ConfigSyncError";
		this.code = code;
		this.details = details;
	}
}

/** @param {unknown} error */
export function isConfigSyncError(error) {
	return error instanceof ConfigSyncError;
}

/** Normalize anything thrown into `{code, message, details}` for JSON output. */
export function describeError(error) {
	if (isConfigSyncError(error)) return { code: error.code, message: error.message, details: error.details };
	const code = typeof error === "object" && error !== null && "code" in error ? String(error.code) : "error";
	return { code, message: error instanceof Error ? error.message : String(error), details: {} };
}