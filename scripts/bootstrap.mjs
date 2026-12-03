#!/usr/bin/env node
/**
 * bootstrap.mjs — make a checkout of this repository checkable, in one repeatable command.
 *
 * The repository holds four dependency installs: the root (`packages/*` plus the `apps/*`
 * workspaces) and three independent projects that are *not* workspace members and have their own
 * lockfile: `extensions/`, `apps/dashboard/` and `apps/dashboard/frontend/`. `npm run check` needs
 * all four, and the root `tsc` additionally needs the generated AI provider data, which `.gitignore`
 * excludes. Doing that by hand is a sequence of `npm ci` calls whose order matters and whose need
 * for a `node-pty` rebuild is invisible until the dashboard server refuses to start.
 *
 * This script owns that sequence:
 *
 * 1. `npm ci --ignore-scripts` in the root and every component that has a lockfile;
 * 2. rebuild `node-pty` in `apps/dashboard` when the platform has no prebuild (Linux) or the built
 *    binding does not load, build `apps/dashboard/frontend` when its gitignored `dist/` is absent
 *    (the dashboard backend tests serve the SPA from it), and build `apps/dashboard/dist-selfhost`
 *    when its bundle is absent (the release installer copies it as `dashboard/`, so `npm run
 *    release:install` and `scripts/release/selfhost.test.mjs` need it);
 * 3. build `packages/tsien-protocol` when its gitignored `dist/` is absent. The package is the
 *    shared live-session wire protocol; nothing in this repository imports it yet (the dashboard
 *    and the extension keep their own copies until they are switched over), so no other build step
 *    produces its output. `npm run check` type-checks its sources from `src/`, so a checkout without
 *    `dist/` still checks; this step exists so a later consumer's `import` resolves.
 * 4. hydrate `packages/ai/src/providers/data/` from the catalog revision pinned in
 *    `nix/model-catalog.json`, verified against the pin's sha256, then validate it with the package's
 *    own `check:model-data`. The pinned catalog is used instead of `npm run generate:models` because
 *    it is the snapshot the committed `*.models.ts` shards were generated from: the live catalog
 *    drifts from them and the drift fails the root type check. If `packages/ai/dist/providers/data`
 *    already exists (the package was built), the same pinned files are mirrored into it and both
 *    digests are compared, so the packed tarball cannot carry live-generated data either. The
 *    `dist` copy is never created from scratch.
 *
 * The script is idempotent: an install whose lockfile is unchanged since the last successful run is
 * skipped, and model data already believed to come from the pinned catalog is left alone. Run it as
 * often as you like.
 *
 * Usage:
 *   node scripts/bootstrap.mjs                  # full bootstrap
 *   node scripts/bootstrap.mjs --force          # reinstall and rehydrate even when nothing changed
 *   node scripts/bootstrap.mjs --only-model-data  # just step 4 (CI, after `npm run build`)
 *   node scripts/bootstrap.mjs --skip-components  # root install and model data only
 *   node scripts/bootstrap.mjs --skip-model-data  # installs only
 *
 * Environment:
 *   PI_BOOTSTRAP_MODEL_CATALOG   path to a local `models.all.json` snapshot; skips the download
 *   PI_BOOTSTRAP_OFFLINE=1       never download; use the cached snapshot and fail if there is none
 *
 * Node 22.18+ can run TypeScript entry points natively; older builds need `tsx`, which this script
 * borrows from a component's install (it is a devDependency of `extensions` and `apps/dashboard`, so
 * it is present after step 1 — no extra install). `--skip-components` therefore needs a `tsx` that
 * the root install provides, or a Node with TypeScript support.
 */
