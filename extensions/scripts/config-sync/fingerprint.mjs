/**
 * Content fingerprints for the files the configuration-sync service writes or must not overwrite.
 *
 * The fingerprint is `sha256` over the exact bytes on disk, not over a re-serialized document: a caller
 * that passed the fingerprint it read earlier is then comparing "the same file", independent of how a
 * JSON writer formatted it. Missing files fingerprint as `null`, which is a real state (`settings.json`
 * does not exist yet) and must compare unequal to any present file.
 *
 * The fingerprints exist for two decisions: refuse a write when a caller's `expectedFingerprint` no
 * longer matches (`conflict`), and re-check inside the lock right before the rename so that a writer
 * which ignores the lock is detected instead of silently overwritten.
 */

import { createHash } from "node:crypto";
import { readFile } from "node:fs/promises";
import { join, resolve } from "node:path";

/** `sha256` hex digest of `bytes`. */
export function fingerprintOfBytes(bytes) {
	return createHash("sha256").update(bytes).digest("hex");
}

/** Fingerprint of the file's current bytes, or `null` when the file does not exist. */
export async function fileFingerprint(path) {
	let bytes;
	try {
		bytes = await readFile(path);
	} catch (error) {
		if (error?.code === "ENOENT") return null;
		throw error;
	}
	return fingerprintOfBytes(bytes);
}

/**
 * Fingerprints of the two documents the service owns.
 *
 * `configPath` defaults to `extensions.config.json` inside `agentDir`, the same default the
 * declaration planner uses; a caller with an override must pass the same path to both.
 */
export async function captureFingerprints(agentDir, options = {}) {
	const directory = resolve(agentDir);
	const configPath = resolve(options.configPath ?? join(directory, "extensions.config.json"));
	return {
		settings: await fileFingerprint(join(directory, "settings.json")),
		extensionConfig: await fileFingerprint(configPath),
	};
}

/** Field-by-field comparison of two fingerprint pairs; `null` (missing) only equals `null`. */
export function sameFingerprints(left, right) {
	return (left?.settings ?? null) === (right?.settings ?? null) &&
		(left?.extensionConfig ?? null) === (right?.extensionConfig ?? null);
}

/** Names of the files whose fingerprint differs, so an error can say which one changed. */
export function changedFingerprintNames(expected, actual) {
	const names = [];
	if ((expected?.settings ?? null) !== (actual?.settings ?? null)) names.push("settings");
	if ((expected?.extensionConfig ?? null) !== (actual?.extensionConfig ?? null)) names.push("extensionConfig");
	return names;
}