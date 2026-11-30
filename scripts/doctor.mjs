#!/usr/bin/env node
/**
 * pitsien doctor — one command that says whether this installation can run.
 *
 * The design (§10) asks for a version, extension, protocol, path and runtime check with a
 * machine-readable report and a non-zero exit code on an incompatible or broken install, so an
 * upgrade pre-check and CI can both consume it. This script is that check. It never writes: no
 * config, no lock, no install. Every fix it suggests is a command printed in `hint`.
 *
 * Exit codes are the contract:
 *
 *   0  every check passed, or was skipped/warned (a warning is never "cannot run")
 *   1  at least one check failed: an incompatible or broken installation
 *   2  the doctor itself failed (bad flag, unreadable input, a bug), not a verdict about the install
 *
 * That split matters: a caller that only knows "non-zero" cannot tell "your install is broken" from
 * "the doctor crashed", and CI must retry or escalate the second one differently.
 *
 * Usage:
 *   node scripts/doctor.mjs                 # human-readable summary
 *   node scripts/doctor.mjs --json          # one JSON document on stdout
 *   node scripts/doctor.mjs --only protocol,extensions   # run a subset (ids are prefixes)
 *   node scripts/doctor.mjs --agent-dir <path> --config <path> --install-root <path>
 *   node scripts/doctor.mjs --strict        # also exit 1 on warnings (upgrade pre-check)
 *
 * Options:
 *   --json                    Machine-readable report on stdout; the human summary is suppressed
 *   --only <ids>              Comma-separated check id prefixes to run (default: all)
 *   --agent-dir <path>        Pi agent directory (default: $PI_CODING_AGENT_DIR or ~/.pi/agent)
 *   --config <path>           Declaration file (default: <agent dir>/extensions.config.json)
 *   --install-root <path>     Install root holding releases/ and current (default: ~/pi-stack/pitsien)
 *   --repo-root <path>        Repository root (default: the parent of this script)
 *   --strict                   Treat warnings as failures (exit 1)
 *   -h, --help                Show this help
 *
 * Secrets: the report never contains a value from `dashboard.env`, `.env` or any API-key variable.
 * Env files are read for variable *names* only.
 */
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";

import { checkEnvironment } from "./doctor/environment.mjs";
import { checkExtensionConfig } from "./doctor/extensions.mjs";
import { checkInstall } from "./doctor/install.mjs";
import { locations } from "./doctor/paths.mjs";
import { checkProtocol } from "./doctor/protocol.mjs";
import { checkBuildOutput, checkCheckGate, checkInstalls, checkToolchain } from "./doctor/toolchain.mjs";
import { FAIL, PASS, SKIP, WARN, summarize } from "./doctor/util.mjs";

const SCRIPT_PATH = fileURLToPath(import.meta.url);
const DEFAULT_REPO_ROOT = resolve(dirname(SCRIPT_PATH), "..");

/** The check groups, in the order the summary prints them. */
const GROUPS = [
	{ name: "toolchain", run: ({ repoRoot }) => checkToolchain({ repoRoot }) },
	{ name: "installs", run: ({ repoRoot }) => checkInstalls({ repoRoot }) },
	{ name: "build", run: ({ repoRoot }) => [...checkBuildOutput({ repoRoot }), checkCheckGate({ repoRoot })] },
	{ name: "extensions", run: (context) => checkExtensionConfig(context) },
	{ name: "protocol", run: ({ repoRoot }) => checkProtocol({ repoRoot }) },
	{ name: "environment", run: (context) => checkEnvironment(context) },
	{ name: "install", run: (context) => checkInstall(context) },
];

function readOptions(argv) {
	const options = { json: false, strict: false, only: undefined, agentDir: undefined, config: undefined, installRoot: undefined, repoRoot: DEFAULT_REPO_ROOT };
	for (let index = 0; index < argv.length; index += 1) {
		const arg = argv[index];
		if (arg === "--json") options.json = true;
		else if (arg === "--strict") options.strict = true;
		else if (arg === "--only") options.only = requireValue(argv, ++index, "--only").split(",").map((value) => value.trim()).filter(Boolean);
		else if (arg === "--agent-dir") options.agentDir = requireValue(argv, ++index, "--agent-dir");
		else if (arg === "--config") options.config = requireValue(argv, ++index, "--config");
		else if (arg === "--install-root") options.installRoot = requireValue(argv, ++index, "--install-root");
		else if (arg === "--repo-root") options.repoRoot = requireValue(argv, ++index, "--repo-root");
		else if (arg === "--help" || arg === "-h") options.help = true;
		else throw new DoctorUsageError(`Unknown argument: ${arg} (see --help)`);
	}
	if (options.only?.length === 0) throw new DoctorUsageError("--only needs at least one check id");
	return options;
}

function requireValue(argv, index, flag) {
	const value = argv[index];
	if (value === undefined || value.startsWith("--")) throw new DoctorUsageError(`${flag} needs a value`);
	return value;
}

/** A bad invocation: exit 2, never a verdict about the installation. */
class DoctorUsageError extends Error {}

