/**
 * What goes into one installed release directory (design §14.1).
 *
 * The install directory is not a copy of the checkout. It holds the built output of the two
 * runnable components (the Pi runtime and the dashboard), the extension sources the agent loads, the
 * product manifest that was verified, and the documents a user needs to identify the install.
 * Dependency trees, secrets, data and logs stay out:
 *
 * - `node_modules` is deliberately excluded. It is 789 MB of workspace links and third-party
 *   packages, it is not reproducible from the release bytes, and a copy would silently mix the
 *   checkout's hoisting with the installed version. Hydrating dependencies into a release is the job
 *   of the (not yet written) `pitsien update`, which runs the recorded package manager.
 * - `.env`, `dashboard.env`, `stack.json` and the agent directory are never read or copied; the
 *   installer only creates `<prefix>/shared/`, which is where the machine keeps those.
 *
 * Every source path is relative to the repository root, so one layout describes a checkout, a test
 * fixture and the tree an install produces.
 */
import { createHash } from "node:crypto";
import { execFileSync } from "node:child_process";
import { existsSync, readdirSync, readFileSync, statSync } from "node:fs";
import { join, resolve } from "node:path";

/** File recording what one release directory contains; written by the installer, read by doctor/rollback. */
export const INSTALL_STATE_FILE = "install.json";

/** The `current` entry point, relative to the install prefix. */
export const CURRENT_LINK = "current";

/** Directory a machine keeps across a switch (§14.1): created, never pruned, never inspected. */
export const SHARED_DIRECTORY = "shared";

/**
 * The copy list: `from` is relative to the repository, `to` relative to the release directory.
 * `exclude` drops top-level entries of a copied directory — the extensions' `test` directories are
 * megabytes of fixtures that no install runs.
 */
export function requiredCopies() {
	return [
		{ from: "packages/coding-agent/dist", to: "runtime/dist", what: "Pi runtime bundle" },
		{ from: "packages/coding-agent/package.json", to: "runtime/package.json", what: "Pi runtime manifest" },
		{ from: "package.json", to: "workspace/package.json", what: "workspace package.json" },
		{ from: "package-lock.json", to: "workspace/package-lock.json", what: "workspace lockfile" },
		{ from: "apps/dashboard/dist", to: "dashboard/dist", what: "dashboard backend build" },
		{ from: "apps/dashboard/frontend/dist", to: "dashboard/frontend-dist", what: "dashboard frontend build" },
		{ from: "apps/dashboard/package.json", to: "dashboard/package.json", what: "dashboard manifest" },
		{ from: "extensions/packages", to: "extensions", what: "extension sources", exclude: ["test"] },
	];
}

function statKind(path) {
	try {
		const stat = statSync(path);
		if (stat.isDirectory()) return "directory";
		if (stat.isFile()) return "file";
		return "other";
	} catch {
		return undefined;
	}
}

/**
 * The release tree for a checkout, as data: where the source is (`repoRoot`), what to copy, what is
 * missing, and a digest of the copied source bytes. A non-empty `missing` means the checkout was not
 * built, which the installer refuses. `repoRoot` is part of the layout so a consumer of `files` never
 * has to carry the checkout root separately — the installer copies `repoRoot` + `files[i].from`.
 */
export function describeInstalledTree({ repoRoot }) {
	const root = resolve(repoRoot);
	const files = [];
	const missing = [];
	for (const entry of requiredCopies()) {
		const source = join(root, entry.from);
		if (!existsSync(source)) {
			missing.push(entry.from);
			continue;
		}
		files.push(entry);
	}
	return {
		repoRoot: root,
		files,
		missing,
		sourceCommit: readGitCommit(root),
		buildTreeSha256: digestSources(root, files),
	};
}

function readGitCommit(repoRoot) {
	try {
		return execFileSync("git", ["-C", repoRoot, "rev-parse", "HEAD"], {
			encoding: "utf8",
			stdio: ["ignore", "pipe", "pipe"],
		}).trim();
	} catch {
		return undefined;
	}
}

/** Digest over the build inputs an install copies: relative path, then bytes, in sorted order. */
export function digestSources(repoRoot, files) {
	const hash = createHash("sha256");
	const walk = (path, relative, exclude) => {
		const kind = statKind(path);
		if (kind === "directory") {
			for (const name of readdirSync(path).sort()) {
				if (exclude?.includes(name)) continue;
				walk(join(path, name), `${relative}/${name}`, undefined);
			}
			return;
		}
		if (kind !== "file") return;
		hash.update(`f\0${relative}\0`);
		hash.update(readFileSync(path));
		hash.update("\0");
	};
	for (const entry of files) walk(join(repoRoot, entry.from), entry.from, entry.exclude);
	return hash.digest("hex");
}