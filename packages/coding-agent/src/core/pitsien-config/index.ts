/** Shared, Node-only unified configuration storage and explicit legacy migration. */

export { PitsienConfigError, type PitsienConfigErrorCode } from "./errors.ts";
export { type LockOptions, withPitsienConfigLock } from "./lock.ts";
export {
	importPitsienConfigMigration,
	MIGRATION_EXCLUSIONS,
	MIGRATION_REPORT_VERSION,
	type MigrationImportResult,
	type MigrationOptions,
	type MigrationPreview,
	type MigrationSourcePreview,
	previewPitsienConfigMigration,
} from "./migrate.ts";
export {
	type ConfigEnvironment,
	type ConfigPathOptions,
	type ConfigPaths,
	isDefaultPitsienAgentDir,
	type LegacyConfigPathOptions,
	type LegacyConfigPaths,
	PITSIEN_CONFIG_ENV,
	PITSIEN_CONFIG_SECTION_VERSION,
	resolveLegacyConfigPaths,
	resolvePitsienConfigPaths,
	UNIFIED_CONFIG_DIRECTORY,
	UNIFIED_CONFIG_FILENAME,
	UNIFIED_CONFIG_FORMAT_VERSION,
} from "./paths.ts";
export {
	type ConfigReadResult,
	type ConfigRecord,
	createPitsienConfigStore,
	type PitsienConfigDocument,
	type PitsienConfigSection,
	type PitsienConfigSectionName,
	parsePitsienConfigDocument,
	readPitsienConfig,
	readPitsienConfigSection,
	type UnifiedConfigStore,
	type UnifiedConfigStoreOptions,
	updatePitsienConfigSection,
} from "./store.ts";
export { readPitsienConfigSectionSync, updatePitsienConfigSectionSync } from "./sync.ts";
