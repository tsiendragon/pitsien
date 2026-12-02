import { resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { PitsienConfigError } from "./errors.ts";
import { importPitsienConfigMigration, type MigrationOptions, previewPitsienConfigMigration } from "./migrate.ts";

const USAGE = `Usage: node packages/coding-agent/src/core/pitsien-config/cli.ts <preview|import> [options]

Options:
  --config <path>       Unified target (also PITSIEN_CONFIG_FILE)
  --agent-dir <path>    Legacy Pi agent directory (also PI_CODING_AGENT_DIR)
  --dashboard <path>    Legacy dashboard.json (default: <home>/.pi/dashboard.json)
  --home <path>         Home for defaults and leading ~ (isolated fixtures)
  -h, --help            Show this help

Preview is read-only. Import never modifies legacy files or overwrites an existing target.
Output reports paths, top-level setting names and warnings, not setting values. models.json,
auth.json, credentials, sessions, project overrides and pi.lastChangelogVersion are excluded.`;

export interface CliIo {
	stdout: (text: string) => void;
	stderr: (text: string) => void;
}

/** Run the explicit migration command. Returns 0, 1 for conflict, or 2 for usage/input failure. */
export async function runPitsienConfigCli(
	argv: string[],
	io: CliIo = { stdout: (text) => process.stdout.write(text), stderr: (text) => process.stderr.write(text) },
): Promise<number> {
	try {
		const options = parseArguments(argv);
		if (options.help) {
			io.stdout(`${USAGE}\n`);
			return 0;
		}
		const result =
			options.action === "preview"
				? await previewPitsienConfigMigration(options.migration)
				: await importPitsienConfigMigration(options.migration);
		io.stdout(`${JSON.stringify(result, null, 2)}\n`);
		return "outcome" in result && result.outcome === "target-exists" ? 1 : 0;
	} catch (error) {
		const code = error instanceof PitsienConfigError ? error.code : "error";
		const path = error instanceof PitsienConfigError ? error.path : undefined;
		const message = error instanceof Error ? error.message : "Unknown configuration error";
		io.stderr(`${JSON.stringify({ error: message, code, ...(path === undefined ? {} : { path }) }, null, 2)}\n`);
		return 2;
	}
}

interface CliArguments {
	action: "preview" | "import";
	help: boolean;
	migration: MigrationOptions;
}

function parseArguments(argv: string[]): CliArguments {
	const [action, ...args] = argv;
	if (action === "--help" || action === "-h") return { action: "preview", help: true, migration: {} };
	if (action !== "preview" && action !== "import") {
		throw new PitsienConfigError("invalid-argument", USAGE);
	}
	const migration: MigrationOptions = {};
	let help = false;
	for (let index = 0; index < args.length; index += 1) {
		const argument = args[index];
		if (argument === "--help" || argument === "-h") {
			help = true;
			continue;
		}
		const value = args[index + 1];
		if (value === undefined || value.startsWith("--")) {
			throw new PitsienConfigError("invalid-argument", `${argument} needs a path`);
		}
		index += 1;
		switch (argument) {
			case "--config":
				migration.configPath = resolve(value);
				break;
			case "--agent-dir":
				migration.agentDir = resolve(value);
				break;
			case "--dashboard":
				migration.dashboardPath = resolve(value);
				break;
			case "--home":
				migration.homeDir = resolve(value);
				break;
			default:
				throw new PitsienConfigError("invalid-argument", `Unknown argument: ${argument}\n${USAGE}`);
		}
	}
	return { action, help, migration };
}

if (process.argv[1] !== undefined && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
	process.exitCode = await runPitsienConfigCli(process.argv.slice(2));
}
