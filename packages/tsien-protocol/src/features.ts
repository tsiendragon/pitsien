/**
 * Names of the live "features" a pi process publishes next to the live-session
 * timeline (`live_feature_snapshot` events, `get_features` snapshots).
 *
 * Two spellings exist in the wild for the subagent panel: the bridge publishes
 * the live feature as `subagent-workflow`, while the dashboard's extension
 * bridge (the request/response channel used by `WorkbenchPanel`) knows the same
 * extension as `subagent-workbench`. Both refer to
 * `pi-tsien-subagent-workbench`, so the wire keeps one canonical name and
 * accepts the older one as an alias instead of letting the two spellings drift
 * into two separate panels.
 */

/** Live feature names a bridge may publish. */
export const LIVE_SESSION_FEATURE_NAMES = [
	"btw",
	"schedule",
	"background-commands",
	"subagent-workflow",
	"proof-jobs",
] as const;

export type LiveSessionFeatureName = (typeof LIVE_SESSION_FEATURE_NAMES)[number];

/** Canonical live feature of `pi-tsien-subagent-workbench`. */
export const SUBAGENT_FEATURE_NAME = "subagent-workflow" as const;

/**
 * Older/dashboard-side spellings, mapped to the canonical live feature name.
 * Accepting them on read is additive: a published feature never uses an alias.
 */
export const LIVE_SESSION_FEATURE_ALIASES: Readonly<Record<string, LiveSessionFeatureName>> = {
	"subagent-workbench": SUBAGENT_FEATURE_NAME,
};

/**
 * Canonical name for a feature string from a snapshot, its alias when it is one,
 * and `undefined` for names this protocol does not know.
 */
export function normalizeLiveSessionFeatureName(value: unknown): LiveSessionFeatureName | undefined {
	if (typeof value !== "string") return undefined;
	if (isLiveSessionFeatureName(value)) return value;
	return LIVE_SESSION_FEATURE_ALIASES[value];
}

/** True for canonical live feature names only; aliases are handled by the normalizer. */
export function isLiveSessionFeatureName(value: string): value is LiveSessionFeatureName {
	return (LIVE_SESSION_FEATURE_NAMES as readonly string[]).includes(value);
}
