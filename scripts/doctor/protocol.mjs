/**
 * Checks about the one contract the extensions and the dashboard share: the Live Session protocol.
 *
 * Two consumers have to agree for anything to work: the bridge that runs inside pi
 * (`extensions/packages/pi-tsien-live-session/`) and the dashboard backend that dials its socket
 * (`apps/dashboard/`). They are separate projects with separate installs, so nothing in the build
 * compares them. The values also cannot simply be imported: the extension is TypeScript that Node 22
 * cannot strip (it uses non-erasable syntax in its imports), and the dashboard version is a shell of
 * the same file. Reading both as text and comparing the constants is the only way to check them
 * without a build step, and it is what this module does.
 *
 * The feature set is checked the same way: the bridge advertises capabilities in
 * `liveSessionCapabilities()`, and the dashboard frontend *gates* behaviour on specific ones. A
 * capability the dashboard requires but the bridge never advertises is a silently dead button, which
 * is exactly the failure `session_clear` was introduced to prevent, so it is reported as a failure.
 */
import { readFileSync } from "node:fs";
import { join } from "node:path";

import { FAIL, PASS, SKIP, WARN, present, readJsonOrNull, result } from "./util.mjs";

/** The shared protocol package the design names; stage D2 has not created it yet. */
export const PROTOCOL_PACKAGE = "packages/tsien-protocol";

/** Where the bridge keeps the canonical constants, and where the dashboard keeps its copy. */
const BRIDGE_PROTOCOL = "extensions/packages/pi-tsien-live-session/src/protocol.ts";
const DASHBOARD_SHARED = "apps/dashboard/shared/src/live-sessions.ts";
const BRIDGE_INDEX = "extensions/packages/pi-tsien-live-session/src/index.ts";
const DASHBOARD_GATES = [
	"apps/dashboard/frontend/src/features/live-sessions/liveSessionCommands.ts",
	"apps/dashboard/frontend/src/features/live-sessions/LiveSessionPage.tsx",
	"apps/dashboard/frontend/src/features/live-sessions/LiveSessionsList.tsx",
	"apps/dashboard/frontend/src/features/live-sessions/graph/SessionGraphPage.tsx",
];

/** `export const NAME = <number literal>` values from a TypeScript source text. */
export function numericConstants(text) {
	const constants = new Map();
	for (const match of text.matchAll(/export\s+const\s+([A-Z][A-Z0-9_]*)\s*=\s*(\d+)\s*(?:as const)?\s*;?/g)) {
		constants.set(match[1], Number(match[2]));
	}
	return constants;
}

/**
 * `export const NAME = (A | B | C) * 1024 ...` values, evaluated as numeric expressions.
 *
 * The byte limits are written as products (`8 * 1024 * 1024`) so the two sides read differently if
 * anyone edits one of them by hand; normalizing to bytes is what makes them comparable.
 */
export function byteLimitConstants(text) {
	const constants = new Map();
	for (const match of text.matchAll(/export\s+const\s+([A-Z][A-Z0-9_]*)\s*=\s*([\d\s*]+?)\s*(?:as const)?\s*;?/g)) {
		const expression = match[2].trim();
		const value = expression
			.split("*")
			.map((part) => Number.parseInt(part.trim(), 10))
			.reduce((product, factor) => product * factor, 1);
		if (Number.isFinite(value)) constants.set(match[1], value);
	}
	return constants;
}

/** Capability names the bridge's `liveSessionCapabilities()` advertises unconditionally. */
export function advertisedCapabilities(text) {
	const match = /const\s+capabilities\s*:\s*string\[\]\s*=\s*\[([^\]]*)\]/.exec(text);
	if (match === null) return undefined;
	return [...match[1].matchAll(/"([a-z_]+)"/g)].map((entry) => entry[1]);
}