import { spawnSync } from "node:child_process";
import { createHash } from "node:crypto";
import { cpSync, existsSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { componentProjects } from "./component-deps.mjs";

const repoRoot = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const npmCommand = process.platform === "win32" ? "npm.cmd" : "npm";

/** npm flags shared by every install: no audit chatter, no funding nags, never run lifecycle scripts. */
const installArgs = ["ci", "--ignore-scripts", "--no-audit", "--no-fund"];

function readOptions(args) {
	const options = {
		force: false,
		skipComponents: false,
		skipModelData: false,
		onlyModelData: false,
	};
	for (const arg of args) {
		if (arg === "--force") options.force = true;
		else if (arg === "--skip-components") options.skipComponents = true;
		else if (arg === "--skip-model-data") options.skipModelData = true;
		else if (arg === "--only-model-data") {
			options.onlyModelData = true;
			options.skipComponents = true;
		} else if (arg === "--help" || arg === "-h") {
			console.log(readFileSync(fileURLToPath(import.meta.url), "utf8").split("*/")[0].replace(/^.*?\/\*\*/s, ""));
			process.exit(0);
		} else {
			throw new Error(`Unknown argument: ${arg} (see --help)`);
		}
	}
	return options;
}

function log(message) {
	console.log(`[bootstrap] ${message}`);
}

/** Runs a command to completion, inheriting stdio so its own diagnostics stay in the log. */
function run(command, args, options = {}) {
	const result = spawnSync(command, args, { stdio: "inherit", cwd: repoRoot, ...options });
	if (result.error) throw new Error(`${command} ${args.join(" ")} could not start: ${result.error.message}`);
	if (result.status !== 0) throw new Error(`${command} ${args.join(" ")} exited ${result.status}`);
}

function sha256(bytes) {
	return createHash("sha256").update(bytes).digest("hex");
}

/** Marker recording which lockfile the current `node_modules` was installed from. */
function installMarker(directory) {
	return join(directory, "node_modules", ".pi-bootstrap-lock");
}

/** Installs `directory` unless the lockfile digest it was installed from is still current. */
function installProject(name, directory, force) {
	const lockPath = join(directory, "package-lock.json");
	if (!existsSync(lockPath)) {
		log(`${name}: no package-lock.json, nothing to install`);
		return;
	}

	const digest = sha256(readFileSync(lockPath));
	const marker = installMarker(directory);
	if (!force && existsSync(join(directory, "node_modules")) && existsSync(marker)) {
		if (readFileSync(marker, "utf8").trim() === digest) {
			log(`${name}: dependencies already match package-lock.json, skipping npm ci`);
			return;
		}
	}

	log(`${name}: npm ci --ignore-scripts`);
	run(npmCommand, installArgs, { cwd: directory });
	mkdirSync(dirname(marker), { recursive: true });
	writeFileSync(marker, `${digest}\n`);
}

/** True when `require("node-pty")` loads in `apps/dashboard`, i.e. a binding for this ABI exists. */
function nodePtyLoads(dashboard) {
	const probe = spawnSync(process.execPath, ["-e", "require('node-pty')"], {
		cwd: dashboard,
		stdio: ["ignore", "ignore", "pipe"],
		encoding: "utf8",
	});
	if (probe.status === 0) return true;
	nodePtyLoadError = probe.stderr.trim().split("\n").slice(-3).join("\n");
	return false;
}

let nodePtyLoadError = "";

/**
 * Rebuilds `node-pty` when the binding for this platform is absent or unusable.
 *
 * `npm ci --ignore-scripts` skips node-pty's `install` script (`prebuild.js || node-gyp rebuild`).
 * The published tarball ships prebuilds for darwin and win32 only, so on Linux the module cannot
 * load until it is rebuilt. Nothing in the check itself imports the binding (the backend tests mock
 * it), but starting the dashboard — including the health smoke in FINAL-CHECKS — does, so leaving it
 * broken would turn a passing check into a server that dies at import time.
 */
function ensureNodePty(dashboard, force) {
	const packageJson = join(dashboard, "node_modules", "node-pty", "package.json");
	if (!existsSync(packageJson)) {
		log("dashboard: node-pty is not installed, skipping native rebuild");
		return;
	}

	if (!force && nodePtyLoads(dashboard)) {
		log("dashboard: node-pty loads, native rebuild not needed");
		return;
	}

	log("dashboard: rebuilding node-pty for this platform");
	if (nodePtyLoadError) log(`dashboard: node-pty load error was:\n${nodePtyLoadError}`);
	run(npmCommand, ["rebuild", "node-pty", "--no-audit", "--no-fund"], { cwd: dashboard });
	if (!nodePtyLoads(dashboard)) {
		throw new Error(
			`node-pty still does not load after npm rebuild${nodePtyLoadError ? `:\n${nodePtyLoadError}` : ""}\n` +
				"Native builds need python3, make and a C++ toolchain (build-essential).",
		);
	}
	log("dashboard: node-pty loads after rebuild");
}

/**
 * Builds `packages/tsien-protocol` when its `dist/` is absent.
 *
 * `dist/` is gitignored and the package is not part of the root `npm run build` chain, so a fresh
 * checkout has sources that type-check but no importable output. The build is only run when the
 * output is missing: a stale `dist/` is the package's own concern, as with the dashboard SPA.
 */
function ensureTsienProtocolBuild(force) {
	const protocolDir = join(repoRoot, "packages", "tsien-protocol");
	if (!existsSync(join(protocolDir, "tsconfig.build.json"))) {
		log("tsien-protocol: no package sources, skipping the build");
		return;
	}
	if (!force && existsSync(join(protocolDir, "dist", "index.js"))) {
		log("tsien-protocol: dist/index.js present, skipping the build");
		return;
	}

	log("tsien-protocol: building dist/ with the root TypeScript");
	run(process.execPath, [join(repoRoot, "node_modules", "typescript", "bin", "tsc"), "-p", "tsconfig.build.json"], {
		cwd: protocolDir,
	});
	if (!existsSync(join(protocolDir, "dist", "index.js"))) {
		throw new Error("tsien-protocol build finished without producing dist/index.js");
	}
	log("tsien-protocol: dist/ built");
}

/**
 * Builds `apps/dashboard/frontend` when its bundle is absent.
 *
 * `frontend/dist/` is gitignored, and `backend/server.ts` serves the SPA from it
 * (`express.static(DIST_DIR)` + `res.sendFile(DIST_DIR/index.html)`), so on a fresh checkout
 * `backend/__tests__/server-routes.test.js` gets 404 where it expects `200` from the SPA fallback.
 * The root `npm run build` does not cover the dashboard, so without this step `npm run check` fails
 * on a clean clone while passing on a machine that once built the frontend by hand.
 *
 * The bundle is only rebuilt when it is missing: a stale bundle is the frontend's own concern.
 */
function ensureDashboardFrontend(force) {
	const frontend = join(repoRoot, "apps", "dashboard", "frontend");
	if (!existsSync(join(frontend, "package.json"))) {
		log("dashboard-frontend: no package.json, skipping the SPA build");
		return;
	}
	if (!force && existsSync(join(frontend, "dist", "index.html"))) {
		log("dashboard-frontend: dist/index.html present, skipping the SPA build");
		return;
	}

	log("dashboard-frontend: building the SPA bundle that backend tests serve from dist/");
	run(npmCommand, ["run", "build", "--no-audit", "--no-fund"], { cwd: frontend });
	if (!existsSync(join(frontend, "dist", "index.html"))) {
		throw new Error("dashboard-frontend build finished without producing dist/index.html");
	}
	log("dashboard-frontend: SPA bundle built");
}

/**
 * Builds the dashboard's self-host bundle when it is absent.
 *
 * `apps/dashboard/dist-selfhost/` is a gitignored build product: one esbuild bundle (`server.mjs`,
 * every dependency inlined except `node-pty`) plus the node-pty binding. An installed release copies
 * it as `dashboard/`, so without it `scripts/release/install.mjs` refuses to install (`no built
 * output`) and `scripts/release/selfhost.test.mjs` has nothing to start. It is also the only build
 * product that needs the root `esbuild`, provided by the root install, and the SDK's self-contained
 * `dist/bundle/index.js`, produced by `npm run build`. Bootstrap skips this step when the SDK bundle
 * is absent; the dashboard bundle can be built after `npm run build`.
 *
 * Only built when missing: a stale bundle is the dashboard's own concern, as with the SPA bundle, and
 * rebuilding 13 MB on every bootstrap would make the idempotent path slow for no benefit.
 */
function ensureDashboardSelfhost(force) {
	const bundle = join(repoRoot, "apps", "dashboard", "dist-selfhost", "server.mjs");
	const script = join(repoRoot, "scripts", "release", "build-dashboard.mjs");
	const sdkBundle = join(repoRoot, "packages", "coding-agent", "dist", "bundle", "index.js");
	if (!existsSync(script)) {
		log("dashboard-selfhost: no build script, skipping the bundle");
		return;
	}
	if (!existsSync(sdkBundle)) {
		log("dashboard-selfhost: coding-agent bundle absent, skipping (run npm run build first)");
		return;
	}
	if (!force && existsSync(bundle)) {
		log("dashboard-selfhost: dist-selfhost/server.mjs present, skipping the bundle build");
		return;
	}

	log("dashboard-selfhost: building the self-host bundle the release install copies");
	run(process.execPath, [script], { cwd: repoRoot });
	if (!existsSync(bundle)) {
		throw new Error("build-dashboard.mjs finished without producing apps/dashboard/dist-selfhost/server.mjs");
	}
	log("dashboard-selfhost: self-host bundle built");
}

/** The `tsx` ESM loader bundled in a component's install, or `undefined`. */
function findTsxLoader() {
	const candidates = [
		...componentProjects.map((project) => join(repoRoot, project.directory, "node_modules", "tsx", "dist", "loader.mjs")),
		join(repoRoot, "node_modules", "tsx", "dist", "loader.mjs"),
	];
	return candidates.find((candidate) => existsSync(candidate));
}

/** Environment for running a TypeScript entry point without installing a root `tsx`. */
function typescriptEnv() {
	const loader = findTsxLoader();
	if (loader) {
		const preload = `--import ${pathToFileURL(loader).href}`;
		const existing = process.env.NODE_OPTIONS ?? "";
		return { ...process.env, NODE_OPTIONS: existing ? `${existing} ${preload}` : preload };
	}
	if (process.features.typescript) {
		log("no tsx found, using this Node's built-in TypeScript support");
		return { ...process.env };
	}
	throw new Error(
		"No TypeScript runner available: no component install provides tsx and this Node build has no TypeScript support.\n" +
			"Install the component dependencies first (drop --skip-components), or use Node >= 22.18.",
	);
}

/** Runs a package script in `packages/ai`, returning its exit status and captured output. */
function runAiScript(script, extraArgs, env, { quiet = false } = {}) {
	const result = spawnSync(npmCommand, ["run", script, ...(extraArgs.length > 0 ? ["--", ...extraArgs] : [])], {
		cwd: join(repoRoot, "packages", "ai"),
		env,
		stdio: quiet ? ["ignore", "pipe", "pipe"] : "inherit",
		encoding: "utf8",
	});
	if (result.error) throw new Error(`npm run ${script} could not start: ${result.error.message}`);
	return result;
}

/** The provider data directory that .gitignore excludes and every `*.models.ts` shard imports. */
const modelDataDir = join(repoRoot, "packages", "ai", "src", "providers", "data");

/**
 * The build output `packages/ai`'s `build:offline` copies the provider data into and `npm pack` ships.
 *
 * It only exists once the package has been built. Bootstrap never creates it: a checkout that has
 * not run `npm run build` has no `dist` to keep in step, and inventing one would hand `tsc`/
 * `npm pack` a half-populated output tree.
 */
const distModelDataDir = join(repoRoot, "packages", "ai", "dist", "providers", "data");

/** Directory holding everything this script caches or remembers; `.gitignore` excludes `.artifacts/`. */
const bootstrapStateDir = join(repoRoot, ".artifacts", "bootstrap");

/** The catalog revision pinned in `nix/model-catalog.json`. */
function pinnedRevision() {
	return JSON.parse(readFileSync(join(repoRoot, "nix", "model-catalog.json"), "utf8")).revision;
}

/** True when `packages/ai/src/providers/data/` is internally consistent. */
function modelDataValid(env) {
	if (!existsSync(modelDataDir)) return false;
	const result = runAiScript("check:model-data", [], env, { quiet: true });
	if (result.status !== 0) {
		const firstLine = `${result.stderr ?? ""}`.trim().split("\n")[0];
		if (firstLine) log(`model data is not usable yet: ${firstLine}`);
	}
	return result.status === 0;
}

/**
 * Content digest of a directory's JSON files, by sorted name, so it is independent of mtime.
 *
 * The digest is what distinguishes data hydrated from the pinned catalog from data generated
 * against the live catalog. `check:model-data` cannot make that distinction: it validates the data
 * against its own manifest, so a live-generated directory that drifted from the committed
 * `*.models.ts` shards still passes. Testing for the pinned digest is what keeps a later run from
 * leaving drifted data in place.
 */
function directoryDigest(directory) {
	const hash = createHash("sha256");
	for (const name of readdirSync(directory).filter((entry) => entry.endsWith(".json")).sort()) {
		hash.update(name).update("\0").update(readFileSync(join(directory, name))).update("\0");
	}
	return hash.digest("hex");
}

/**
 * Mirror the pinned `src/providers/data` into `dist/providers/data` when the package has been built.
 *
 * `packages/ai`'s `build` copies the committed `src/providers/data` into `dist/providers` (it no
 * longer regenerates the data from the live catalog; `files: ["dist"]` means that copy is what gets
 * packed. CI's order is `build` and then `bootstrap:model-data`, so re-pinning only `src` used to
 * leave a drifted `dist` inside the same job. Copying here makes the packed data pinned again.
 *
 * Nothing is created when `dist/providers/data` is absent: the package simply has not been built,
 * and a later `npm run build` copies from the now-pinned `src`. When it is present, the copy is
 * verified by digest so a silent partial copy cannot pass as success.
 */
function syncDistModelData() {
	if (!existsSync(distModelDataDir)) {
		log("model data: packages/ai/dist/providers/data absent (package not built), nothing to mirror");
		return;
	}
	const expected = directoryDigest(modelDataDir);
	rmSync(distModelDataDir, { recursive: true, force: true });
	cpSync(modelDataDir, distModelDataDir, { recursive: true });
	const actual = directoryDigest(distModelDataDir);
	if (actual !== expected) {
		throw new Error(`dist/providers/data digest ${actual} does not match src/providers/data ${expected}`);
	}
	log(`model data: mirrored src/providers/data into dist/providers/data (digest ${actual.slice(0, 12)})`);
}

/** Remembers which catalog revision produced the current model data. */
function readModelDataMarker() {
	const path = join(bootstrapStateDir, "model-data.json");
	if (!existsSync(path)) return undefined;
	try {
		const marker = JSON.parse(readFileSync(path, "utf8"));
		return typeof marker?.revision === "string" && typeof marker?.digest === "string" ? marker : undefined;
	} catch {
		return undefined;
	}
}

function writeModelDataMarker(revision, digest) {
	mkdirSync(bootstrapStateDir, { recursive: true });
	writeFileSync(join(bootstrapStateDir, "model-data.json"), `${JSON.stringify({ revision, digest }, null, 2)}\n`);
}

/** A verified local copy of the catalog pinned in `nix/model-catalog.json`. */
async function pinnedCatalogPath() {
	if (process.env.PI_BOOTSTRAP_MODEL_CATALOG) {
		const explicit = resolve(process.env.PI_BOOTSTRAP_MODEL_CATALOG);
		if (!existsSync(explicit)) throw new Error(`PI_BOOTSTRAP_MODEL_CATALOG does not exist: ${explicit}`);
		log(`using the catalog snapshot at ${explicit}`);
		return explicit;
	}

	const revision = pinnedRevision();
	const expected = revision.replace(/^sha256-/, "");
	const cacheDir = bootstrapStateDir;
	const cachePath = join(cacheDir, `model-catalog-${expected}.json`);
	const cacheMatches = () => existsSync(cachePath) && sha256(readFileSync(cachePath)) === expected;

	if (cacheMatches()) {
		log(`using the cached pinned catalog (rev ${expected.slice(0, 12)})`);
		return cachePath;
	}

	if (process.env.PI_BOOTSTRAP_OFFLINE === "1") {
		throw new Error(
			`PI_BOOTSTRAP_OFFLINE=1 but no cached catalog at ${cachePath}.\n` +
				`Download it once with:\n  curl -sS "https://pi.dev/api/models/revisions/${revision}?types=chat,image,classifier" -o '${cachePath}'`,
		);
	}

	const url = `https://pi.dev/api/models/revisions/${revision}?types=chat,image,classifier`;
	log(`downloading the pinned catalog ${expected.slice(0, 12)} from pi.dev`);
	let bytes;
	try {
		const response = await fetch(url, { signal: AbortSignal.timeout(120_000) });
		if (!response.ok) throw new Error(`HTTP ${response.status}`);
		bytes = Buffer.from(await response.arrayBuffer());
	} catch (error) {
		throw new Error(
			`Could not download the pinned model catalog (${error instanceof Error ? error.message : String(error)}).\n` +
				`Fix the network, pass PI_BOOTSTRAP_MODEL_CATALOG=<models.all.json>, or run \`npm run hydrate:model-data\`\n` +
				"(live catalog: it may drift from the committed provider shards and fail the type check).",
		);
	}

	const actual = sha256(bytes);
	if (actual !== expected) {
		throw new Error(
			`Pinned catalog hash mismatch: nix/model-catalog.json pins ${expected}, pi.dev returned ${actual}.\n` +
				"The pin or the served bytes changed; do not bypass this check.",
		);
	}

	mkdirSync(cacheDir, { recursive: true });
	writeFileSync(cachePath, bytes);
	log(`cached the pinned catalog at ${cachePath}`);
	return cachePath;
}

async function ensureModelData(force) {
	const env = typescriptEnv();
	const revision = pinnedRevision();
	const current = existsSync(modelDataDir) ? directoryDigest(modelDataDir) : undefined;
	const marker = readModelDataMarker();

	if (!force && current !== undefined && marker?.revision === revision && marker.digest === current) {
		log(`model data: already hydrated from the pinned catalog (${revision.slice(7, 19)}), skipping`);
		// The source is pinned, but a `dist/` left over from an earlier `npm run build` may still
		// hold live-generated data. Re-sync it here so the skip path is as safe as a fresh hydrate.
		syncDistModelData();
		return;
	}
	if (!force && current !== undefined) {
		log(
			marker === undefined
				? "model data: no record of a pinned hydration, rehydrating"
				: "model data: data does not match the pinned catalog (live generation or a different revision?), rehydrating",
		);
	}

	const catalog = await pinnedCatalogPath();
	log("model data: hydrating packages/ai/src/providers/data from the pinned catalog");
	const hydrate = runAiScript("hydrate-model-data:pinned", [catalog], env);
	if (hydrate.status !== 0) throw new Error(`model data hydration exited ${hydrate.status}`);

	// `check:model-data` proves the hydrated directory is self-consistent; the digest below records
	// which revision produced it so the next run can skip without re-reading the catalog.
	if (!modelDataValid(env)) throw new Error("model data validation failed after hydration");
	writeModelDataMarker(revision, directoryDigest(modelDataDir));
	log("model data: hydrated from the pinned catalog and validated");
	syncDistModelData();
}

async function main() {
	const options = readOptions(process.argv.slice(2));

	if (!options.skipComponents) {
		installProject("root", repoRoot, options.force);
		ensureTsienProtocolBuild(options.force);
		for (const project of componentProjects) {
			installProject(project.name, join(repoRoot, project.directory), options.force);
		}
		ensureNodePty(join(repoRoot, "apps", "dashboard"), options.force);
		ensureDashboardFrontend(options.force);
		ensureDashboardSelfhost(options.force);
	}

	if (!options.skipModelData) await ensureModelData(options.force);

	log("done");
}

main().catch((error) => {
	console.error(`[bootstrap] ${error instanceof Error ? error.message : String(error)}`);
	process.exitCode = 1;
});