function printHelp() {
	const header = `Usage: node scripts/doctor.mjs [--json] [--strict] [--only <ids>] [paths...]\n\n` +
		"Checks this checkout and installation; prints a summary or a JSON report.\n" +
		"Exit codes: 0 all checks pass, 1 incompatible or broken install, 2 the doctor itself failed.\n\n" +
		"Options:\n" +
		"  --json                 Machine-readable report on stdout\n" +
		"  --strict               Treat warnings as failures (exit 1)\n" +
		"  --only <ids>           Comma-separated check id prefixes\n" +
		"  --agent-dir <path>     Pi agent directory (default $PI_CODING_AGENT_DIR or ~/.pi/agent)\n" +
		"  --config <path>        Declaration file (default <agent dir>/extensions.config.json)\n" +
		"  --install-root <path>  Install root with releases/ and current (default ~/pi-stack/pitsien)\n" +
		"  --repo-root <path>     Repository root (default: this script's parent directory)\n" +
		"  -h, --help             This help\n\n" +
		`Checks: ${GROUPS.map((group) => group.name).join(", ")}`;
	console.log(header);
}

/**
 * Runs the selected groups; a group that throws becomes its own failure, not a crash.
 *
 * The results are returned per group as well as flat, because the human summary prints sections and
 * the ids do not always carry the group name: `checkInstalls` reports `install.root` and
 * `install.workspaces` while living in the `installs` group, so a `startsWith(group + ".")` filter
 * would silently drop them from the summary.
 */
async function runChecks(context, only) {
	const selected = only === undefined ? GROUPS : GROUPS.filter((group) => only.some((id) => group.name.startsWith(id)));
	const groups = [];
	for (const group of selected) {
		let entries;
		try {
			entries = await group.run(context);
		} catch (error) {
			entries = [
				{
					id: `${group.name}.error`,
					title: `${group.name} check could not run`,
					status: FAIL,
					detail: error instanceof Error ? error.message : String(error),
				},
			];
		}
		groups.push({ name: group.name, entries });
	}
	return { groups, results: groups.flatMap((group) => group.entries) };
}

function countsLine(counts) {
	return `${String(counts.pass)} passed, ${String(counts.warn)} warned, ${String(counts.fail)} failed, ${String(counts.skip)} skipped`;
}

function printHuman(report, groups) {
	const marks = { [PASS]: "ok  ", [WARN]: "warn", [FAIL]: "FAIL", [SKIP]: "skip" };
	for (const group of groups) {
		if (group.entries.length === 0) continue;
		console.log(`[doctor] ${group.name}`);
		for (const entry of group.entries) {
			console.log(`  ${marks[entry.status]} ${entry.id}: ${entry.detail}`);
			if (entry.hint !== undefined) console.log(`       hint: ${entry.hint}`);
		}
	}
	console.log(`[doctor] ${countsLine(report.counts)}`);
	console.log(`[doctor] ${report.message}`);
}

/** The JSON report: stable shape, no secret values, no absolute agent paths beyond what was asked. */
function buildReport({ results, exitCode, strict }) {
	const counts = summarize(results);
	const failed = results.filter((entry) => entry.status === FAIL);
	const warned = results.filter((entry) => entry.status === WARN);
	return {
		kind: "pitsien-doctor-report",
		reportVersion: 1,
		generatedAt: new Date().toISOString(),
		ok: exitCode === 0,
		exitCode,
		strict,
		summary: {
			pass: counts.pass,
			warn: counts.warn,
			fail: counts.fail,
			skip: counts.skip,
			message:
				exitCode === 0
					? counts.warn === 0
						? "all checks passed"
						: `all checks passed with ${String(counts.warn)} warning(s)`
					: `${String(counts.fail)} check(s) failed`,
		},
		results,
		failures: failed.map((entry) => entry.id),
		warnings: warned.map((entry) => entry.id),
	};
}

async function main() {
	const options = readOptions(process.argv.slice(2));
	if (options.help) {
		printHelp();
		return 0;
	}

	const base = locations({
		repoRoot: options.repoRoot,
		agentDir: options.agentDir,
		installRoot: options.installRoot,
		env: process.env,
	});
	const context = { ...base, agentDir: base.agentDir, configPath: options.config, env: process.env };

	const { groups, results } = await runChecks(context, options.only);
	const counts = summarize(results);
	const failed = counts.fail > 0;
	const warned = options.strict && counts.warn > 0;
	const exitCode = failed || warned ? 1 : 0;

	const report = buildReport({ results, exitCode, strict: options.strict });
	if (options.json) {
		process.stdout.write(`${JSON.stringify(report, null, 2)}\n`);
	} else {
		printHuman({ results, counts, message: report.summary.message }, groups);
	}
	return exitCode;
}

main().then(
	(code) => {
		process.exitCode = code;
	},
	(error) => {
		const usage = error instanceof DoctorUsageError;
		if (process.argv.includes("--json")) {
			process.stdout.write(
				`${JSON.stringify(
					{
						kind: "pitsien-doctor-report",
						reportVersion: 1,
						generatedAt: new Date().toISOString(),
						ok: false,
						exitCode: 2,
						error: { kind: usage ? "usage" : "internal", message: error instanceof Error ? error.message : String(error) },
						results: [],
					},
					null,
					2,
				)}\n`,
			);
		} else {
			console.error(`[doctor] ${usage ? "usage error" : "internal error"}: ${error instanceof Error ? error.message : String(error)}`);
		}
		process.exitCode = 2;
	},
);