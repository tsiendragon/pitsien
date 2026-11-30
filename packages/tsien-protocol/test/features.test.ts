// The subagent panel has two spellings in the wild; the wire must resolve both to one feature.

import { describe, expect, it } from "vitest";
import {
	isLiveSessionFeatureName,
	LIVE_SESSION_FEATURE_ALIASES,
	LIVE_SESSION_FEATURE_NAMES,
	normalizeLiveSessionFeatureName,
	SUBAGENT_FEATURE_NAME,
} from "../src/index.ts";

describe("live feature names", () => {
	it("publishes the subagent panel as subagent-workflow", () => {
		expect(SUBAGENT_FEATURE_NAME).toBe("subagent-workflow");
		expect(LIVE_SESSION_FEATURE_NAMES).toContain("subagent-workflow");
	});

	it("resolves the legacy subagent-workbench spelling to the canonical name", () => {
		expect(normalizeLiveSessionFeatureName("subagent-workbench")).toBe("subagent-workflow");
		expect(normalizeLiveSessionFeatureName("subagent-workflow")).toBe("subagent-workflow");
	});

	it("recognizes every published feature name unchanged", () => {
		for (const name of LIVE_SESSION_FEATURE_NAMES) {
			expect(normalizeLiveSessionFeatureName(name)).toBe(name);
		}
	});

	it("rejects unknown or non-string names instead of guessing", () => {
		expect(normalizeLiveSessionFeatureName("subagent")).toBeUndefined();
		expect(normalizeLiveSessionFeatureName(undefined)).toBeUndefined();
		expect(normalizeLiveSessionFeatureName(1)).toBeUndefined();
	});

	it("keeps aliases out of the canonical list", () => {
		expect(isLiveSessionFeatureName("subagent-workbench")).toBe(false);
		expect(isLiveSessionFeatureName("subagent-workflow")).toBe(true);
		expect(Object.values(LIVE_SESSION_FEATURE_ALIASES).every(isLiveSessionFeatureName)).toBe(true);
	});
});
