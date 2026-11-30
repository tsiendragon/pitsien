/**
 * A known-good installation tree, built in a temp directory, for the doctor's own self-test.
 *
 * The doctor's verdict depends on the machine (`~/.pi/agent`, `~/pi-stack/pitsien`), which makes it
 * useless as a regression test on its own: it would pass or fail with whatever the developer happens
 * to have installed. This module builds the smallest tree every check accepts — one workspace
 * package with a `dist/`, the three component installs, a declaration and a `settings.json` that
 * agree, matching protocol constants on both sides, one env file, every data directory, and two
 * retained releases behind a `current` symlink — so `scripts/doctor.test.mjs` can assert exit 0 and,
 * by breaking one file at a time, assert that the exit code moves.
 */
import { mkdirSync, mkdtempSync, symlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

import { isolatedGitEnv, runGit } from "../test/git-isolation.mjs";

const PROTOCOL_CONSTANTS = `export const LIVE_SESSION_PROTOCOL_VERSION = 2 as const;
export const MAX_EVENT_BYTES = 8 * 1024 * 1024;
export const MAX_SNAPSHOT_BYTES = 8 * 1024 * 1024;
export const MAX_COMMAND_BYTES = 8 * 1024 * 1024;
export const MAX_CONNECTION_BUFFER_BYTES = 16 * 1024 * 1024;
export const MAX_PROMPT_BYTES = 128 * 1024;
export const MAX_IMAGE_BYTES = 3 * 1024 * 1024;
export const MAX_IMAGES = 4;
export const MAX_IMAGE_TOTAL_BYTES = 6 * 1024 * 1024;
`;

const DASHBOARD_CONSTANTS = `export const LIVE_SESSION_PROTOCOL_VERSION = 2 as const
export const LIVE_SESSION_MAX_EVENT_BYTES = 8 * 1024 * 1024
export const LIVE_SESSION_MAX_SNAPSHOT_BYTES = 8 * 1024 * 1024
export const LIVE_SESSION_MAX_COMMAND_BYTES = 8 * 1024 * 1024
export const LIVE_SESSION_MAX_BUFFER_BYTES = 16 * 1024 * 1024
export const LIVE_SESSION_MAX_PROMPT_BYTES = 128 * 1024
export const LIVE_SESSION_MAX_IMAGE_BYTES = 3 * 1024 * 1024
export const LIVE_SESSION_MAX_IMAGES = 4
export const LIVE_SESSION_MAX_IMAGE_TOTAL_BYTES = 6 * 1024 * 1024
`;

const BRIDGE_INDEX = `export const install = (pi: unknown): void => {
  const liveSessionCapabilities = (): readonly string[] => {
    const capabilities: string[] = ["session_tree", "context_view", "input_queue"];
    if (Math.random() > 2) capabilities.push("session_clear");
    return capabilities;
  };
  void pi;
  void liveSessionCapabilities;
};
`;

const DASHBOARD_GATE = `export function treeCapable(capabilities?: readonly string[]): boolean {
  return capabilities?.includes('session_tree') === true;
}
`;

const EXTENSION_ENTRY = `export const name = "ext-a";
`;

function write(path, contents) {
	mkdirSync(join(path, ".."), { recursive: true });
	writeFileSync(path, contents, "utf8");
}

function writeJson(path, value) {
	write(path, `${JSON.stringify(value, null, 2)}\n`);
}

/**
 * Builds the fixture and returns the paths to pass as flags.
 *
 * `mutate` runs after the tree is complete, so a test can break exactly one input (a protocol
 * constant, a duplicate extension entry, a missing `current`) and assert the exit code reacts to it.
 *
 * Git isolation: the doctor and its fixture never write outside `root`. Every git call runs with the
 * environment from `scripts/test/git-isolation.mjs` (`gitEnv`), whose `HOME` is `<root>/home` and
 * whose repository discovery stops at `<root>` (`GIT_CEILING_DIRECTORIES`). The fixture repo is a
 * real repository, so a check that consults git finds *this* one; without the ceiling and the dropped
 * `GIT_DIR`/`GIT_WORK_TREE`, an inherited `GIT_DIR` from a hook in a linked worktree would make
 * every such call read or write the surrounding checkout instead.
 */
export function buildGoodTree({ mutate } = {}) {
	const root = mkdtempSync(join(tmpdir(), "pitsien-doctor-"));
	const repo = join(root, "repo");
	const agent = join(root, "agent");
	const install = join(root, "install");
	const home = join(root, "home");
	const gitEnv = isolatedGitEnv({ home, ceiling: root });
	const extensionPackage = join(repo, "ext-packages", "ext-a");

	writeJson(join(repo, "package.json"), {
		name: "pitsien-doctor-fixture",
		version: "0.0.1",
		private: true,
		workspaces: ["packages/*"],
		engines: { node: ">=22.0.0" },
		scripts: { check: "node scripts/check.mjs" },
	});
	writeJson(join(repo, "package-lock.json"), {
		name: "pitsien-doctor-fixture",
		version: "0.0.1",
		lockfileVersion: 3,
		packages: { "": { name: "pitsien-doctor-fixture", version: "0.0.1" } },
	});
	writeJson(join(repo, "packages", "example", "package.json"), {
		name: "example",
		version: "0.0.1",
		scripts: { build: "node build.mjs" },
	});
	write(join(repo, "packages", "example", "dist", "index.js"), "export {};\n");
	writeJson(join(repo, "node_modules", "example", "package.json"), { name: "example", version: "0.0.1" });
	for (const bin of ["tsc", "biome"]) write(join(repo, "node_modules", ".bin", bin), "#!/bin/sh\nexit 0\n");

	for (const project of [
		{ directory: "extensions", bins: ["tsc", "tsx", "vitest"], packages: ["tsx"] },
		{ directory: "apps/dashboard", bins: ["tsc", "tsx", "vitest"], packages: ["tsx"] },
		{ directory: "apps/dashboard/frontend", bins: ["tsc", "vitest"], packages: [] },
	]) {
		writeJson(join(repo, project.directory, "package.json"), { name: project.directory, private: true });
		if (project.directory === "apps/dashboard/frontend") write(join(repo, project.directory, "dist", "index.html"), "<html></html>\n");
		for (const bin of project.bins) write(join(repo, project.directory, "node_modules", ".bin", bin), "#!/bin/sh\nexit 0\n");
		for (const name of project.packages) {
			writeJson(join(repo, project.directory, "node_modules", name, "package.json"), { name, version: "0.0.1" });
		}
	}

	write(join(repo, "extensions", "packages", "pi-tsien-live-session", "src", "protocol.ts"), PROTOCOL_CONSTANTS);
	write(join(repo, "extensions", "packages", "pi-tsien-live-session", "src", "index.ts"), BRIDGE_INDEX);
	write(join(repo, "apps", "dashboard", "shared", "src", "live-sessions.ts"), DASHBOARD_CONSTANTS);
	write(
		join(repo, "apps", "dashboard", "frontend", "src", "features", "live-sessions", "liveSessionCommands.ts"),
		DASHBOARD_GATE,
	);

	writeJson(join(extensionPackage, "package.json"), { name: "ext-a", version: "0.0.1", pi: { extensions: [] } });
	write(join(extensionPackage, "src", "index.ts"), EXTENSION_ENTRY);
	const extensionPath = join(extensionPackage, "src", "index.ts");

	writeJson(join(agent, "extensions.config.json"), {
		version: 1,
		packages: [{ id: "ext-a", source: extensionPackage }],
		loadOrder: [{ package: "ext-a", path: "src/index.ts" }],
		prune: { packages: true, extensions: true, autoDiscoveredExtensions: "quarantine" },
	});
	writeJson(join(agent, "settings.json"), {
		packages: [{ source: extensionPackage, autoload: false }],
		extensions: [extensionPath],
	});
	write(join(agent, "dashboard.env"), "# fixture\nPI_FIXTURE_KEY=not-a-real-secret\n");
	for (const directory of ["sessions", "pi-traces", "pi-timing", "archiv", "capability"]) {
		mkdirSync(join(agent, directory), { recursive: true });
	}

	mkdirSync(join(install, "releases", "0.0.1"), { recursive: true });
	mkdirSync(join(install, "releases", "0.0.2"), { recursive: true });
	symlinkSync(join("releases", "0.0.2"), join(install, "current"));
	writeJson(join(install, "stack.json"), { version: "0.0.2", components: {} });

	runGit(repo, ["init", "--quiet"], gitEnv);

	const paths = { root, home, gitEnv, repoRoot: repo, agentDir: agent, installRoot: install };
	mutate?.(paths);
	return paths;
}