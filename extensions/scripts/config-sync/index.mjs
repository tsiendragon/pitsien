/**
 * Public entry point of the configuration-sync service.
 *
 * Callers (the CLI rewrite, the Dashboard routes, tests) import from here and never from the individual
 * modules, so the internal split — lock, fingerprint, declaration, service — stays free to change. The
 * error type and its codes are re-exported because every caller branches on `code`, not on messages.
 */

export { ERROR_CODES, ConfigSyncError, describeError, isConfigSyncError } from "./errors.mjs";
export { configLockPath, acquireConfigLock, withConfigLock, readLockInfo } from "./lock.mjs";
export { captureFingerprints, changedFingerprintNames, fileFingerprint, fingerprintOfBytes, sameFingerprints } from "./fingerprint.mjs";
export {
	planSync,
	readDeclarationDocument,
	readSettingsDocument,
	sameJsonValue,
	validateDeclaration,
} from "./declaration.mjs";
export {
	backupSettings,
	installPackage,
	mutateSettings,
	planConfigSync,
	readConfigState,
	restoreBackup,
	runPiCommand,
	summarizePlan,
	syncConfig,
} from "./service.mjs";