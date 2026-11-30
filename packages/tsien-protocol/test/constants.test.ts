// Wire constants are frozen: the dashboard broker and the pi bridge both size their buffers from them.

import { describe, expect, it } from "vitest";
import {
	LIVE_SESSION_MAX_BUFFER_BYTES,
	LIVE_SESSION_MAX_COMMAND_BYTES,
	LIVE_SESSION_MAX_EVENT_BYTES,
	LIVE_SESSION_MAX_IMAGE_BYTES,
	LIVE_SESSION_MAX_IMAGE_TOTAL_BYTES,
	LIVE_SESSION_MAX_IMAGES,
	LIVE_SESSION_MAX_PROMPT_BYTES,
	LIVE_SESSION_MAX_SNAPSHOT_BYTES,
	LIVE_SESSION_PROTOCOL_VERSION,
} from "../src/index.ts";

describe("live-session wire constants", () => {
	it("keeps the protocol version at 2", () => {
		expect(LIVE_SESSION_PROTOCOL_VERSION).toBe(2);
	});

	it("keeps the 8 MB frame limits", () => {
		expect(LIVE_SESSION_MAX_EVENT_BYTES).toBe(8 * 1024 * 1024);
		expect(LIVE_SESSION_MAX_SNAPSHOT_BYTES).toBe(8 * 1024 * 1024);
		expect(LIVE_SESSION_MAX_COMMAND_BYTES).toBe(8 * 1024 * 1024);
	});

	it("keeps the 16 MB connection buffer", () => {
		expect(LIVE_SESSION_MAX_BUFFER_BYTES).toBe(16 * 1024 * 1024);
		expect(LIVE_SESSION_MAX_BUFFER_BYTES).toBeGreaterThan(LIVE_SESSION_MAX_EVENT_BYTES);
	});

	it("keeps the prompt, image and image-count limits", () => {
		expect(LIVE_SESSION_MAX_PROMPT_BYTES).toBe(128 * 1024);
		expect(LIVE_SESSION_MAX_IMAGE_BYTES).toBe(3 * 1024 * 1024);
		expect(LIVE_SESSION_MAX_IMAGES).toBe(4);
		expect(LIVE_SESSION_MAX_IMAGE_TOTAL_BYTES).toBe(6 * 1024 * 1024);
	});

	it("keeps the image limits self-consistent", () => {
		expect(LIVE_SESSION_MAX_IMAGE_BYTES * LIVE_SESSION_MAX_IMAGES).toBeGreaterThan(
			LIVE_SESSION_MAX_IMAGE_TOTAL_BYTES,
		);
		expect(LIVE_SESSION_MAX_IMAGE_TOTAL_BYTES).toBeLessThan(LIVE_SESSION_MAX_EVENT_BYTES);
	});
});
