import { randomUUID } from "node:crypto";
import { type FileHandle, mkdir, open, readFile, rename, stat, unlink, utimes } from "node:fs/promises";
import { hostname } from "node:os";
import { dirname } from "node:path";
import { PitsienConfigError } from "./errors.ts";

export interface LockOptions {
	timeoutMs?: number;
	staleMs?: number;
	heartbeatMs?: number;
}

interface LockHolder {
	token: string;
	pid: number;
	host: string;
}

interface LockSnapshot {
	raw: string;
	holder: LockHolder | undefined;
	mtimeMs: number;
}

interface ConfigLock {
	assertHeld: () => void;
	release: () => Promise<void>;
}

const DEFAULT_TIMEOUT_MS = 5_000;
const DEFAULT_STALE_MS = 30_000;
const DEFAULT_HEARTBEAT_MS = 1_000;

/** Run an action while exclusively holding the shared configuration's sidecar lock. */
export async function withPitsienConfigLock<T>(
	lockPath: string,
	options: LockOptions,
	action: (assertHeld: () => void) => Promise<T>,
): Promise<T> {
	const lock = await acquireLock(lockPath, options);
	try {
		return await action(lock.assertHeld);
	} finally {
		await lock.release();
	}
}

async function acquireLock(lockPath: string, options: LockOptions): Promise<ConfigLock> {
	const timeoutMs = options.timeoutMs ?? DEFAULT_TIMEOUT_MS;
	const staleMs = options.staleMs ?? DEFAULT_STALE_MS;
	const heartbeatMs = options.heartbeatMs ?? DEFAULT_HEARTBEAT_MS;
	const holder: LockHolder = { token: randomUUID(), pid: process.pid, host: hostname() };
	await mkdir(dirname(lockPath), { recursive: true, mode: 0o700 });
	const deadline = Date.now() + timeoutMs;

	for (let attempt = 0; ; attempt += 1) {
		if (await createLock(lockPath, holder)) return lockHandle(lockPath, holder, heartbeatMs);
		const observed = await readLock(lockPath);
		if (observed && isStale(observed, staleMs)) {
			await takeOverStale(lockPath, observed);
			continue;
		}
		if (Date.now() >= deadline) {
			throw new PitsienConfigError("locked", "The unified configuration lock is busy; retry later", lockPath);
		}
		await delay(Math.min(100, 10 + attempt * 10));
	}
}

async function createLock(lockPath: string, holder: LockHolder): Promise<boolean> {
	let handle: FileHandle | undefined;
	try {
		handle = await open(lockPath, "wx", 0o600);
	} catch (error) {
		if (errorCode(error) === "EEXIST") return false;
		throw new PitsienConfigError("io", "Cannot create the unified configuration lock", lockPath);
	}
	try {
		await handle.writeFile(`${JSON.stringify(holder)}\n`, "utf8");
		await handle.sync();
	} finally {
		await handle.close();
	}
	return true;
}

async function readLock(lockPath: string): Promise<LockSnapshot | undefined> {
	let raw: string;
	let mtimeMs: number;
	try {
		const info = await stat(lockPath);
		raw = await readFile(lockPath, "utf8");
		mtimeMs = info.mtimeMs;
	} catch (error) {
		if (errorCode(error) === "ENOENT") return undefined;
		throw new PitsienConfigError("io", "Cannot inspect the unified configuration lock", lockPath);
	}
	let holder: LockHolder | undefined;
	try {
		const value: unknown = JSON.parse(raw);
		if (
			isRecord(value) &&
			typeof value.token === "string" &&
			Number.isInteger(value.pid) &&
			typeof value.host === "string"
		) {
			holder = { token: value.token, pid: value.pid as number, host: value.host };
		}
	} catch {
		// A partially written or corrupt lock is still held until it is stale.
	}
	return { raw, holder, mtimeMs };
}

function isStale(snapshot: LockSnapshot, staleMs: number): boolean {
	if (Date.now() - snapshot.mtimeMs < staleMs) return false;
	if (!snapshot.holder || snapshot.holder.host !== hostname()) return true;
	return !processIsAlive(snapshot.holder.pid);
}

async function takeOverStale(lockPath: string, observed: LockSnapshot): Promise<void> {
	const graveyard = `${lockPath}.stale-${process.pid}-${randomUUID()}`;
	try {
		await rename(lockPath, graveyard);
	} catch (error) {
		if (errorCode(error) === "ENOENT") return;
		throw new PitsienConfigError("io", "Cannot take over the stale unified configuration lock", lockPath);
	}
	const moved = await readLock(graveyard);
	if (moved?.raw !== observed.raw) {
		await rename(graveyard, lockPath).catch(() => {});
		return;
	}
	await unlink(graveyard).catch(() => {});
}

function lockHandle(lockPath: string, holder: LockHolder, heartbeatMs: number): ConfigLock {
	let held = true;
	const heartbeat = setInterval(() => {
		void (async () => {
			const snapshot = await readLock(lockPath);
			if (snapshot?.holder?.token !== holder.token) {
				held = false;
				return;
			}
			const now = new Date();
			await utimes(lockPath, now, now);
		})().catch(() => {
			// assertHeld verifies identity before every write; a failed heartbeat must not delete another holder's lock.
		});
	}, heartbeatMs);
	heartbeat.unref();
	return {
		assertHeld: () => {
			if (!held) throw new PitsienConfigError("unsafe", "The unified configuration lock was displaced", lockPath);
		},
		release: async () => {
			clearInterval(heartbeat);
			if (!held) return;
			held = false;
			const snapshot = await readLock(lockPath);
			if (snapshot?.holder?.token === holder.token) await unlink(lockPath);
		},
	};
}

function processIsAlive(pid: number): boolean {
	try {
		process.kill(pid, 0);
		return true;
	} catch (error) {
		return errorCode(error) === "EPERM";
	}
}

function errorCode(error: unknown): string | undefined {
	return isRecord(error) && typeof error.code === "string" ? error.code : undefined;
}

function isRecord(value: unknown): value is Record<string, unknown> {
	return typeof value === "object" && value !== null && !Array.isArray(value);
}

function delay(ms: number): Promise<void> {
	return new Promise((resolveDelay) => setTimeout(resolveDelay, ms));
}
