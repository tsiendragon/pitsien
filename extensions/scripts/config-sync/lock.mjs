/**
 * Cross-process lock for the configuration-sync service.
 *
 * Two writers must never read-modify-write `settings.json` at the same time — in different processes as
 * well as in one. The primitive is a single file, `<agent dir>/config-sync.lock`, created with
 * `open(path, "wx")`: exclusive create is atomic on local filesystems and on NFSv4, so it needs no lock
 * daemon. `flock` would be Linux-only and does not survive the NFS write-back cache; a pid plus a
 * heartbeat file works on every filesystem the agent directory is stored on.
 *
 * The file names its holder (`pid`, `host`, `startedAt`, `operation`, `token`) and the holder refreshes
 * the file's `mtime` while it works. A lock left behind by a killed process is consequently taken over
 * only when the heartbeat is older than `staleMs` *and* the pid is gone. Requiring both means a live
 * owner whose heartbeat lags (long GC pause, NFS attribute cache) is never displaced on a pid guess.
 * Across hosts the pid cannot be probed, so there the heartbeat age is the only evidence and decides.
 *
 * Every wait is bounded: a caller that cannot get the lock within `timeoutMs` receives `locked` with
 * the holder in `details`, so the Dashboard can show who is writing instead of hanging.
 */

import { randomUUID } from "node:crypto";
import { open, mkdir, readFile, rename, stat, unlink, utimes } from "node:fs/promises";
import { hostname } from "node:os";
import { dirname, join, resolve } from "node:path";

import { ConfigSyncError, ERROR_CODES } from "./errors.mjs";

/** How long a caller waits for a busy lock before it gives up with `locked`. */
const DEFAULT_TIMEOUT_MS = 5_000;

/** Heartbeat age after which a lock may be taken over, when its owner is gone. */
const DEFAULT_STALE_MS = 30_000;

/** How often the owner refreshes the lock file's `mtime` while an operation runs. */
const DEFAULT_HEARTBEAT_MS = 1_000;

/** Retry backoff bounds for a busy lock. */
const RETRY_MIN_MS = 10;
const RETRY_MAX_MS = 100;

/** Absolute path of the lock file the service uses for `agentDir`. */
export function configLockPath(agentDir) {
	return join(resolve(agentDir), "config-sync.lock");
}

/**
 * Current contents of a lock file, or `null` when it does not exist.
 *
 * `info` is `undefined` when the file exists but does not hold a readable holder record yet — the
 * window between `open(..., "wx")` and the first `writeFile` of a competing process. Callers must
 * treat that as "someone is creating the lock", not as a free lock.
 */
export async function readLockInfo(lockPath) {
	let raw;
	let mtimeMs;
	try {
		const stats = await stat(lockPath);
		raw = await readFile(lockPath, "utf8");
		mtimeMs = stats.mtimeMs;
	} catch (error) {
		if (error?.code === "ENOENT") return null;
		throw new ConfigSyncError(ERROR_CODES.io, `cannot read lock file ${lockPath}: ${messageOf(error)}`, {
			path: lockPath,
		});
	}
	let info;
	try {
		const parsed = JSON.parse(raw);
		if (parsed !== null && typeof parsed === "object" && Number.isInteger(parsed.pid)) info = parsed;
	} catch {
		// An unreadable holder record is a lock file that is still being created; the heartbeat age decides.
	}
	return { path: lockPath, raw, info, mtimeMs };
}

/**
 * Wait for the config-sync lock and return a handle that keeps it held.
 *
 * The handle's `release()` is idempotent and never removes a lock another process took over, so a
 * crashed-and-restarted caller cannot delete the new owner's file.
 */
export async function acquireConfigLock(options) {
	const agentDir = resolve(requireAgentDir(options.agentDir));
	const lockPath = options.lockPath ? resolve(options.lockPath) : configLockPath(agentDir);
	const timeoutMs = options.timeoutMs ?? DEFAULT_TIMEOUT_MS;
	const staleMs = options.staleMs ?? DEFAULT_STALE_MS;
	const heartbeatMs = options.heartbeatMs ?? DEFAULT_HEARTBEAT_MS;
	const operation = options.operation ?? "config-sync";
	const token = randomUUID();
	const info = { token, pid: process.pid, host: hostname(), startedAt: new Date().toISOString(), operation };
	await mkdir(dirname(lockPath), { recursive: true });

	const deadline = Date.now() + timeoutMs;
	for (let attempt = 0; ; attempt += 1) {
		if (await createLockFile(lockPath, info)) return createHandle({ lockPath, info, heartbeatMs });
		const observed = await readLockInfo(lockPath);
		if (observed && lockIsStale(observed, { staleMs, now: Date.now() })) {
			await takeOverStaleLock(lockPath, observed);
			continue;
		}
		if (Date.now() >= deadline) {
			throw new ConfigSyncError(
				ERROR_CODES.locked,
				`config-sync lock ${lockPath} is held by ${describeHolder(observed)}`,
				{ lockPath, holder: observed?.info ?? null, timeoutMs },
			);
		}
		await delay(Math.min(RETRY_MAX_MS, RETRY_MIN_MS + attempt * 10));
	}
}

