import { appendFileSync, statSync, writeFileSync } from "node:fs";
import { DefaultPackageManager } from "../../src/core/package-manager.ts";
import {
	createPitsienConfigStore,
	importPitsienConfigMigration,
	type PitsienConfigSectionName,
} from "../../src/core/pitsien-config/index.ts";
import { SettingsManager } from "../../src/core/settings-manager.ts";

const [operation, configPath, ...args] = process.argv.slice(2);
if (!operation || !configPath) throw new Error("fixture arguments are incomplete");

if (operation === "stale-package") {
	await runStalePackageOperation(configPath, args);
} else {
	const [barrierPath, section, marker, markerPath] = args;
	if (!barrierPath || !section || !marker) throw new Error("fixture arguments are incomplete");
	const store = createPitsienConfigStore({ configPath });

	if (operation === "write") {
		writeFileSync(barrierPath, "ready\n", { flag: "a" });
		// Append this child's marker to its section instead of replacing it, so a lost update in another
		// child's read-modify-write shows up as a missing marker rather than as a scheduler-dependent winner.
		await store.updateSection(section as PitsienConfigSectionName, (settings) => ({
			...settings,
			markers: [...((settings?.markers as string[] | undefined) ?? []), marker],
		}));
	} else if (operation === "import") {
		const result = await importPitsienConfigMigration({
			configPath,
			agentDir: process.env.FIXTURE_AGENT_DIR,
			dashboardPath: process.env.FIXTURE_DASHBOARD_PATH,
			timeoutMs: 10_000,
		});
		process.stdout.write(`${result.outcome}\n`);
	} else {
		throw new Error("unknown fixture operation");
	}

	if (markerPath) appendFileSync(markerPath, `${marker}\n`);
}

async function runStalePackageOperation(configPath: string, args: string[]): Promise<void> {
	const [cwd, agentDir, source, readyPath, proceedPath, action] = args;
	if (!cwd || !agentDir || !source || !readyPath || !proceedPath || !action) {
		throw new Error("stale-package fixture arguments are incomplete");
	}
	process.env.PITSIEN_CONFIG_FILE = configPath;
	const settingsManager = SettingsManager.create(cwd, agentDir, { projectTrusted: false });
	const packageManager = new DefaultPackageManager({ cwd, agentDir, settingsManager });
	writeFileSync(readyPath, "ready");
	await waitForFile(proceedPath);
	if (action === "install") await packageManager.installAndPersist(source);
	else if (action === "remove") await packageManager.removeAndPersist(source);
	else throw new Error("unknown stale-package action");
	await settingsManager.flush();
	if (settingsManager.drainErrors().length > 0) throw new Error("stale-package settings write failed");
	process.stdout.write(`${action} complete\n`);
}

async function waitForFile(path: string): Promise<void> {
	for (let attempt = 0; attempt < 500; attempt += 1) {
		try {
			statSync(path);
			return;
		} catch (error) {
			if (!(typeof error === "object" && error !== null && "code" in error && error.code === "ENOENT")) throw error;
		}
		await new Promise((resolveWait) => setTimeout(resolveWait, 10));
	}
	throw new Error("fixture synchronization timed out");
}