/** Capability names the dashboard frontend checks with `capabilities?.includes("…")`. */
export function requiredCapabilities(texts) {
	const names = new Set();
	for (const text of texts) {
		for (const match of text.matchAll(/capabilities\?{0,1}\.includes\(\s*['"]([a-z_]+)['"]\s*\)/g)) names.add(match[1]);
	}
	return [...names].sort();
}

function readText(path) {
	try {
		return readFileSync(path, "utf8");
	} catch {
		return undefined;
	}
}

/** Protocol version, byte limits and feature negotiation, as they actually stand in the tree. */
export function checkProtocol({ repoRoot }) {
	const results = [];

	const protocolPackage = join(repoRoot, PROTOCOL_PACKAGE);
	if (!present(protocolPackage)) {
		results.push(
			result(
				"protocol.package",
				`Shared protocol package (${PROTOCOL_PACKAGE})`,
				WARN,
				"missing; the protocol constants are still defined twice (extension bridge and dashboard shared/)",
				{
					hint: "stage D2 moves the constants into packages/tsien-protocol; until then this check compares the two copies",
					data: { path: PROTOCOL_PACKAGE },
				},
			),
		);
	} else {
		const manifest = readJsonOrNull(join(protocolPackage, "package.json"));
		results.push(
			result(
				"protocol.package",
				`Shared protocol package (${PROTOCOL_PACKAGE})`,
				manifest === undefined ? FAIL : PASS,
				manifest === undefined ? "present but package.json is missing or invalid" : `present (${String(manifest.name)})`,
				{ data: { path: PROTOCOL_PACKAGE } },
			),
		);
	}

	const bridgeText = readText(join(repoRoot, BRIDGE_PROTOCOL));
	const dashboardText = readText(join(repoRoot, DASHBOARD_SHARED));
	if (bridgeText === undefined || dashboardText === undefined) {
		const missing = [bridgeText === undefined ? BRIDGE_PROTOCOL : "", dashboardText === undefined ? DASHBOARD_SHARED : ""]
			.filter(Boolean)
			.join(", ");
		return [
			...results,
			result("protocol.sources", "Protocol sources", SKIP, `cannot compare protocol versions: ${missing} not found`),
		];
	}

	const bridgeVersion = numericConstants(bridgeText).get("LIVE_SESSION_PROTOCOL_VERSION");
	const dashboardVersion = numericConstants(dashboardText).get("LIVE_SESSION_PROTOCOL_VERSION");
	if (bridgeVersion === undefined || dashboardVersion === undefined) {
		results.push(
			result("protocol.version", "Protocol version", FAIL, "LIVE_SESSION_PROTOCOL_VERSION is not a numeric constant in both sources", {
				data: { bridge: bridgeVersion ?? null, dashboard: dashboardVersion ?? null },
			}),
		);
	} else if (bridgeVersion !== dashboardVersion) {
		results.push(
			result(
				"protocol.version",
				"Protocol version",
				FAIL,
				`bridge says ${String(bridgeVersion)}, dashboard says ${String(dashboardVersion)}: the handshake will reject every session`,
				{ data: { bridge: bridgeVersion, dashboard: dashboardVersion } },
			),
		);
	} else {
		results.push(
			result("protocol.version", "Protocol version", PASS, `both sides speak protocol ${String(bridgeVersion)}`, {
				data: { version: bridgeVersion },
			}),
		);
	}

	results.push(compareByteLimits(bridgeText, dashboardText));
	results.push(...compareFeatures({ repoRoot, bridgeText }));

	return results;
}

/** The two copies name the same limits differently; compare by value, by semantics, not by name. */
const LIMIT_PAIRS = [
	["event", "MAX_EVENT_BYTES", "LIVE_SESSION_MAX_EVENT_BYTES"],
	["snapshot", "MAX_SNAPSHOT_BYTES", "LIVE_SESSION_MAX_SNAPSHOT_BYTES"],
	["command", "MAX_COMMAND_BYTES", "LIVE_SESSION_MAX_COMMAND_BYTES"],
	["buffer", "MAX_CONNECTION_BUFFER_BYTES", "LIVE_SESSION_MAX_BUFFER_BYTES"],
	["prompt", "MAX_PROMPT_BYTES", "LIVE_SESSION_MAX_PROMPT_BYTES"],
	["image", "MAX_IMAGE_BYTES", "LIVE_SESSION_MAX_IMAGE_BYTES"],
	["images", "MAX_IMAGES", "LIVE_SESSION_MAX_IMAGES"],
	["image total", "MAX_IMAGE_TOTAL_BYTES", "LIVE_SESSION_MAX_IMAGE_TOTAL_BYTES"],
];

function compareByteLimits(bridgeText, dashboardText) {
	const bridge = byteLimitConstants(bridgeText);
	const dashboard = byteLimitConstants(dashboardText);
	const mismatches = [];
	const checked = [];
	for (const [label, bridgeName, dashboardName] of LIMIT_PAIRS) {
		const left = bridge.get(bridgeName);
		const right = dashboard.get(dashboardName);
		if (left === undefined || right === undefined) continue;
		checked.push(label);
		if (left !== right) mismatches.push(`${label}: bridge ${String(left)} vs dashboard ${String(right)}`);
	}
	if (checked.length === 0) {
		return result("protocol.limits", "Protocol byte limits", SKIP, "no comparable limit constants found");
	}
	if (mismatches.length > 0) {
		return result("protocol.limits", "Protocol byte limits", FAIL, mismatches.join("; "), { data: { mismatches } });
	}
	return result("protocol.limits", "Protocol byte limits", PASS, `${String(checked.length)} limits agree`, {
		data: { checked },
	});
}

function compareFeatures({ repoRoot, bridgeText }) {
	const bridgeIndex = readText(join(repoRoot, BRIDGE_INDEX));
	const listed = bridgeIndex === undefined ? undefined : advertisedCapabilities(bridgeIndex);


	const conditional = bridgeIndex === undefined ? [] : [...bridgeIndex.matchAll(/capabilities\.push\(\s*"([a-z_]+)"\s*\)/g)].map((match) => match[1]);
	const advertised = listed === undefined ? undefined : [...new Set([...listed, ...conditional])];
	const gateTexts = DASHBOARD_GATES.map((path) => readText(join(repoRoot, path))).filter((text) => text !== undefined);
	const required = requiredCapabilities(gateTexts);

	if (advertised === undefined) {
		return [
			result("protocol.features", "Feature set", SKIP, `${BRIDGE_INDEX} has no liveSessionCapabilities() list to read`),
		];
	}
	if (required.length === 0) {
		return [
			result("protocol.features", "Feature set", SKIP, "the dashboard frontend gates on no capability names", {
				data: { advertised },
			}),
		];
	}

	const missing = required.filter((name) => !advertised.includes(name));
	const results = [
		missing.length === 0
			? result(
					"protocol.features",
					"Feature set",
					PASS,
					`bridge advertises all ${String(required.length)} capabilities the dashboard gates on (${required.join(", ")})`,
					{ data: { required, advertised } },
				)
			: result(
					"protocol.features",
					"Feature set",
					FAIL,
					`dashboard gates on ${missing.join(", ")} but the bridge never advertises it; those controls would fail silently`,
					{ data: { required, advertised, missing } },
				),
	];

	if (conditional.length > 0) {
		results.push(
			result(
				"protocol.features-conditional",
				"Conditional features",
				WARN,
				`advertised only when a runtime precondition holds: ${conditional.join(", ")}; the doctor cannot verify it here`,
				{ data: { conditional } },
			),
		);
	}
	return results;
}