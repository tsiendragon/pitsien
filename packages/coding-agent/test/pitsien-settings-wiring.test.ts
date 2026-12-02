import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { updatePitsienConfigSection } from "../src/core/pitsien-config/index.ts";
import { SettingsManager } from "../src/core/settings-manager.ts";

let root: string;
let agentDir: string;
let projectDir: string;
let configPath: string;
let previousHome: string | undefined;
let previousConfig: string | undefined;
let previousAgentDir: string | undefined;

beforeEach(() => {
	root = mkdtempSync(join(tmpdir(), "pi-unified-settings-"));
	agentDir = join(root, "home", ".pi", "agent");
	projectDir = join(root, "project");
	configPath = join(root, "home", ".config", "pitsien", "config.json");
	previousHome = process.env.HOME;
	previousConfig = process.env.PITSIEN_CONFIG_FILE;
	previousAgentDir = process.env.PI_CODING_AGENT_DIR;
	process.env.HOME = join(root, "home");
	process.env.PITSIEN_CONFIG_FILE = configPath;
	delete process.env.PI_CODING_AGENT_DIR;
	mkdirSync(agentDir, { recursive: true });
	mkdirSync(join(projectDir, ".pi"), { recursive: true });
});

afterEach(() => {
	restoreEnv("HOME", previousHome);
	restoreEnv("PITSIEN_CONFIG_FILE", previousConfig);
	restoreEnv("PI_CODING_AGENT_DIR", previousAgentDir);
	rmSync(root, { recursive: true, force: true });
});

