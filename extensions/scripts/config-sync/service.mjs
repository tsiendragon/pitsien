/**
 * The single writer of the pi agent directory's extension configuration.
 *
 * Every operation is the same sequence, and the sequence is the point: take the cross-process lock,
 * fingerprint both documents, refuse when the caller's expectation is stale, copy the current files to a
 * backup, write through a temp file plus `rename`, then report the fingerprints the caller should use
 * next time. Nothing here reads `~/.pi` on its own — `agentDir` is always explicit, so a test or the
 * Dashboard passes a real directory and the CLI passes the one from its flags.
 *
 * Why a service rather than helpers next to the caller: `settings.json` has several writers (Pi itself,
 * the Dashboard's toggles, `pi install`) and each one used to read-modify-write the whole document. Two
 * of them racing lose a change, and a reader that trusts a fingerprint from before the lock is acting on
 * a document that no longer exists. Centralizing the sequence gives every writer the same two properties:
 * a `conflict` instead of a clobbered file, and a backup that is always older than the write it protects.
 *
 * The lock is not a guarantee against a writer that ignores it; it cannot be. What the service does
 * guarantee is detection: the fingerprint captured under the lock is compared once more immediately
 * before `rename`, so a mutation made by such a writer between our read and our write fails the operation
 * instead of disappearing. The remaining window is the syscall pair `stat`+`rename`, which no file API
 * can close without `O_TMPFILE`-style replacement of an open inode.
 */

import { spawn } from "node:child_process";
import { randomUUID } from "node:crypto";
import { copyFile, mkdir, open, readdir, rename, stat, unlink, writeFile } from "node:fs/promises";
import { basename, dirname, join, resolve, sep } from "node:path";

import { captureFingerprints, changedFingerprintNames, fileFingerprint, sameFingerprints } from "./fingerprint.mjs";
import { cloneJson, planSync, readSettingsDocument, sameJsonValue } from "./declaration.mjs";
import { ConfigSyncError, ERROR_CODES } from "./errors.mjs";
import { configLockPath, readLockInfo, withConfigLock } from "./lock.mjs";

/** Where the Dashboard's rollback route already looks for settings backups. */
const SETTINGS_BACKUP_DIR = "backups";

/** Where this service keeps the declaration backups it needs for its own undo. */
const CONFIG_BACKUP_DIR = "extension-sync-backups";

/** Quarantine destination for auto-discovered extension files the declaration does not list. */
const QUARANTINE_DIR = "extension-quarantine";

/** Default child timeout for `pi install` and friends. */
const DEFAULT_CHILD_TIMEOUT_MS = 300_000;

/** Temp files this module writes carry this marker, so an interrupted run's leftovers are identifiable. */
const TEMP_MARKER = ".config-sync-";

/**
 * Apply the declaration to `settings.json`.
 *
 * Entries that exist in `settings.json` but not in the declaration are reported as `unmanaged` and kept;
 * `pruneUnmanaged: true` is the only way to remove them. Auto-discovered extension files keep the
 * declaration's own treatment (`prune.autoDiscoveredExtensions`), which today means quarantine.
 */
