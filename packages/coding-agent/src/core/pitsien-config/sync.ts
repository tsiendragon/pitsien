/** Synchronous section updates for Pi's existing synchronous settings storage contract. */

import { randomUUID } from "node:crypto";
import {
	chmodSync,
	closeSync,
	existsSync,
	fsyncSync,
	mkdirSync,
	openSync,
	readFileSync,
	renameSync,
	rmSync,
	statSync,
	utimesSync,
	writeFileSync,
} from "node:fs";
import { hostname } from "node:os";
import { dirname } from "node:path";
import { PitsienConfigError } from "./errors.ts";
import { PITSIEN_CONFIG_SECTION_VERSION, resolvePitsienConfigPaths, UNIFIED_CONFIG_FORMAT_VERSION } from "./paths.ts";
import { type PitsienConfigDocument, type PitsienConfigSection, parsePitsienConfigDocument } from "./store.ts";

export interface SyncConfigUpdate {
	document: PitsienConfigDocument;
	settings: Record<string, unknown> | undefined;
}

/** Read a section without creating its file, parent directory, or lock. */
export function readPitsienConfigSectionSync(
	configPath: string,
	section: "pi" | "dashboard",
): PitsienConfigSection | undefined {
	if (!existsSync(configPath)) return undefined;
	return parsePitsienConfigDocument(readFileSync(configPath, "utf8"), configPath)[section];
}

/** Update one section under the same sidecar lock as the asynchronous public store. */
export function updatePitsienConfigSectionSync(
	configPath: string,
	section: "pi" | "dashboard",
	mutate: (settings: Record<string, unknown> | undefined) => Record<string, unknown> | undefined,
): SyncConfigUpdate {
	const { lockPath } = resolvePitsienConfigPaths({ configPath });
	return withSyncLock(lockPath, () => updateSectionWhileLocked(configPath, section, mutate));
}

function updateSectionWhileLocked(
	configPath: string,
	section: "pi" | "dashboard",
	mutate: (settings: Record<string, unknown> | undefined) => Record<string, unknown> | undefined,
): SyncConfigUpdate {
	const before = existsSync(configPath) ? readFileSync(configPath, "utf8") : undefined;
	const document: PitsienConfigDocument =
		before === undefined
			? { version: UNIFIED_CONFIG_FORMAT_VERSION }
			: parsePitsienConfigDocument(before, configPath);
	const previous = document[section];
	const settings = mutate(previous?.settings);
	if (settings === undefined) return { document, settings: undefined };
	const nextDocument: PitsienConfigDocument = {
		...document,
		[section]: { version: PITSIEN_CONFIG_SECTION_VERSION, settings },
	};
	const temporary = `${configPath}.tmp-${process.pid}-${randomUUID()}`;
	try {
		mkdirSync(dirname(configPath), { recursive: true, mode: 0o700 });
		const descriptor = openSync(temporary, "wx", 0o600);
		try {
			writeFileSync(descriptor, `${JSON.stringify(nextDocument, null, 2)}\n`, "utf8");
			fsyncSync(descriptor);
		} finally {
			closeSync(descriptor);
		}
		const current = existsSync(configPath) ? readFileSync(configPath, "utf8") : undefined;
		if (current !== before) {
			throw new PitsienConfigError("conflict", "Unified configuration changed during the update; retry", configPath);
		}
		renameSync(temporary, configPath);
		chmodSync(configPath, 0o600);
	} catch (error) {
		rmSync(temporary, { force: true });
		throw error;
	}
	return { document: nextDocument, settings };
}

function withSyncLock<T>(lockPath: string, action: () => T): T {
	const token = randomUUID();
	const holder = { token, pid: process.pid, host: hostname() };
	const raw = `${JSON.stringify(holder)}\n`;
	mkdirSync(dirname(lockPath), { recursive: true, mode: 0o700 });
	const deadline = Date.now() + 5_000;
	for (let attempt = 0; ; attempt += 1) {
		if (tryCreateLock(lockPath, raw)) {
			const now = new Date();
			utimesSync(lockPath, now, now);
			return runWithLockCleanup(lockPath, raw, action);
		}
		takeOverStaleSync(lockPath);
		if (Date.now() >= deadline) {
			throw new PitsienConfigError("locked", "The unified configuration lock is busy; retry later", lockPath);
		}
		sleep(Math.min(100, 10 + attempt * 10));
	}
}

/** Run the locked action, then release the lock without masking the action's own outcome. */
function runWithLockCleanup<T>(lockPath: string, raw: string, action: () => T): T {
	const outcome = captureOutcome(action);
	try {
		releaseSyncLock(lockPath, raw);
	} catch (releaseError) {
		if (!outcome.ok) {
			throw new AggregateError(
				[outcome.error, releaseError],
				"The unified configuration update and lock release both failed",
			);
		}
		throw releaseError;
	}
	if (!outcome.ok) throw outcome.error;
	return outcome.value;
}

function captureOutcome<T>(action: () => T): { ok: true; value: T } | { ok: false; error: unknown } {
	try {
		return { ok: true, value: action() };
	} catch (error) {
		return { ok: false, error };
	}
}

/** Remove the sidecar lock only while it still carries our token; an already-removed lock is fine. */
function releaseSyncLock(lockPath: string, raw: string): void {
	try {
		if (readFileSync(lockPath, "utf8") === raw) rmSync(lockPath);
	} catch (error) {
		if (errorCode(error) !== "ENOENT") throw error;
	}
}

function tryCreateLock(lockPath: string, raw: string): boolean {
	try {
		const descriptor = openSync(lockPath, "wx", 0o600);
		try {
			writeFileSync(descriptor, raw, "utf8");
			fsyncSync(descriptor);
		} finally {
			closeSync(descriptor);
		}
		return true;
	} catch (error) {
		if (errorCode(error) === "EEXIST") return false;
		throw error;
	}
}

function takeOverStaleSync(lockPath: string): void {
	try {
		const info = statSync(lockPath);
		if (Date.now() - info.mtimeMs < 30_000) return;
		const raw = readFileSync(lockPath, "utf8");
		if (lockHolderAlive(raw)) return;
		const graveyard = `${lockPath}.stale-${process.pid}-${randomUUID()}`;
		renameSync(lockPath, graveyard);
		if (readFileSync(graveyard, "utf8") === raw) rmSync(graveyard);
		else renameSync(graveyard, lockPath);
	} catch (error) {
		if (errorCode(error) !== "ENOENT") throw error;
	}
}

function lockHolderAlive(raw: string): boolean {
	try {
		const value: unknown = JSON.parse(raw);
		if (typeof value !== "object" || value === null || !("pid" in value) || !("host" in value)) return false;
		if (value.host !== hostname() || typeof value.pid !== "number" || !Number.isInteger(value.pid)) return false;
		process.kill(value.pid, 0);
		return true;
	} catch (error) {
		return errorCode(error) === "EPERM";
	}
}

function sleep(ms: number): void {
	Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, ms);
}

function errorCode(error: unknown): string | undefined {
	return typeof error === "object" && error !== null && "code" in error && typeof error.code === "string"
		? error.code
		: undefined;
}
