/**
 * Shared vocabulary of `scripts/doctor.mjs`: one result per check, plus the reads and version
 * comparisons every check needs.
 *
 * A check never throws for a condition it is meant to report. It returns `{ id, title, status,
 * detail }`, and the only statuses are the four below: `fail` is the one that makes the doctor exit
 * 1, `warn` and `skip` keep the exit code at 0 because neither means the installation is broken.
 * Distinguishing "checked and broken" from "not applicable here" is the whole point: a missing
 * versioned install layout is expected before stage E ships it, and reporting it as a failure would
 * teach everyone to ignore the exit code.
 */
import { existsSync, readdirSync, readFileSync } from "node:fs";

/** The installation works for this check. */
export const PASS = "pass";
/** Works, but something is pending or degraded; the doctor still exits 0. */
export const WARN = "warn";
/** Broken or incompatible: the doctor exits 1. */
export const FAIL = "fail";
/** Not applicable in this checkout or machine; the doctor exits 0. */
export const SKIP = "skip";

/** One check's outcome. `hint` is the command that fixes a warn/fail; `data` is for `--json` only. */
export function result(id, title, status, detail, { hint, data } = {}) {
	const entry = { id, title, status, detail };
	if (hint !== undefined) entry.hint = hint;
	if (data !== undefined) entry.data = data;
	return entry;
}

/** `pass`/`warn`/`fail`/`skip` counts, in that order. */
export function summarize(results) {
	const counts = { pass: 0, warn: 0, fail: 0, skip: 0 };
	for (const entry of results) counts[entry.status] += 1;
	return counts;
}

/** Parsed JSON, or `undefined` when the file is absent, unreadable or not JSON. */
export function readJsonOrNull(path) {
	let raw;
	try {
		raw = readFileSync(path, "utf8");
	} catch {
		return undefined;
	}
	try {
		return JSON.parse(raw);
	} catch {
		return undefined;
	}
}

/** `[major, minor, patch]`; a prerelease tail (`1.7.0-tsien.1`) is compared as its release part. */
export function parseVersion(version) {
	const core = String(version).trim().replace(/^v/, "").split(/[-+]/)[0];
	return [0, 1, 2].map((index) => {
		const part = Number.parseInt(core.split(".")[index] ?? "0", 10);
		return Number.isFinite(part) ? part : 0;
	});
}

/** -1, 0 or 1 for two dotted versions. */
export function compareVersions(left, right) {
	return compareParts(parseVersion(left), parseVersion(right));
}

function compareParts(left, right) {
	for (let index = 0; index < 3; index += 1) {
		if (left[index] !== right[index]) return left[index] < right[index] ? -1 : 1;
	}
	return 0;
}

/**
 * Minimal semver range test: `||` alternatives, then space-separated `>=`, `>`, `<=`, `<`, `=`,
 * `^`, `~` comparators, plus a bare version (read as `>=`).
 *
 * It exists so the doctor can compare against `package.json` `engines` without a new dependency.
 * Ranges npm allows but this cannot express (wildcards, hyphen ranges, prerelease tags) are treated
 * as satisfied rather than invented, so an unreadable range never fails the check.
 */
export function satisfiesVersion(version, range) {
	if (typeof range !== "string" || range.trim() === "") return true;
	return range.split("||").some((alternative) => {
		const comparators = alternative.trim().split(/\s+/).filter(Boolean);
		if (comparators.length === 0) return true;
		return comparators.every((comparator) => satisfiesComparator(version, comparator));
	});
}

function satisfiesComparator(version, comparator) {
	const match = /^(>=|<=|>|<|=|\^|~)?\s*(.+)$/.exec(comparator);
	if (match === null) return true;
	const operator = match[1] ?? ">=";
	const target = match[2];
	const targetParts = parseVersion(target);
	const order = compareParts(parseVersion(version), targetParts);
	switch (operator) {
		case ">=":
			return order >= 0;
		case ">":
			return order > 0;
		case "<=":
			return order <= 0;
		case "<":
			return order < 0;
		case "=":
			return order === 0;
		case "^":
			return order >= 0 && compareParts(parseVersion(version), caretUpperBound(targetParts)) < 0;
		case "~":
			return order >= 0 && compareParts(parseVersion(version), [targetParts[0], targetParts[1] + 1, 0]) < 0;
		default:
			return true;
	}
}

/** Exclusive upper bound of a caret range: `^1.2.3` < 2.0.0, `^0.2.3` < 0.3.0, `^0.0.3` < 0.0.4. */
function caretUpperBound(target) {
	const [major, minor, patch] = target;
	if (major > 0) return [major + 1, 0, 0];
	if (minor > 0) return [0, minor + 1, 0];
	return [0, 0, patch + 1];
}

/** True when `path` exists; a symlink counts only when it resolves (dangling links read as absent). */
export function present(path) {
	try {
		return existsSync(path);
	} catch {
		return false;
	}
}

/** How many entries a directory holds, or `undefined` when it cannot be read. */
export function countEntries(path) {
	try {
		return readdirSync(path).length;
	} catch {
		return undefined;
	}
}