export async function syncConfig(options) {
	const agentDir = resolve(requireAgentDir(options.agentDir));
	const configPath = resolve(options.configPath ?? join(agentDir, "extensions.config.json"));
	return withConfigLock(
		{ agentDir, operation: "sync-config", timeoutMs: options.timeoutMs, staleMs: options.staleMs },
		async (lock) => {
			const before = await captureFingerprints(agentDir, { configPath });
			assertExpectedFingerprint(before, options.expectedFingerprint, { configPath });
			const plan = planSync({
				agentDir,
				configPath,
				repoRoot: options.repoRoot,
				env: options.env,
				pruneUnmanaged: options.pruneUnmanaged,
			});
			const settingsFingerprint = before.settings;
			if (!plan.changed) {
				return {
					changed: false,
					agentDir,
					configPath,
					settingsPath: plan.settingsPath,
					plan: summarizePlan(plan),
					backup: null,
					quarantine: null,
					fingerprints: before,
				};
			}

			const backup = await createBackup({ agentDir, settingsPath: plan.settingsPath, configPath, now: options.now });
			await writeJsonAtomic({
				path: plan.settingsPath,
				value: plan.nextSettings,
				expectedFingerprint: settingsFingerprint,
				lock,
			});
			const quarantine = await quarantineExtensionFiles({
				agentDir,
				files: plan.autoExtensionRemovals,
				now: options.now,
			});
			await sweepTempFiles(dirname(plan.settingsPath));
			return {
				changed: true,
				agentDir,
				configPath,
				settingsPath: plan.settingsPath,
				plan: summarizePlan(plan),
				backup,
				quarantine,
				fingerprints: await captureFingerprints(agentDir, { configPath }),
			};
		},
	);
}

/**
 * Read-modify-write `settings.json` under the lock.
 *
 * `mutate` receives the parsed document and returns the next one, or `undefined` to skip the write (no
 * backup, no fingerprint change). This is the entry point the Dashboard's `SettingsStore.mutate` uses, so
 * every in-process writer shares the cross-process lock and the conflict check.
 *
 * `allowMalformedSettings` keeps the Dashboard's whole-document `PUT /api/pi/settings` contract: a caller
 * that is replacing the document anyway may treat an unparsable file as empty. The malformed bytes are
 * still copied to the backup first (`backup.malformed`), so the replacement is recoverable; a sync or a
 * toggle never passes it, so those operations keep failing loudly on a broken file.
 */
export async function mutateSettings(options) {
	const agentDir = resolve(requireAgentDir(options.agentDir));
	const settingsPath = join(agentDir, "settings.json");
	return withConfigLock(
		{ agentDir, operation: options.operation ?? "mutate-settings", timeoutMs: options.timeoutMs, staleMs: options.staleMs },
		async (lock) => {
			const current = await fileFingerprint(settingsPath);
			assertExpectedSettingsFingerprint(current, options.expectedFingerprint, settingsPath);
			let before;
			let malformed = false;
			try {
				before = readSettingsDocument(settingsPath);
			} catch (error) {
				if (options.allowMalformedSettings !== true || error?.code !== ERROR_CODES.invalidSettings) throw error;
				before = {};
				malformed = true;
			}
			const next = options.mutate(cloneJson(before));
			// A malformed file always gets rewritten, even when the caller's document equals the empty
			// fallback: leaving broken JSON in place is the one outcome nobody asked for.
			if (next === undefined || (sameJsonValue(before, next) && !malformed)) {
				return { changed: false, settingsPath, backup: null, settings: before, fingerprint: current };
			}
			if (next === null || typeof next !== "object" || Array.isArray(next)) {
				throw new ConfigSyncError(ERROR_CODES.invalidRequest, "mutate must return a settings object or undefined", {
					settingsPath,
				});
			}
			const backup = await createBackup({ agentDir, settingsPath, configPath: null, now: options.now });
			await writeJsonAtomic({ path: settingsPath, value: next, expectedFingerprint: current, lock });
			return {
				changed: true,
				settingsPath,
				backup: malformed ? { ...backup, malformed: true } : backup,
				settings: next,
				fingerprint: await fileFingerprint(settingsPath),
			};
		},
	);
}

/**
 * Run a `pi` package command (`install`, `remove`, `update`) under the lock.
 *
 * The child writes `settings.json` itself, so this cannot be one atomic replace of two files. Instead:
 * both files are backed up *before* the child starts, the fingerprints are captured before and after, and
 * the result reports per file whether it changed. A failing child keeps the backup — that is the state a
 * caller needs to see what the half-finished command did.
 */
