#!/usr/bin/env node
/**
 * The dependency closure a release directory needs to be self-sufficient (design §14.1, stage F).
 *
 * Why a release needs dependencies at all. The installed tree is not a checkout: it holds the built
 * Pi runtime, the self-hosted dashboard bundle and the extension *sources* the agent loads through
 * jiti. The runtime is one esbuild bundle, but `jiti/static` is loaded with a run-time
 * `createRequire(...)("jiti")` and each extension imports bare specifiers of its own, so the
 * installed tree must carry a `node_modules` of its own:
 *
 * - `jiti` has to sit at `<release>/node_modules/jiti`: the runtime bundle resolves it from
 *   `<release>/runtime/dist/bundle/chunks/`, and an extension resolves it from
 *   `<release>/extensions/packages/<pkg>/src/`. `<release>/node_modules` is the only place both
 *   lookup chains reach (see `reports/JITI_PLACEMENT_EXPERIMENT.md`).
 * - the extensions import each other by bare package name (`pi-tsien-shared/src/lib/...`,
 *   `pi-tsien-observation-pack/src/core.ts`), so the packages of this repository are installed into
 *   the same `node_modules` — as real directories, not symlinks: `install.mjs` digests the installed
 *   tree with `readdirSync(withFileTypes)` + `readFileSync`, and a symlinked package would either be
 *   read as a file (`EISDIR`) or silently point back at the build machine.
 *
 * Traversal follows Node's algorithm, not npm's tree: a package inside another package's
 * `node_modules` wins, and the flat roots recorded in `DEPENDENCY_ROOTS` are the fallback. Any
 * dependency found only in a hoisted root is still copied (the installed tree is flat, which is
 * exactly the layout the hoisted resolution assumed). Conflicting versions of one name cannot
 * coexist flat, so the first resolution wins and the conflict is recorded, never silently ignored.
 *
 * Copying is filtered: `docs`, `test`, `tests`, `fixtures`, `__tests__`, `prebuilds` and nested
 * `node_modules` trees of a package are dropped (the nested ones are copied separately, flattened).
 * Everything is dereferenced, so no link of the checkout survives into the install.
 *
 * Usage:
 *   node scripts/release/deps.mjs                       # name@version and total bytes on stdout
 *   node scripts/release/deps.mjs --json                # one JSON object
 *   node scripts/release/deps.mjs --repo-root <path>    # resolve from another checkout
 *   node scripts/release/deps.mjs --dest <path>         # also copy into <path>/node_modules
 *
 * Exit codes: 0 closure complete, 1 a root package is not installed, 2 usage error.
 */