describe("SettingsManager unified global wiring", () => {
	it("reads Dashboard writes and writes fresh preferences back without losing the other section", async () => {
		writeUnified({
			pi: { defaultModel: "from-dashboard", theme: "dark", nested: { first: true, second: true } },
			dashboard: { liveSessions: { roots: ["/fixture"] } },
		});
		writeJson(join(agentDir, "settings.json"), { lastChangelogVersion: "state-before" });
		const manager = SettingsManager.create(projectDir, agentDir);
		expect(manager.getDefaultModel()).toBe("from-dashboard");
		expect(manager.getLastChangelogVersion()).toBe("state-before");

		await updatePitsienConfigSection("dashboard", (current) => ({ ...current, marker: "dashboard-write" }), {
			configPath,
		});
		manager.setDefaultModel("from-cli");
		manager.setLastChangelogVersion("state-after");
		await manager.flush();
		const saved = readUnified();
		expect(saved.pi).toMatchObject({
			defaultModel: "from-cli",
			theme: "dark",
			nested: { first: true, second: true },
		});
		expect(saved.pi.lastChangelogVersion).toBeUndefined();
		expect(saved.dashboard).toMatchObject({ marker: "dashboard-write", liveSessions: { roots: ["/fixture"] } });
		expect(readJson(join(agentDir, "settings.json"))).toEqual({ lastChangelogVersion: "state-after" });
	});

	it("keeps project settings ahead of unified globals on read and write", async () => {
		writeUnified({ pi: { defaultModel: "global", theme: "dark" } });
		writeJson(join(projectDir, ".pi", "settings.json"), { defaultModel: "project", nested: { project: true } });
		const manager = SettingsManager.create(projectDir, agentDir);
		expect(manager.getDefaultModel()).toBe("project");
		expect(manager.getGlobalSettings().defaultModel).toBe("global");
		manager.setDefaultModel("new-global");
		await manager.flush();
		expect(readUnified().pi).toMatchObject({ defaultModel: "new-global", theme: "dark" });
		expect(readJson(join(projectDir, ".pi", "settings.json"))).toMatchObject({ defaultModel: "project" });
	});

	it("falls back completely when the unified file is absent", async () => {
		writeJson(join(agentDir, "settings.json"), { defaultModel: "legacy", lastChangelogVersion: "legacy-state" });
		const manager = SettingsManager.create(projectDir, agentDir);
		expect(manager.getDefaultModel()).toBe("legacy");
		manager.setDefaultModel("legacy-next");
		await manager.flush();
		expect(readJson(join(agentDir, "settings.json"))).toMatchObject({ defaultModel: "legacy-next" });
		expect(readJsonSafe(configPath)).toBeUndefined();
	});

	it("uses unified settings when the environment explicitly names the default agent directory", async () => {
		writeUnified({ pi: { defaultModel: "unified-initial", theme: "dark" } });
		writeJson(join(agentDir, "settings.json"), {
			defaultModel: "legacy",
			lastChangelogVersion: "legacy-state",
		});
		process.env.PI_CODING_AGENT_DIR = agentDir;
		const manager = SettingsManager.create(projectDir, agentDir);
		expect(manager.getDefaultModel()).toBe("unified-initial");
		manager.setDefaultModel("from-cli");
		await manager.flush();
		expect(readUnified().pi).toMatchObject({ defaultModel: "from-cli", theme: "dark" });
		expect(readJson(join(agentDir, "settings.json"))).toEqual({
			defaultModel: "legacy",
			lastChangelogVersion: "legacy-state",
		});
	});

	it("does not let an explicit custom agent directory opt in", async () => {
		writeUnified({ pi: { defaultModel: "global" } });
		const custom = join(root, "custom-agent");
		mkdirSync(custom, { recursive: true });
		writeJson(join(custom, "settings.json"), { defaultModel: "custom" });
		process.env.PI_CODING_AGENT_DIR = custom;
		const manager = SettingsManager.create(projectDir, custom);
		expect(manager.getDefaultModel()).toBe("custom");
		manager.setDefaultModel("custom-next");
		await manager.flush();
		expect(readJson(join(custom, "settings.json"))).toMatchObject({ defaultModel: "custom-next" });
		expect(readUnified().pi).toMatchObject({ defaultModel: "global" });
	});

	it("creates the legacy runtime-state file on the first changelog update", async () => {
		writeUnified({ pi: { defaultModel: "initial" } });
		const manager = SettingsManager.create(projectDir, agentDir);
		expect(manager.getLastChangelogVersion()).toBeUndefined();
		manager.setLastChangelogVersion("new-state");
		await manager.flush();
		expect(manager.drainErrors()).toEqual([]);
		expect(readJson(join(agentDir, "settings.json"))).toEqual({ lastChangelogVersion: "new-state" });
		expect(readUnified().pi).toEqual({ defaultModel: "initial" });
	});

	it("does not resurrect a legacy state field removed from unified settings", async () => {
		writeUnified({ pi: { defaultModel: "initial", lastChangelogVersion: "stale-state" } });
		writeJson(join(agentDir, "settings.json"), { lastChangelogVersion: "legacy-state" });
		const manager = SettingsManager.create(projectDir, agentDir);
		expect(manager.getLastChangelogVersion()).toBe("legacy-state");
		await updatePitsienConfigSection(
			"pi",
			(current) => {
				const updated = { ...current };
				delete updated.lastChangelogVersion;
				return updated;
			},
			{ configPath },
		);
		manager.setDefaultModel("next");
		await manager.flush();
		expect(readUnified().pi).toEqual({ defaultModel: "next" });
		expect(readJson(join(agentDir, "settings.json"))).toEqual({ lastChangelogVersion: "legacy-state" });
	});
});

function writeUnified(settings: { pi?: Record<string, unknown>; dashboard?: Record<string, unknown> }): void {
	writeJson(configPath, {
		version: 1,
		...(settings.pi ? { pi: { version: 1, settings: settings.pi } } : {}),
		...(settings.dashboard ? { dashboard: { version: 1, settings: settings.dashboard } } : {}),
	});
}

function readUnified(): { pi: Record<string, unknown>; dashboard?: Record<string, unknown> } {
	const document = readJson(configPath);
	return {
		pi: (document.pi as { settings: Record<string, unknown> }).settings,
		dashboard: (document.dashboard as { settings: Record<string, unknown> } | undefined)?.settings,
	};
}

function writeJson(path: string, value: Record<string, unknown>): void {
	mkdirSync(join(path, ".."), { recursive: true });
	writeFileSync(path, `${JSON.stringify(value, null, 2)}\n`);
}

function readJson(path: string): Record<string, unknown> {
	return JSON.parse(readFileSync(path, "utf8"));
}

function readJsonSafe(path: string): Record<string, unknown> | undefined {
	try {
		return readJson(path);
	} catch {
		return undefined;
	}
}

function restoreEnv(name: string, value: string | undefined): void {
	if (value === undefined) delete process.env[name];
	else process.env[name] = value;
}