export async function installPackage(options) {
	const agentDir = resolve(requireAgentDir(options.agentDir));
	const action = options.action ?? "install";
	if (action !== "install" && action !== "remove" && action !== "update") {
		throw new ConfigSyncError(ERROR_CODES.invalidRequest, `unsupported package action: ${String(action)}`, {
			action,
		});
	}
	if (typeof options.source !== "string" || options.source.length === 0) {
		throw new ConfigSyncError(ERROR_CODES.invalidRequest, "installPackage needs a package source", { action });
	}
	const configPath = resolve(options.configPath ?? join(agentDir, "extensions.config.json"));
	const run = options.run ?? spawnPiCommand;
	return withConfigLock(
		{ agentDir, operation: `package-${action}`, timeoutMs: options.timeoutMs, staleMs: options.staleMs },
		async (lock) => {
			const before = await captureFingerprints(agentDir, { configPath });
			assertExpectedFingerprint(before, options.expectedFingerprint, { configPath });
			const backup = await createBackup({
				agentDir,
				settingsPath: join(agentDir, "settings.json"),
				configPath,
				now: options.now,
			});
			const child = await run({
				command: options.command ?? process.env.PI_BIN ?? "pi",
				args: [action, options.source],
				env: { ...process.env, PI_CODING_AGENT_DIR: agentDir },
				cwd: agentDir,
				timeoutMs: options.childTimeoutMs ?? DEFAULT_CHILD_TIMEOUT_MS,
			});
			const after = await captureFingerprints(agentDir, { configPath });
			const changedNames = changedFingerprintNames(before, after);
			if (child.code !== 0) {
				throw new ConfigSyncError(
					ERROR_CODES.operationFailed,
					`pi ${action} ${options.source} failed with code ${String(child.code)}: ${tail(child.stderr)}`,
					{
						action,
						source: options.source,
						code: child.code,
						backup,
						changed: changedNames,
						stderr: tail(child.stderr),
					},
				);
			}
			lock.assertHeld();
			return {
				action,
				source: options.source,
				code: 0,
				backup,
				changed: changedNames,
				fingerprints: after,
				stdout: tail(child.stdout),
				stderr: tail(child.stderr),
			};
		},
	);
}

/**
 * Restore `settings.json` from a backup this service (or the Dashboard) wrote.
 *
 * The backup path is restricted to `<agent dir>/backups/settings-*.json`, the same check the Dashboard's
 * rollback route applies, and the current file is backed up first, so a restore can itself be undone.
 */
export async function restoreBackup(options) {
	const agentDir = resolve(requireAgentDir(options.agentDir));
	const backupsDir = join(agentDir, SETTINGS_BACKUP_DIR);
	const backupPath = resolve(requireBackupPath(options.backupPath, backupsDir));
	const settingsPath = join(agentDir, "settings.json");
	const settings = readSettingsDocument(backupPath);
	return withConfigLock(
		{ agentDir, operation: "restore-backup", timeoutMs: options.timeoutMs, staleMs: options.staleMs },
		async (lock) => {
			const current = await fileFingerprint(settingsPath);
			assertExpectedSettingsFingerprint(current, options.expectedFingerprint, settingsPath);
			const backup = await createBackup({ agentDir, settingsPath, configPath: null, now: options.now });
			await writeJsonAtomic({ path: settingsPath, value: settings, expectedFingerprint: current, lock });
			return { settingsPath, restoredFrom: backupPath, backup, settings, fingerprint: await fileFingerprint(settingsPath) };
		},
	);
}

/**
 * Fingerprints plus everything else a caller needs to decide whether to write.
 *
 * Read without the lock on purpose: this is what a Dashboard page shows before a form is submitted, and
 * the submitted fingerprint is verified under the lock by the operation itself.
 */