/** Run `action` with the config-sync lock held and release it afterwards, also when `action` throws. */
export async function withConfigLock(options, action) {
	const lock = await acquireConfigLock(options);
	try {
		return await action(lock);
	} finally {
		await lock.release();
	}
}

/** `agentDir` is required: a default would let a caller without an explicit directory write `~/.pi`. */
function requireAgentDir(agentDir) {
	if (typeof agentDir !== "string" || agentDir.length === 0) {
		throw new ConfigSyncError(ERROR_CODES.invalidRequest, "config-sync needs an explicit agentDir", {
			name: "agentDir",
		});
	}
	return agentDir;
}

/** Create the lock file exclusively; `false` means another process got there first. */
async function createLockFile(lockPath, info) {
	let handle;
	try {
		handle = await open(lockPath, "wx");
	} catch (error) {
		if (error?.code === "EEXIST") return false;
		throw new ConfigSyncError(ERROR_CODES.io, `cannot create lock file ${lockPath}: ${messageOf(error)}`, {
			path: lockPath,
		});
	}
	try {
		await handle.writeFile(`${JSON.stringify(info)}\n`, "utf8");
		await handle.sync();
	} finally {
		await handle.close();
	}
	return true;
}

/** True when the owner is gone and the heartbeat proves it stopped working. */
function lockIsStale(snapshot, { staleMs, now }) {
	const heartbeatAge = now - snapshot.mtimeMs;
	if (heartbeatAge < staleMs) return false;
	if (!snapshot.info) return true;
	if (snapshot.info.host !== hostname()) return true;
	return !processIsAlive(snapshot.info.pid);
}

function processIsAlive(pid) {
	try {
		process.kill(pid, 0);
		return true;
	} catch (error) {
		// EPERM means the process exists but belongs to another user: it is alive and holds the lock.
		return error?.code === "EPERM";
	}
}

/**
 * Move a stale lock aside and delete it.
 *
 * `rename` is the compare step: only the inode that was inspected moves. If the content of the moved
 * file is not the record that was judged stale, another process replaced the lock after the check and
 * the file is moved back instead of being deleted.
 */
async function takeOverStaleLock(lockPath, observed) {
	const graveyard = `${lockPath}.stale-${process.pid}-${Date.now()}`;
	try {
		await rename(lockPath, graveyard);
	} catch (error) {
		if (error?.code === "ENOENT") return;
		throw new ConfigSyncError(ERROR_CODES.io, `cannot take over stale lock ${lockPath}: ${messageOf(error)}`, {
			path: lockPath,
		});
	}
	const moved = await readLockInfo(graveyard);
	if ((moved?.raw ?? "") !== (observed.raw ?? "")) {
		await rename(graveyard, lockPath).catch(() => {});
		return;
	}
	await unlink(graveyard).catch(() => {});
}

/** Holder record plus release, heartbeat and the "was I displaced" check. */
function createHandle({ lockPath, info, heartbeatMs }) {
	let held = true;
	const heartbeat = async () => {
		try {
			const snapshot = await readLockInfo(lockPath);
			if (snapshot?.info?.token !== info.token) {
				// Another process judged this lock stale and took it over: this owner must stop asserting.
				held = false;
				return;
			}
			const stamp = new Date();
			await utimes(lockPath, stamp, stamp);
		} catch {
			// A failed heartbeat only shortens the margin before a takeover; the owner keeps working.
		}
	};
	const timer = setInterval(() => void heartbeat(), heartbeatMs);
	timer.unref?.();
	return {
		lockPath,
		info,
		get held() {
			return held;
		},
		assertHeld() {
			if (!held) {
				throw new ConfigSyncError(ERROR_CODES.locked, `the config-sync lock ${lockPath} was taken over`, {
					lockPath,
				});
			}
		},
		async release() {
			clearInterval(timer);
			if (!held) return;
			held = false;
			const snapshot = await readLockInfo(lockPath);
			if (snapshot?.info?.token !== info.token) return;
			await unlink(lockPath).catch((error) => {
				if (error?.code !== "ENOENT") throw error;
			});
		},
	};
}

function describeHolder(snapshot) {
	if (!snapshot?.info) return "another process";
	const { pid, host, operation, startedAt } = snapshot.info;
	return `pid ${String(pid)} on ${String(host)} (${String(operation)}, since ${String(startedAt)})`;
}

function messageOf(error) {
	return error instanceof Error ? error.message : String(error);
}

function delay(ms) {
	return new Promise((resolveDelay) => setTimeout(resolveDelay, ms));
}