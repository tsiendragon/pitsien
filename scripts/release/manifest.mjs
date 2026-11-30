#!/usr/bin/env node
/**
 * The product release manifest: generate and validate `releases/pitsien-v<version>.json`.
 *
 * The design (§5.2) fixes one immutable JSON document per shipped product version. It records the
 * exact combination that was verified together — the official Pi base, the custom runtime, the
 * dashboard, every extension, the shared protocol, the toolchain and the lockfile digest — so that
 * an install, a compatibility check and a rollback all refer to the same recorded combination
 * instead of to "whatever the checkout had". The manifest deliberately does not record its own
 * commit: the release tag that points at it is the reference, which avoids a self-reference.
 *
 * Responsibility split:
 *
 *   generate (`--version`, default: the published packages' lockstep version) writes the file;
 *   validate (`--check`, default target: the whole registry)                   only reads.
 *
 * The generator refuses to replace an existing manifest with different content unless `--force`
 * is given, because a manifest is immutable once its tag exists (§5.2). Regenerating *before* the
 * tag is allowed and is what `npm run release:manifest` does when the locked combination changes.
 *
 * The product version is the lockstep version the published `packages/*` workspaces are released at
 * (`readProductVersion`), not the root `package.json` version: the root is a private workspace root
 * whose version is a repository placeholder, while §5.2 makes `product` the version in the file name
 * and in the `pitsien-v<version>` tag. Deriving it from the root produced a manifest for a version
 * that no checkout, install or tag would ever carry.
 *
 * Validation has two levels. Schema validation (fields, types, filename/version agreement, no
 * unknown fields) runs for every manifest in the registry. Content verification (the lockfile
 * digest and the component version combination) can only be done against the checkout that holds
 * those files, so the registry check runs it for the manifest whose version equals the checkout's
 * product version; a historical manifest is schema-checked only.
 *
 * Secrets: this script reads `package.json`, `package-lock.json`, the manifest and `git`. It never
 * opens an env file or a key file, and never prints environment values.
 *
 * Usage:
 *   node scripts/release/manifest.mjs                     # write releases/pitsien-v<product version>.json
 *   node scripts/release/manifest.mjs --version 1.0.0      # write the manifest for another version
 *   node scripts/release/manifest.mjs --force              # replace an existing manifest
 *   node scripts/release/manifest.mjs --check              # validate the whole registry, read only
 *   node scripts/release/manifest.mjs --manifest <path>    # validate a single file
 *   node scripts/release/manifest.mjs --json               # one JSON report on stdout
 *
 * Options:
 *   --version <semver>       Product version to write (default: published packages' lockstep version)
 *   --repo-root <path>       Checkout to read (default: this script's repository)
 *   --upstream-ref <ref>     Ref that names the official Pi base (default: official_pi)
 *   --upstream-tag <tag>     Upstream tag to record (default: git describe on the ref)
 *   --platform <os-arch>     Verified platform; repeatable (default: this machine)
 *   --force                  Overwrite a manifest whose content differs
 *   --check                  Validate every manifest in the registry; writes nothing
 *   --manifest <path>        Validate one manifest file; writes nothing
 *   --json                   Machine-readable report on stdout
 *   -h, --help               Show this help
 *
 * Exit codes: 0 valid, 1 the manifest (or registry) is invalid, 2 usage or internal error.
 */
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { existsSync, mkdirSync, readdirSync, readFileSync, renameSync, writeFileSync } from "node:fs";
import { arch, platform } from "node:os";
import { join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

import { execNpmSync } from "../npm-command.mjs";
import { getPublicWorkspacePackages } from "../release-packages.mjs";

/** The schema version this generator writes and this validator accepts. */
export const MANIFEST_SCHEMA_VERSION = 1;

/** Directory holding the immutable manifests, relative to the repository root. */
export const RELEASES_DIRECTORY = "releases";

/** The exact field set of a manifest, in the order the generator writes it. */
export const MANIFEST_KEYS = [
	"schemaVersion",
	"product",
	"officialPiBase",
	"runtime",
	"dashboard",
	"extensions",
	"protocol",
	"node",
	"packageManager",
	"lockfileSha256",
	"platforms",
];

const SCHEMA_VERSION_PATTERN = /^\d+\.\d+\.\d+(?:-[0-9A-Za-z.-]+)?$/;
const COMMIT_PATTERN = /^[0-9a-f]{7,40}$/;
const SHA256_PATTERN = /^[0-9a-f]{64}$/;
const NODE_VERSION_PATTERN = /^\d+\.\d+\.\d+(?:-[0-9A-Za-z.-]+)?$/;
const PACKAGE_MANAGER_PATTERN = /^(?:npm|pnpm|yarn)@\d+\.\d+\.\d+$/;
const PLATFORM_PATTERN = /^[a-z0-9]+-[a-z0-9]+$/;

/** Absolute path of the repository this script ships in, used when `--repo-root` is absent. */
export const DEFAULT_REPO_ROOT = resolve(fileURLToPath(new URL("../..", import.meta.url)));

/** `pitsien-v<version>.json`, the only accepted manifest file name. */
export function manifestFileName(version) {
	return `pitsien-v${version}.json`;
}

/** Absolute path of the manifest for `version` in `repoRoot`. */
export function manifestPath(repoRoot, version) {
	return join(repoRoot, RELEASES_DIRECTORY, manifestFileName(version));
}

/** SHA-256 of a file's bytes, lowercase hex. */
export function sha256File(path) {
	return createHash("sha256").update(readFileSync(path)).digest("hex");
}

/** This machine as `<platform>-<arch>`, matching Node's own vocabulary (`linux-x64`, `win32-x64`). */
export function currentPlatform() {
	return `${platform()}-${arch()}`;
}

function readJsonFile(path) {
	return JSON.parse(readFileSync(path, "utf8"));
}

function readPackageJson(directory) {
	return readJsonFile(join(directory, "package.json"));
}

/**
 * The product version: the lockstep version of the published `packages/*` workspaces.
 *
 * `npm run version:patch|minor|major` moves every published package together (`sync-versions.js`
 * enforces that), so that one version — not the root `package.json` version, which is a private
 * workspace placeholder — is the version this checkout ships and the one the release tag carries.
 * A checkout whose published packages disagree has no single product version; that is reported
 * instead of silently picking one.
 */
export function readProductVersion(repoRoot) {
	const directory = join(repoRoot, "packages");
	if (!existsSync(directory)) {
		throw new Error(`${directory} does not exist; the product version comes from the published packages`);
	}
	const packages = getPublicWorkspacePackages(directory);
	if (packages.length === 0) throw new Error(`no published package in ${directory}; cannot derive a product version`);
	const versions = new Set(packages.map((pkg) => pkg.version));
	if (versions.size > 1) {
		throw new Error(
			`published packages are not in lockstep (${packages.map((pkg) => `${pkg.name}@${pkg.version}`).join(", ")}); ` +
				"run 'npm run version:patch|minor|major' to bring them back to one version",
		);
	}
	const [version] = [...versions];
	if (typeof version !== "string" || !SCHEMA_VERSION_PATTERN.test(version)) {
		throw new Error(`the lockstep package version ${JSON.stringify(version)} is not a SemVer version`);
	}
	return version;
}

/**
 * The versions of every component the manifest records, read from the checkout's own package.json
 * files. This is the "combination" the validator compares a manifest against.
 */
export function readProductVersions(repoRoot) {
	const extensionRoot = join(repoRoot, "extensions", "packages");
	const extensions = {};
	if (existsSync(extensionRoot)) {
		for (const entry of readdirSync(extensionRoot, { withFileTypes: true })) {
			if (!entry.isDirectory()) continue;
			const manifest = join(extensionRoot, entry.name, "package.json");
			if (!existsSync(manifest)) continue;
			const parsed = readJsonFile(manifest);
			extensions[parsed.name] = parsed.version;
		}
	}
	const sorted = {};
	for (const name of Object.keys(extensions).sort()) sorted[name] = extensions[name];
	return {
		product: readProductVersion(repoRoot),
		runtime: readPackageJson(join(repoRoot, "packages", "coding-agent")).version,
		dashboard: readPackageJson(join(repoRoot, "apps", "dashboard")).version,
		protocol: readPackageJson(join(repoRoot, "packages", "tsien-protocol")).version,
		extensions: sorted,
	};
}

function git(repoRoot, args) {
	return execFileSync("git", ["-C", repoRoot, ...args], {
		encoding: "utf8",
		stdio: ["ignore", "pipe", "pipe"],
		env: process.env,
	});
}

/**
 * The official Pi base the product was built on: the upstream tag and the full commit it resolves
 * to, read from `ref` (the `official_pi` mirror by default).
 *
 * The commit is the authoritative field; the tag is a human-readable label and can be passed
 * explicitly when the mirror carries an untagged head.
 */
export function readOfficialPiBase({ repoRoot, ref = "official_pi", tag }) {
	let commit;
	try {
		commit = git(repoRoot, ["rev-parse", "--verify", `${ref}^{commit}`]).trim();
	} catch {
		throw new Error(
			`cannot resolve the official Pi base ref '${ref}' in ${repoRoot}; fetch it or pass --upstream-ref <ref>`,
		);
	}
	let resolvedTag = tag;
	if (resolvedTag === undefined) {
		try {
			resolvedTag = git(repoRoot, ["describe", "--tags", "--abbrev=0", "--match", "v*", commit]).trim();
		} catch {
			resolvedTag = "";
		}
	}
	if (resolvedTag === "") {
		throw new Error(`no upstream tag on '${ref}' (${commit}); pass --upstream-tag <tag> to record one`);
	}
	return { tag: resolvedTag, commit };
}

/** Extra facts about the checkout a manifest is generated from; recorded in the install state. */
export function readSourceCommit(repoRoot) {
	try {
		return git(repoRoot, ["rev-parse", "HEAD"]).trim();
	} catch {
		return undefined;
	}
}

/** The manifest for the current checkout. Deterministic: same tree, same bytes. */
export function createManifest({ repoRoot = DEFAULT_REPO_ROOT, version, platforms, upstreamRef, upstreamTag } = {}) {
	const versions = readProductVersions(repoRoot);
	const lockfile = join(repoRoot, "package-lock.json");
	if (!existsSync(lockfile)) throw new Error(`${lockfile} does not exist; a manifest needs the lockfile digest`);
	const manifest = {
		schemaVersion: MANIFEST_SCHEMA_VERSION,
		product: version ?? versions.product,
		officialPiBase: readOfficialPiBase({ repoRoot, ref: upstreamRef, tag: upstreamTag }),
		runtime: versions.runtime,
		dashboard: versions.dashboard,
		extensions: versions.extensions,
		protocol: versions.protocol,
		node: process.versions.node,
		packageManager: `npm@${execNpmSync(["--version"], { encoding: "utf8" }).trim()}`,
		lockfileSha256: sha256File(lockfile),
		platforms: platforms ?? [currentPlatform()],
	};
	return manifest;
}

/** The manifest as it is stored: two-space JSON, trailing newline, keys in `MANIFEST_KEYS` order. */
export function serializeManifest(manifest) {
	// The order is rebuilt explicitly: `JSON.stringify`'s replacer array would also filter the keys of
	// nested objects (`officialPiBase`, `extensions`), silently emptying them.
	const ordered = {};
	for (const key of MANIFEST_KEYS) ordered[key] = manifest[key];
	return `${JSON.stringify(ordered, null, 2)}\n`;
}

/**
 * Writes `manifest` for its own version and returns the outcome.
 *
 * Refuses to change an existing manifest without `force`: once a tag points at it the file is
 * immutable, and a silent rewrite would break every record that cites it.
 */
export function writeManifest({ repoRoot = DEFAULT_REPO_ROOT, manifest, force = false }) {
	const path = manifestPath(repoRoot, manifest.product);
	const serialized = serializeManifest(manifest);
	if (existsSync(path)) {
		const existing = readFileSync(path, "utf8");
		if (existing === serialized) return { path, changed: false };
		if (!force) {
			throw new Error(
				`${path} already exists with different content; a published manifest is immutable. ` +
					"Pass --force only when this version has not been tagged yet.",
			);
		}
	}
	mkdirSync(join(repoRoot, RELEASES_DIRECTORY), { recursive: true });
	const temporary = `${path}.tmp-${process.pid}`;
	writeFileSync(temporary, serialized, "utf8");
	renameSync(temporary, path);
	return { path, changed: true };
}

function isPlainObject(value) {
	return typeof value === "object" && value !== null && !Array.isArray(value);
}

function checkVersionField(errors, name, value, pattern) {
	if (typeof value !== "string" || value.trim() === "") {
		errors.push(`${name} must be a non-empty string`);
		return false;
	}
	if (pattern !== undefined && !pattern.test(value)) {
		errors.push(`${name} must match ${String(pattern)}, got ${JSON.stringify(value)}`);
		return false;
	}
	return true;
}

/**
 * Schema validation of one manifest: every field present with the right type, no unknown field, and
 * (when `fileName` is given) agreement between the file name and the recorded product version.
 */
export function validateManifestSchema(manifest, { fileName } = {}) {
	const errors = [];
	if (!isPlainObject(manifest)) return ["the manifest must be a JSON object"];

	for (const key of Object.keys(manifest)) {
		if (!MANIFEST_KEYS.includes(key)) errors.push(`unknown field '${key}'`);
	}
	for (const key of MANIFEST_KEYS) {
		if (!(key in manifest)) errors.push(`missing field '${key}'`);
	}

	if (manifest.schemaVersion !== MANIFEST_SCHEMA_VERSION) {
		errors.push(`schemaVersion must be ${String(MANIFEST_SCHEMA_VERSION)}, got ${JSON.stringify(manifest.schemaVersion)}`);
	}
	const productValid = checkVersionField(errors, "product", manifest.product, SCHEMA_VERSION_PATTERN);

	const base = manifest.officialPiBase;
	if (!isPlainObject(base)) {
		errors.push("officialPiBase must be an object with tag and commit");
	} else {
		for (const key of Object.keys(base)) {
			if (key !== "tag" && key !== "commit") errors.push(`unknown field 'officialPiBase.${key}'`);
		}
		checkVersionField(errors, "officialPiBase.tag", base.tag);
		if (!checkVersionField(errors, "officialPiBase.commit", base.commit, COMMIT_PATTERN)) {
			errors.push("officialPiBase.commit must be a lowercase git commit hash");
		}
	}

	checkVersionField(errors, "runtime", manifest.runtime, SCHEMA_VERSION_PATTERN);
	checkVersionField(errors, "dashboard", manifest.dashboard, SCHEMA_VERSION_PATTERN);
	checkVersionField(errors, "protocol", manifest.protocol, SCHEMA_VERSION_PATTERN);
	checkVersionField(errors, "node", manifest.node, NODE_VERSION_PATTERN);
	checkVersionField(errors, "packageManager", manifest.packageManager, PACKAGE_MANAGER_PATTERN);
	checkVersionField(errors, "lockfileSha256", manifest.lockfileSha256, SHA256_PATTERN);

	if (!isPlainObject(manifest.extensions)) {
		errors.push("extensions must be an object of name -> exact version");
	} else {
		const names = Object.keys(manifest.extensions);
		if (names.length === 0) errors.push("extensions must list at least one extension");
		for (const name of names) {
			const version = manifest.extensions[name];
			if (typeof version !== "string" || version.trim() === "") {
				errors.push(`extensions['${name}'] must be a non-empty version string`);
				continue;
			}
			if (!SCHEMA_VERSION_PATTERN.test(version)) {
				errors.push(`extensions['${name}'] must be an exact version, got ${JSON.stringify(version)}`);
			}
		}
	}

	if (!Array.isArray(manifest.platforms)) {
		errors.push("platforms must be an array of os-arch strings");
	} else {
		if (manifest.platforms.length === 0) errors.push("platforms must list at least one os-arch");
		const seen = new Set();
		for (const value of manifest.platforms) {
			if (typeof value !== "string" || !PLATFORM_PATTERN.test(value)) {
				errors.push(`platforms entry must match ${String(PLATFORM_PATTERN)}, got ${JSON.stringify(value)}`);
				continue;
			}
			if (seen.has(value)) errors.push(`platforms lists '${value}' twice`);
			seen.add(value);
		}
	}

	if (fileName !== undefined) {
		const match = /^pitsien-v(.+)\.json$/.exec(fileName);
		if (!match) {
			errors.push(`file name '${fileName}' is not pitsien-v<version>.json`);
		} else if (productValid && match[1] !== manifest.product) {
			errors.push(`file name '${fileName}' disagrees with product ${JSON.stringify(manifest.product)}`);
		}
	}
	return errors;
}

/**
 * Content verification against a checkout: the digest and the component versions must be the ones
 * this repository actually has, and the official base must be the commit the mirror points at.
 *
 * Only the combination identity is compared. `node`, `packageManager` and `platforms` are recorded
 * facts about *where* the combination was verified, not parts of it: `npm run check:release` runs on
 * whatever machine or CI image the reviewer uses, so failing it because that machine has another Node
 * patch release would make the check machine-dependent. The installer enforces the platform
 * separately, against the machine it installs on.
 */
export function verifyManifestContent(manifest, { repoRoot, upstreamRef = "official_pi" }) {
	const errors = [];
	const lockfile = join(repoRoot, "package-lock.json");
	if (!existsSync(lockfile)) {
		errors.push(`${lockfile} does not exist, cannot verify lockfileSha256`);
	} else {
		const actual = sha256File(lockfile);
		if (actual !== manifest.lockfileSha256) {
			errors.push(
				`lockfileSha256 ${JSON.stringify(manifest.lockfileSha256)} does not match ${lockfile} (${actual}); ` +
					"the recorded combination is not this checkout",
			);
		}
	}

	const versions = readProductVersions(repoRoot);
	const mismatches = [
		["product", manifest.product, versions.product],
		["runtime", manifest.runtime, versions.runtime],
		["dashboard", manifest.dashboard, versions.dashboard],
		["protocol", manifest.protocol, versions.protocol],
	];
	for (const [name, recorded, actual] of mismatches) {
		if (recorded !== actual) errors.push(`${name} ${JSON.stringify(recorded)} does not exist in this checkout (${actual})`);
	}

	const recordedExtensions = manifest.extensions ?? {};
	const recordedNames = Object.keys(recordedExtensions);
	const actualNames = Object.keys(versions.extensions);
	for (const name of actualNames) {
		if (!recordedNames.includes(name)) errors.push(`extension '${name}' exists in this checkout but is not recorded`);
		else if (recordedExtensions[name] !== versions.extensions[name]) {
			errors.push(
				`extension '${name}' recorded ${JSON.stringify(recordedExtensions[name])} but this checkout has ${versions.extensions[name]}`,
			);
		}
	}
	for (const name of recordedNames) {
		if (!actualNames.includes(name)) errors.push(`extension '${name}' is recorded but does not exist in this checkout`);
	}

	let base;
	try {
		base = readOfficialPiBase({ repoRoot, ref: upstreamRef, tag: manifest.officialPiBase?.tag });
	} catch (error) {
		errors.push(`cannot verify officialPiBase: ${error instanceof Error ? error.message : String(error)}`);
		return errors;
	}
	if (manifest.officialPiBase?.commit !== base.commit) {
		errors.push(
			`officialPiBase.commit ${JSON.stringify(manifest.officialPiBase?.commit)} is not the commit ${upstreamRef} points at (${base.commit})`,
		);
	}
	return errors;
}

/** Full validation of one manifest: schema always, content only when asked. */
export function validateManifest(manifest, { repoRoot, fileName, verifyContent = false } = {}) {
	const errors = validateManifestSchema(manifest, { fileName });
	if (errors.length > 0 || !verifyContent) return errors;
	return [...errors, ...verifyManifestContent(manifest, { repoRoot })];
}
/**
 * The registry-wide check behind `npm run check:release`: the schema document must agree with the
 * validator, and every manifest must be valid. Content is verified for the manifest of the current
 * checkout version; historical manifests can only be schema-checked.
 */
export function checkRegistry({ repoRoot = DEFAULT_REPO_ROOT } = {}) {
	const errors = [];
	const directory = join(repoRoot, RELEASES_DIRECTORY);
	const schemaErrors = checkSchemaDocument(join(directory, "schema.json"));
	errors.push(...schemaErrors);

	const manifests = [];
	if (!existsSync(directory)) return { errors: [...errors, `${directory} does not exist`], manifests };
	const currentVersion = readProductVersions(repoRoot).product;
	for (const entry of readdirSync(directory).sort()) {
		const match = /^pitsien-v(.+)\.json$/.exec(entry);
		if (!match) continue;
		const path = join(directory, entry);
		let manifest;
		try {
			manifest = readJsonFile(path);
		} catch (error) {
			errors.push(`${entry}: not valid JSON (${error instanceof Error ? error.message : String(error)})`);
			continue;
		}
		const verifyContent = manifest?.product === currentVersion;
		const fileErrors = validateManifest(manifest, { repoRoot, fileName: entry, verifyContent });
		for (const error of fileErrors) errors.push(`${entry}: ${error}`);
		manifests.push({ file: entry, version: match[1], contentVerified: verifyContent && fileErrors.length === 0 });
	}
	return { errors, manifests };
}

/**
 * The schema document must describe exactly the field set this validator enforces. A schema that
 * drifted from the validator would document a contract nobody applies.
 */
function checkSchemaDocument(path) {
	if (!existsSync(path)) return [`${path} does not exist`];
	let schema;
	try {
		schema = readJsonFile(path);
	} catch (error) {
		return [`${path}: not valid JSON (${error instanceof Error ? error.message : String(error)})`];
	}
	const errors = [];
	if (schema.$schema === undefined) errors.push(`${path}: missing $schema`);
	if (schema.additionalProperties !== false) errors.push(`${path}: additionalProperties must be false`);
	const required = Array.isArray(schema.required) ? [...schema.required].sort() : [];
	const expected = [...MANIFEST_KEYS].sort();
	if (required.join(",") !== expected.join(",")) {
		errors.push(`${path}: required must list exactly ${expected.join(", ")}, got ${required.join(", ")}`);
	}
	const properties = isPlainObject(schema.properties) ? Object.keys(schema.properties).sort() : [];
	if (properties.join(",") !== expected.join(",")) {
		errors.push(`${path}: properties must list exactly ${expected.join(", ")}, got ${properties.join(", ")}`);
	}
	if (schema.properties?.schemaVersion?.const !== MANIFEST_SCHEMA_VERSION) {
		errors.push(`${path}: properties.schemaVersion.const must be ${String(MANIFEST_SCHEMA_VERSION)}`);
	}
	return errors;
}

class UsageError extends Error {}

function readOptions(argv) {
	const options = { repoRoot: DEFAULT_REPO_ROOT, platforms: [], json: false };
	for (let index = 0; index < argv.length; index += 1) {
		const arg = argv[index];
		if (arg === "--json") options.json = true;
		else if (arg === "--force") options.force = true;
		else if (arg === "--check") options.check = true;
		else if (arg === "--version") options.version = requireValue(argv, ++index, "--version");
		else if (arg === "--repo-root") options.repoRoot = resolve(requireValue(argv, ++index, "--repo-root"));
		else if (arg === "--upstream-ref") options.upstreamRef = requireValue(argv, ++index, "--upstream-ref");
		else if (arg === "--upstream-tag") options.upstreamTag = requireValue(argv, ++index, "--upstream-tag");
		else if (arg === "--platform") options.platforms.push(requireValue(argv, ++index, "--platform"));
		else if (arg === "--manifest") options.manifest = resolve(requireValue(argv, ++index, "--manifest"));
		else if (arg === "--help" || arg === "-h") options.help = true;
		else throw new UsageError(`Unknown argument: ${arg} (see --help)`);
	}
	return options;
}

function requireValue(argv, index, flag) {
	const value = argv[index];
	if (value === undefined || value.startsWith("--")) throw new UsageError(`${flag} needs a value`);
	return value;
}

function printHelp() {
	console.log(`Usage: node scripts/release/manifest.mjs [options]

Generates or validates releases/pitsien-v<version>.json (the immutable product manifest).

Options:
  --version <semver>       Write this product version (default: published packages' lockstep version)
  --repo-root <path>       Checkout to read (default: this script's repository)
  --upstream-ref <ref>     Ref naming the official Pi base (default: official_pi)
  --upstream-tag <tag>     Upstream tag to record (default: git describe on the ref)
  --platform <os-arch>     Verified platform; repeatable (default: this machine)
  --force                  Overwrite a manifest whose content differs
  --check                  Validate every manifest in the registry; writes nothing
  --manifest <path>        Validate one manifest file; writes nothing
  --json                   Machine-readable report on stdout
  -h, --help               This help

Exit codes: 0 valid, 1 invalid manifest or registry, 2 usage or internal error.`);
}

/** One JSON document describing what happened, for CI and the installer's pre-check. */
function report(document) {
	process.stdout.write(`${JSON.stringify({ kind: "pitsien-release-manifest-report", reportVersion: 1, ...document }, null, 2)}\n`);
}

function runValidateOne(options) {
	let manifest;
	try {
		manifest = readJsonFile(options.manifest);
	} catch (error) {
		return { ok: false, errors: [`${options.manifest}: ${error instanceof Error ? error.message : String(error)}`] };
	}
	const errors = validateManifest(manifest, {
		repoRoot: options.repoRoot,
		fileName: options.manifest.split("/").pop(),
		verifyContent: true,
	});
	return { ok: errors.length === 0, path: options.manifest, version: manifest?.product, errors };
}

function runCheck(options) {
	const { errors, manifests } = checkRegistry({ repoRoot: options.repoRoot });
	return { ok: errors.length === 0, action: "check", repoRoot: options.repoRoot, manifests, errors };
}

function runGenerate(options) {
	const manifest = createManifest({
		repoRoot: options.repoRoot,
		version: options.version,
		platforms: options.platforms.length > 0 ? options.platforms : undefined,
		upstreamRef: options.upstreamRef,
		upstreamTag: options.upstreamTag,
	});
	const errors = validateManifest(manifest, {
		repoRoot: options.repoRoot,
		fileName: manifestFileName(manifest.product),
		verifyContent: true,
	});
	if (errors.length > 0) return { ok: false, action: "generate", errors };
	const written = writeManifest({ repoRoot: options.repoRoot, manifest, force: options.force });
	return {
		ok: true,
		action: "generate",
		path: written.path,
		changed: written.changed,
		version: manifest.product,
		lockfileSha256: manifest.lockfileSha256,
		errors: [],
	};
}

function main() {
	const options = readOptions(process.argv.slice(2));
	if (options.help) {
		printHelp();
		return 0;
	}
	let outcome;
	if (options.manifest !== undefined && (options.check || options.force)) {
		throw new UsageError("--manifest validates a single file and cannot be combined with --check or --force");
	}
	if (options.manifest !== undefined) outcome = runValidateOne(options);
	else if (options.check) outcome = runCheck(options);
	else outcome = runGenerate(options);

	if (options.json) report(outcome);
	else if (outcome.ok && outcome.action === "generate") {
		console.log(
			`${outcome.changed ? "wrote" : "unchanged"} ${outcome.path} (product ${outcome.version}, lockfile ${outcome.lockfileSha256.slice(0, 12)})`,
		);
	} else if (outcome.ok) {
		const verified = outcome.manifests.filter((entry) => entry.contentVerified).map((entry) => entry.version);
		console.log(
			`${String(outcome.manifests.length)} manifest(s) valid` +
				(verified.length > 0 ? `; content verified for ${verified.join(", ")}` : "; no manifest for this version"),
		);
	} else {
		for (const error of outcome.errors) console.error(`error: ${error}`);
	}
	return outcome.ok ? 0 : 1;
}

if (process.argv[1] !== undefined && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
	process.exitCode = mainCli();
}

/** Runs the CLI and turns a failure into the documented exit code. */
function mainCli() {
	try {
		return main();
	} catch (error) {
		const usage = error instanceof UsageError;
		if (process.argv.includes("--json")) {
			report({ ok: false, exitCode: 2, error: { kind: usage ? "usage" : "internal", message: String(error?.message ?? error) } });
		} else {
			console.error(`${usage ? "usage error" : "error"}: ${String(error?.message ?? error)}`);
		}
		return 2;
	}
}