export async function readConfigState(options) {
	const agentDir = resolve(requireAgentDir(options.agentDir));
	const configPath = resolve(options.configPath ?? join(agentDir, "extensions.config.json"));
	const lock = await readLockInfo(configLockPath(agentDir));
	return {
		agentDir,
		configPath,
		settingsPath: join(agentDir, "settings.json"),
		fingerprints: await captureFingerprints(agentDir, { configPath }),
		// Who is writing right now, if anyone: a reader that shows this can explain a `locked` answer
		// instead of hanging. `null` means no lock file exists.
		lock: lock === null ? null : { path: lock.path, holder: lock.info ?? null, heartbeatMs: lock.mtimeMs },
	};
}

/** Plan only: never writes, never locks. */
export function planConfigSync(options) {
	return planSync({ ...options, agentDir: resolve(requireAgentDir(options.agentDir)) });
}

/**
 * Copy the current documents into dated backups without changing either one.
 *
 * The same `createBackup` the writes use, so a snapshot has exactly the shape (and the name) the
 * Dashboard's rollback route validates; a snapshot taken here is therefore a rollback target too.
 */
export async function backupSettings(options) {
	const agentDir = resolve(requireAgentDir(options.agentDir));
	const configPath = resolve(options.configPath ?? join(agentDir, "extensions.config.json"));
	return withConfigLock(
		{ agentDir, operation: options.operation ?? "snapshot", timeoutMs: options.timeoutMs, staleMs: options.staleMs },
		async () => createBackup({
			agentDir,
			settingsPath: join(agentDir, "settings.json"),
			configPath: await exists(configPath) ? configPath : null,
			now: options.now,
		}),
	);
}

/** The stable, JSON-safe subset of a plan that the CLI and the Dashboard show. */
export function summarizePlan(plan) {
	return {
		packageAdds: plan.packageAdds,
		packageUpdates: plan.packageUpdates,
		extensionAdds: plan.extensionAdds,
		extensionMoves: plan.extensionMoves ?? [],
		overrideMoves: plan.overrideMoves ?? [],
		unmanagedPackages: plan.unmanagedPackages,
		unmanagedExtensions: plan.unmanagedExtensions,
		prunedPackages: plan.prunedPackages,
		prunedExtensions: plan.prunedExtensions,
		preservedOverrides: plan.preservedOverrides,
		autoExtensionRemovals: plan.autoExtensionRemovals.map((entry) => entry.name),
	};
}

/**
 * Throw `conflict` when the caller's expectation no longer matches what is on disk.
 *
 * `expectedFingerprint` is optional: an operation without one is a deliberate last-writer-wins call by a
 * user who already saw the current state, and the under-lock re-check still protects the file itself.
 */
function assertExpectedFingerprint(actual, expected, context) {
	if (!expected) return;
	if (sameFingerprints(expected, actual)) return;
	throw new ConfigSyncError(
		ERROR_CODES.conflict,
		`${describeChanged(expected, actual)} changed since the caller read it; re-read and retry`,
		{
			path: context.configPath,
			changed: changedFingerprintNames(expected, actual),
			expected,
			actual,
		},
	);
}

/** Same check for the operations that only own `settings.json`. */
function assertExpectedSettingsFingerprint(actual, expected, settingsPath) {
	if (expected === undefined || expected === null) return;
	if (expected === actual) return;
	throw new ConfigSyncError(
		ERROR_CODES.conflict,
		`settings.json changed since the caller read it; re-read and retry`,
		{ path: settingsPath, expected, actual },
	);
}

function describeChanged(expected, actual) {
	const names = changedFingerprintNames(expected, actual);
	const labels = names.map((name) => (name === "settings" ? "settings.json" : "extensions.config.json"));
	return labels.length > 0 ? labels.join(" and ") : "the configuration";
}

/**
 * Copy both documents into dated backups before a write.
 *
 * The settings copy goes to `backups/settings-<stamp>.json` because the Dashboard's rollback route
 * validates exactly that path shape; the declaration copy goes to this service's own directory, which
 * also records which settings backup belongs to the same operation.
 */
