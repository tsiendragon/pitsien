/** Pi SettingsStorage adapter for the unified file, with legacy runtime state kept separate. */

import type { SettingsScope, SettingsStorage } from "../settings-manager.ts";
import { FileSettingsStorage } from "../settings-manager.ts";
import { isDefaultPitsienAgentDir } from "./paths.ts";
import { updatePitsienConfigSectionSync } from "./sync.ts";

export const PI_RUNTIME_STATE_FIELDS = new Set(["lastChangelogVersion"]);

/** True only for the normal user agent directory; custom/isolated directories never opt in. */
export function shouldUsePitsienConfig(agentDir: string): boolean {
	return isDefaultPitsienAgentDir(agentDir);
}

/** Merge current unified preferences with legacy runtime state, and write each to its own owner. */
export class PitsienSettingsStorage implements SettingsStorage {
	private legacy: FileSettingsStorage;
	private readonly configPath: string;

	constructor(cwd: string, agentDir: string, configPath: string) {
		this.legacy = new FileSettingsStorage(cwd, agentDir);
		this.configPath = configPath;
	}

	withLock(scope: SettingsScope, fn: (current: string | undefined) => string | undefined): void {
		if (scope === "project") {
			this.legacy.withLock(scope, fn);
			return;
		}
		this.legacy.withLock("global", (legacyCurrent) => {
			let legacyFallback: { next: string | undefined } | undefined;
			let stateChanged = false;
			let nextState: Record<string, unknown> = {};
			updatePitsienConfigSectionSync(this.configPath, "pi", (unified) => {
				if (unified === undefined) {
					legacyFallback = { next: fn(legacyCurrent) };
					return undefined;
				}
				const state = legacyCurrent === undefined ? {} : parseState(legacyCurrent);
				const next = fn(JSON.stringify({ ...unified, ...state }));
				if (next === undefined) return undefined;
				const updated = parseSettings(next);
				const preferences = { ...updated };
				for (const field of PI_RUNTIME_STATE_FIELDS) delete preferences[field];
				nextState = { ...state };
				for (const field of PI_RUNTIME_STATE_FIELDS) {
					if (!Object.hasOwn(updated, field)) continue;
					if (Object.hasOwn(nextState, field) && nextState[field] === updated[field]) continue;
					nextState[field] = updated[field];
					stateChanged = true;
				}
				return preferences;
			});
			if (legacyFallback) return legacyFallback.next;
			return stateChanged ? JSON.stringify(nextState, null, 2) : undefined;
		});
	}
}

function parseSettings(source: string): Record<string, unknown> {
	const value: unknown = JSON.parse(source);
	if (typeof value !== "object" || value === null || Array.isArray(value)) {
		throw new Error("Settings must be a JSON object");
	}
	return value as Record<string, unknown>;
}

function parseState(source: string): Record<string, unknown> {
	const settings = parseSettings(source);
	return Object.fromEntries(
		[...PI_RUNTIME_STATE_FIELDS]
			.filter((field) => Object.hasOwn(settings, field))
			.map((field) => [field, settings[field]]),
	);
}
