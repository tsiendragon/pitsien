// The live-session wire has three copies while the dashboard and the pi bridge still keep their own:
// this package, `apps/dashboard/shared/src/live-sessions.ts` (broker side) and
// `extensions/packages/pi-tsien-live-session/src/protocol.ts` (bridge side). Until the two consumers
// import this package, these assertions are what keeps the three from drifting apart silently.

import { describe, expect, expectTypeOf, it } from "vitest";
import {
	type DashboardFeatureName,
	isDashboardFeatureName,
} from "../../../apps/dashboard/shared/src/extension-bridge.ts";
import type { GoalProgress } from "../../../apps/dashboard/shared/src/goal-anchor.ts";
import * as dashboard from "../../../apps/dashboard/shared/src/live-sessions.ts";
import * as bridge from "../../../extensions/packages/pi-tsien-live-session/src/protocol.ts";
import type { LiveFeatureName } from "../../../extensions/packages/pi-tsien-shared/src/lib/live-observer.ts";
import {
	LIVE_SESSION_FEATURE_ALIASES,
	LIVE_SESSION_MAX_BUFFER_BYTES,
	LIVE_SESSION_MAX_COMMAND_BYTES,
	LIVE_SESSION_MAX_EVENT_BYTES,
	LIVE_SESSION_MAX_IMAGE_BYTES,
	LIVE_SESSION_MAX_IMAGE_TOTAL_BYTES,
	LIVE_SESSION_MAX_IMAGES,
	LIVE_SESSION_MAX_PROMPT_BYTES,
	LIVE_SESSION_MAX_SNAPSHOT_BYTES,
	LIVE_SESSION_PROTOCOL_VERSION,
	type LiveSessionFeatureName,
	type LiveSessionGoalProgress,
	type LiveSessionInputChannel,
	type LiveSessionMode,
	type LiveSessionStatus,
	type LiveSessionSummary,
	normalizeLiveSessionFeatureName,
	SUBAGENT_FEATURE_NAME,
} from "../src/index.ts";

/** The same buffer size under the three spellings the copies picked for it. */
const bufferLimits: ReadonlyArray<readonly [name: string, wire: number, broker: number, extension: number]> = [
	["event frame", LIVE_SESSION_MAX_EVENT_BYTES, dashboard.LIVE_SESSION_MAX_EVENT_BYTES, bridge.MAX_EVENT_BYTES],
	[
		"snapshot frame",
		LIVE_SESSION_MAX_SNAPSHOT_BYTES,
		dashboard.LIVE_SESSION_MAX_SNAPSHOT_BYTES,
		bridge.MAX_SNAPSHOT_BYTES,
	],
	[
		"command frame",
		LIVE_SESSION_MAX_COMMAND_BYTES,
		dashboard.LIVE_SESSION_MAX_COMMAND_BYTES,
		bridge.MAX_COMMAND_BYTES,
	],
	[
		"connection buffer",
		LIVE_SESSION_MAX_BUFFER_BYTES,
		dashboard.LIVE_SESSION_MAX_BUFFER_BYTES,
		bridge.MAX_CONNECTION_BUFFER_BYTES,
	],
	["prompt", LIVE_SESSION_MAX_PROMPT_BYTES, dashboard.LIVE_SESSION_MAX_PROMPT_BYTES, bridge.MAX_PROMPT_BYTES],
	["image", LIVE_SESSION_MAX_IMAGE_BYTES, dashboard.LIVE_SESSION_MAX_IMAGE_BYTES, bridge.MAX_IMAGE_BYTES],
	["image count", LIVE_SESSION_MAX_IMAGES, dashboard.LIVE_SESSION_MAX_IMAGES, bridge.MAX_IMAGES],
	[
		"image total",
		LIVE_SESSION_MAX_IMAGE_TOTAL_BYTES,
		dashboard.LIVE_SESSION_MAX_IMAGE_TOTAL_BYTES,
		bridge.MAX_IMAGE_TOTAL_BYTES,
	],
];

describe("wire constants", () => {
	it("agrees on the protocol version", () => {
		expect(LIVE_SESSION_PROTOCOL_VERSION).toBe(dashboard.LIVE_SESSION_PROTOCOL_VERSION);
		expect(LIVE_SESSION_PROTOCOL_VERSION).toBe(bridge.LIVE_SESSION_PROTOCOL_VERSION);
	});

	it("sizes every buffer identically in all three copies", () => {
		for (const [name, wire, broker, extension] of bufferLimits) {
			expect(wire, `${name} in the dashboard copy`).toBe(broker);
			expect(wire, `${name} in the bridge copy`).toBe(extension);
		}
	});
});

describe("wire types", () => {
	it("shares the mode, status and channel unions with both consumers", () => {
		expectTypeOf<LiveSessionMode>().toEqualTypeOf<dashboard.LiveSessionMode>();
		expectTypeOf<LiveSessionStatus>().toEqualTypeOf<dashboard.LiveSessionStatus>();
		expectTypeOf<LiveSessionInputChannel>().toEqualTypeOf<dashboard.LiveSessionInputChannel>();
		expectTypeOf<LiveSessionMode>().toEqualTypeOf<bridge.LiveSessionMode>();
		expectTypeOf<LiveSessionStatus>().toEqualTypeOf<bridge.LiveSessionStatus>();
		expectTypeOf<LiveSessionInputChannel>().toEqualTypeOf<bridge.LiveSessionInputChannel>();
	});

	it("keeps the dashboard summary assignable to the wire summary", () => {
		expectTypeOf<dashboard.LiveSessionSummary>().toExtend<LiveSessionSummary>();
	});

	it("keeps the wire goal progress a widening of the dashboard's goal progress", () => {
		expectTypeOf<GoalProgress>().toExtend<LiveSessionGoalProgress>();
	});
});

describe("live feature names", () => {
	it("publishes the subagent panel under the bridge's canonical spelling", () => {
		const publishedByBridge: LiveFeatureName = SUBAGENT_FEATURE_NAME;
		expect(publishedByBridge).toBe("subagent-workflow");
	});

	it("recognizes every name the extension bridge can publish", () => {
		const publishedByDashboard: DashboardFeatureName = "subagent-workbench";
		expectTypeOf<LiveFeatureName>().toExtend<LiveSessionFeatureName>();
		expect(isDashboardFeatureName(publishedByDashboard)).toBe(true);
	});

	it("maps the dashboard's extension-bridge spelling onto the canonical name", () => {
		expect(Object.hasOwn(LIVE_SESSION_FEATURE_ALIASES, "subagent-workbench")).toBe(true);
		expect(normalizeLiveSessionFeatureName("subagent-workbench")).toBe(SUBAGENT_FEATURE_NAME);
		expect(normalizeLiveSessionFeatureName(SUBAGENT_FEATURE_NAME)).toBe(SUBAGENT_FEATURE_NAME);
	});
});