async function createBackup({ agentDir, settingsPath, configPath, now }) {
	const stamp = timestamp(now ?? new Date());
	const backupsDir = join(agentDir, SETTINGS_BACKUP_DIR);
	await mkdir(backupsDir, { recursive: true });
	const settingsBackupPath = await unusedPath(backupsDir, `settings-${stamp}`, ".json");
	const hadSettings = await copyOrPlaceholder(settingsPath, settingsBackupPath);
	let configBackupPath = null;
	if (configPath) {
		const configBackupsDir = join(agentDir, CONFIG_BACKUP_DIR, stamp);
		await mkdir(configBackupsDir, { recursive: true });
		configBackupPath = join(configBackupsDir, "extensions.config.json");
		await copyOrPlaceholder(configPath, configBackupPath);
	}
	return { settingsPath: settingsBackupPath, configPath: configBackupPath, hadSettings, operation: stamp };
}

async function copyOrPlaceholder(source, destination) {
	try {
		await copyFile(source, destination);
		return true;
	} catch (error) {
		if (error?.code !== "ENOENT") throw error;
		await writeFile(destination, "{}\n", "utf8");
		return false;
	}
}

/** First free path for `<dir>/<stem><suffix>`, then `-2`, `-3`, ...: backups never overwrite each other. */
async function unusedPath(directory, stem, suffix) {
	let candidate = join(directory, `${stem}${suffix}`);
	for (let counter = 2; ; counter += 1) {
		if (!(await exists(candidate))) return candidate;
		candidate = join(directory, `${stem}-${counter}${suffix}`);
	}
}

/**
 * Write `value` through a temp file and `rename`, refusing when the target changed after the read.
 *
 * `expectedFingerprint` is checked twice: when the temp file is complete and immediately before the
 * rename. The second check is the one that matters — it happens after the potentially slow serialization
 * and fsync, so a writer that ignored the lock is caught unless it lands in the `stat`+`rename` window.
 */
async function writeJsonAtomic({ path, value, expectedFingerprint, lock }) {
	await mkdir(dirname(path), { recursive: true });
	await sweepTempFiles(dirname(path));
	const temp = `${path}${TEMP_MARKER}${process.pid}-${randomUUID()}.tmp`;
	const body = `${JSON.stringify(value, null, 2)}\n`;
	let handle;
	try {
		handle = await open(temp, "wx");
		await handle.writeFile(body, "utf8");
		await handle.sync();
	} finally {
		await handle?.close();
	}
	try {
		lock.assertHeld();
		const current = await fileFingerprint(path);
		if (current !== (expectedFingerprint ?? null)) {
			throw new ConfigSyncError(
				ERROR_CODES.conflict,
				`${path} changed while the lock was held; write aborted`,
				{ path, expected: expectedFingerprint ?? null, actual: current },
			);
		}
		await rename(temp, path);
	} catch (error) {
		await unlink(temp).catch(() => {});
		throw error;
	}
	await fsyncDirectory(dirname(path));
}

/** Move declared-out auto-discovered extension files into a dated quarantine directory. */
async function quarantineExtensionFiles({ agentDir, files, now }) {
	if (files.length === 0) return null;
	const stamp = timestamp(now ?? new Date());
	const directory = join(agentDir, QUARANTINE_DIR, stamp);
	await mkdir(directory, { recursive: true });
	const moved = [];
	for (const file of files) {
		const destination = await unusedPath(directory, basename(file.name), "");
		try {
			await rename(file.path, destination);
			moved.push({ from: file.path, to: destination });
		} catch (error) {
			if (error?.code !== "ENOENT") throw error;
		}
	}
	return { directory, moved };
}

/**
 * Delete temp files left by writers that died mid-write.
 *
 * A leftover is harmless to the target (the rename never happened), but it is still a file a user will
 * ask about, and only a live owner of the same pid can still be writing one. Files whose pid is alive and
 * is not this process are left alone: on a shared host that pid may be a concurrent test run.
 */