import { cpSync, mkdirSync, readdirSync, readFileSync, rmSync, statSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

/** Directory of the checkout this script belongs to, for the default `--repo-root`. */
const DEFAULT_REPO_ROOT = dirname(dirname(dirname(fileURLToPath(import.meta.url))));

/** Name of the installed dependency directory, relative to the release directory. */
export const DEPENDENCY_DIRECTORY = "node_modules";

/**
 * The roots of the closure, as `{ name, kind }`.
 *
 * `runtime` — installed by Pi's extension loader at run time (jiti, plus the typebox alias fallback);
 * `extension` — imported by extension sources; `package` — this repository's own extension
 * packages, which the extensions import by bare name.
 *
 * `typebox` is listed although Pi's jiti alias maps `typebox` to the runtime's own copy: the alias
 * only covers what the loader resolves, and a `require` from inside a copied package (amaro,
 * jsdom's dependencies) must still resolve. Keeping one copy in the release is cheaper than
 * reasoning about which resolution path each importer takes.
 */
export const DEPENDENCY_ROOTS = [
	{ name: "jiti", kind: "runtime" },
	{ name: "typebox", kind: "runtime" },
	{ name: "yaml", kind: "extension" },
	{ name: "jsdom", kind: "extension" },
	{ name: "turndown", kind: "extension" },
	{ name: "turndown-plugin-gfm", kind: "extension" },
	{ name: "@mozilla/readability", kind: "extension" },
	{ name: "amaro", kind: "extension" },
	{ name: "pi-tsien-shared", kind: "package" },
	{ name: "pi-tsien-observation-pack", kind: "package" },
	{ name: "pi-tsien-default-system-prompt", kind: "package" },
	{ name: "pi-tsien-subagent-workbench", kind: "package" },
	{ name: "pi-tsien-trajectory-recorder", kind: "package" },
];

/**
 * Directory names never copied out of a dependency: no install runs the tests or fixtures of a
 * third-party package, and its own `node_modules` is flattened by this module instead.
 */
export const SKIPPED_DIRECTORY_NAMES = ["docs", "fixtures", "__tests__", "test", "tests", "prebuilds", "node_modules"];

/** Where a package may live, in resolution order: the extension project first, then the workspace root. */
export function dependencySearchRoots(repoRoot) {
	return [join(repoRoot, "extensions", "node_modules"), join(repoRoot, "node_modules")];
}

function readManifest(directory) {
	try {
		return JSON.parse(readFileSync(join(directory, "package.json"), "utf8"));
	} catch {
		return undefined;
	}
}

/** Locates one package the way Node does: inside the importer first, then the flat roots. */
function locate(name, { fromDirectory, searchRoots }) {
	const candidates = fromDirectory === undefined ? [] : [join(fromDirectory, "node_modules", name)];
	for (const root of searchRoots) candidates.push(join(root, name));
	for (const candidate of candidates) {
		let isFile = false;
		try {
			isFile = statSync(join(candidate, "package.json")).isFile();
		} catch {
			isFile = false;
		}
		if (isFile) return candidate;
	}
	return undefined;
}

/** Bytes of a directory tree, applying the same filter as the copy, so the number is what is installed. */
export function dependencyBytes(directory) {
	let total = 0;
	const stat = statSync(directory); // follows a symlink: the installed copy is the target's bytes
	if (stat.isFile()) return stat.size;
	if (!stat.isDirectory()) return 0;
	for (const entry of readdirSync(directory, { withFileTypes: true })) {
		if (entry.isDirectory()) {
			if (SKIPPED_DIRECTORY_NAMES.includes(entry.name)) continue;
			total += dependencyBytes(join(directory, entry.name));
			continue;
		}
		if (entry.isSymbolicLink()) {
			total += dependencyBytes(join(directory, entry.name));
			continue;
		}
		if (entry.isFile()) total += statSync(join(directory, entry.name)).size;
	}
	return total;
}

/**
 * The closure of `DEPENDENCY_ROOTS`, resolved against one checkout.
 *
 * Returns the packages in sorted order as `{ name, version, bytes, source }`, the byte total, the
 * unresolved roots, and any version conflict a flat install cannot represent. `missing` non-empty
 * means the checkout has not run `npm ci` (or its `extensions/` install), which makes an install
 * unrepresentable rather than merely incomplete.
 */
export function describeDependencies({ repoRoot = DEFAULT_REPO_ROOT, roots = DEPENDENCY_ROOTS } = {}) {
	const searchRoots = dependencySearchRoots(repoRoot);
	const resolved = new Map();
	const conflicts = [];
	const missing = [];
	const queue = roots.map((root) => ({ name: root.name, fromDirectory: undefined, root: true }));
	while (queue.length > 0) {
		const { name, fromDirectory, root } = queue.shift();
		const source = locate(name, { fromDirectory, searchRoots });
		if (source === undefined) {
			missing.push({ name, from: fromDirectory ?? searchRoots[0], root: root === true });
			continue;
		}
		const manifest = readManifest(source) ?? {};
		const version = typeof manifest.version === "string" ? manifest.version : undefined;
		const previous = resolved.get(name);
		if (previous !== undefined) {
			if (previous.version !== version) conflicts.push({ name, kept: previous.version, dropped: version, source });
			continue;
		}
		resolved.set(name, { name, version, source, root: root === true });
		const dependencies = manifest.dependencies !== null && typeof manifest.dependencies === "object" ? manifest.dependencies : {};
		for (const dependency of Object.keys(dependencies).sort()) {
			queue.push({ name: dependency, fromDirectory: source, root: false });
		}
	}
	const packages = [...resolved.values()]
		.map((entry) => ({ ...entry, bytes: dependencyBytes(entry.source) }))
		.sort((left, right) => (left.name < right.name ? -1 : left.name > right.name ? 1 : 0));
	const bytes = packages.reduce((total, entry) => total + entry.bytes, 0);
	return { packages, bytes, missing, conflicts };
}

function copyFilter(source) {
	return !SKIPPED_DIRECTORY_NAMES.includes(source.split("/").pop() ?? "");
}

/**
 * Copies a described closure into `<destination>/node_modules`, flattening it.
 *
 * Real files only: `dereference` turns the checkout's workspace symlinks into directories, and a
 * target directory is removed first so a re-install into the same staging directory cannot mix two
 * versions. Returns the names that were written, in the order they were copied.
 */
export function writeDependencies({ packages, destination }) {
	const target = join(destination, DEPENDENCY_DIRECTORY);
	mkdirSync(target, { recursive: true });
	const written = [];
	for (const entry of packages) {
		const copy = join(target, entry.name);
		rmSync(copy, { recursive: true, force: true });
		mkdirSync(dirname(copy), { recursive: true });
		cpSync(entry.source, copy, { recursive: true, dereference: true, filter: copyFilter });
		written.push(entry.name);
	}
	return written;
}

/** The `install.json` record: name, version and bytes per package, sorted, plus the total. */
export function dependencyRecord(dependencies) {
	return {
		resolvedDependencies: dependencies.packages.map((entry) => ({
			name: entry.name,
			version: entry.version ?? null,
			bytes: entry.bytes,
		})),
		depsBytes: dependencies.bytes,
	};
}

function printUsage() {
	console.log(`Usage: node scripts/release/deps.mjs [options]

Prints the dependency closure an installed release needs, resolved from one checkout.

Options:
  --repo-root <path>  Checkout to resolve from (default: this script's repository)
  --dest <path>       Also copy the closure into <path>/node_modules
  --json              Machine-readable report on stdout
  -h, --help          This help

Exit codes: 0 closure complete, 1 a required package is not installed, 2 usage error.`);
}

function main(argv) {
	const options = { repoRoot: DEFAULT_REPO_ROOT, destination: undefined, json: false, help: false };
	for (let index = 0; index < argv.length; index += 1) {
		const arg = argv[index];
		if (arg === "--json") options.json = true;
		else if (arg === "-h" || arg === "--help") options.help = true;
		else if (arg === "--repo-root" || arg === "--dest") {
			const value = argv[++index];
			if (value === undefined || value.startsWith("--")) {
				console.error(`usage error: ${arg} needs a value`);
				return 2;
			}
			if (arg === "--repo-root") options.repoRoot = resolve(value);
			else options.destination = resolve(value);
		} else {
			console.error(`usage error: unknown argument ${arg} (see --help)`);
			return 2;
		}
	}
	if (options.help) {
		printUsage();
		return 0;
	}
	const dependencies = describeDependencies({ repoRoot: options.repoRoot });
	const written = options.destination === undefined ? [] : writeDependencies({ ...dependencies, destination: options.destination });
	const report = {
		kind: "pitsien-release-dependencies",
		reportVersion: 1,
		repoRoot: options.repoRoot,
		...dependencyRecord(dependencies),
		conflicts: dependencies.conflicts,
		missing: dependencies.missing,
		...(options.destination === undefined ? {} : { destination: options.destination, written }),
	};
	if (options.json) {
		console.log(JSON.stringify(report, null, 2));
	} else {
		for (const entry of report.resolvedDependencies) console.log(`${entry.name}@${entry.version ?? "?"}\t${entry.bytes}`);
		console.log(`packages=${report.resolvedDependencies.length} bytes=${report.depsBytes}`);
		for (const conflict of report.conflicts) console.log(`conflict ${conflict.name}: kept ${conflict.kept}, dropped ${conflict.dropped}`);
		for (const entry of report.missing) console.error(`missing ${entry.name} (searched from ${entry.from})`);
	}
	return dependencies.missing.length === 0 ? 0 : 1;
}

if (process.argv[1] !== undefined && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
	process.exitCode = main(process.argv.slice(2));
}