async function sweepTempFiles(directory) {
	let names;
	try {
		names = await readdir(directory);
	} catch (error) {
		if (error?.code === "ENOENT") return;
		throw error;
	}
	for (const name of names) {
		const marker = name.lastIndexOf(TEMP_MARKER);
		if (marker === -1 || !name.endsWith(".tmp")) continue;
		const pid = Number.parseInt(name.slice(marker + TEMP_MARKER.length), 10);
		if (Number.isInteger(pid) && pid !== process.pid && processIsAlive(pid)) continue;
		await unlink(join(directory, name)).catch(() => {});
	}
}

function processIsAlive(pid) {
	try {
		process.kill(pid, 0);
		return true;
	} catch (error) {
		return error?.code === "EPERM";
	}
}

/** `fsync` a directory so a completed rename survives a crash; unsupported platforms just skip it. */
async function fsyncDirectory(directory) {
	let handle;
	try {
		handle = await open(directory, "r");
		await handle.sync();
	} catch {
		// Some filesystems refuse `fsync` on a directory; the rename is still atomic there.
	} finally {
		await handle?.close();
	}
}

/** Default runner for {@link installPackage}: the `pi` binary as a child process. */
async function spawnPiCommand({ command, args, env, cwd, timeoutMs }) {
	return new Promise((resolveRun) => {
		const child = spawn(command, args, { cwd, env, stdio: ["ignore", "pipe", "pipe"] });
		let stdout = "";
		let stderr = "";
		let settled = false;
		const finish = (result) => {
			if (settled) return;
			settled = true;
			clearTimeout(timer);
			resolveRun(result);
		};
		const timer = setTimeout(() => {
			child.kill("SIGTERM");
			finish({ code: null, stdout, stderr: `${stderr}\ncommand timed out after ${String(timeoutMs)}ms` });
		}, timeoutMs);
		child.stdout?.on("data", (chunk) => {
			stdout += String(chunk);
		});
		child.stderr?.on("data", (chunk) => {
			stderr += String(chunk);
		});
		child.on("error", (error) => finish({ code: null, stdout, stderr: `${stderr}\n${error.message}` }));
		child.on("close", (code) => finish({ code, stdout, stderr }));
	});
}

async function exists(path) {
	try {
		await stat(path);
		return true;
	} catch (error) {
		if (error?.code === "ENOENT") return false;
		throw error;
	}
}

function requireBackupPath(backupPath, backupsDir) {
	if (typeof backupPath !== "string" || backupPath.length === 0) {
		throw new ConfigSyncError(ERROR_CODES.invalidRequest, "restoreBackup needs a backupPath", {
			backupsDir,
		});
	}
	const absolute = resolve(backupPath);
	const prefix = `${backupsDir}${sep}`;
	if (!absolute.startsWith(prefix) || !/^settings-.*\.json$/.test(basename(absolute))) {
		throw new ConfigSyncError(
			ERROR_CODES.invalidRequest,
			`backupPath must be a settings-*.json inside ${backupsDir}`,
			{ backupPath: absolute, backupsDir },
		);
	}
	return absolute;
}

function requireAgentDir(agentDir) {
	if (typeof agentDir !== "string" || agentDir.length === 0) {
		throw new ConfigSyncError(ERROR_CODES.invalidRequest, "config-sync needs an explicit agentDir", {
			name: "agentDir",
		});
	}
	return agentDir;
}

/** Backup stamp: sortable, filesystem-safe, and still matched by the Dashboard's `settings-.*\.json`. */
function timestamp(date) {
	return date.toISOString().replace(/[:.]/g, "-");
}

function tail(text) {
	const trimmed = (text ?? "").trim();
	return trimmed.length > 2000 ? trimmed.slice(-2000) : trimmed;
}
