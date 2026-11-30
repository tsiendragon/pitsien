/**
 * Live-session wire protocol shared by the dashboard broker and the pi live-session
 * bridge.
 *
 * One definition, two consumers: the dashboard serves it from the broker/registry
 * side, the pi extension writes it from the bridge side. Both used to carry their
 * own copy, which drifted in names and type strictness while the values on the wire
 * stayed the same. The values are frozen here; a consumer that needs a
 * dashboard-private or bridge-private shape extends these types locally instead of
 * adding fields to the wire.
 *
 * Status: this package is the intended authoritative source, but the two copies are not switched
 * over yet — `apps/dashboard/shared/src/live-sessions.ts` is still the only runtime authority and
 * `extensions/packages/pi-tsien-live-session/src/protocol.ts` still carries the bridge copy.
 * `test/contract.test.ts` asserts that all three agree, so the copies cannot drift before the
 * dependency wiring lands; that wiring is the next step, not part of this package.
 */

export {
	isLiveSessionFeatureName,
	LIVE_SESSION_FEATURE_ALIASES,
	LIVE_SESSION_FEATURE_NAMES,
	type LiveSessionFeatureName,
	normalizeLiveSessionFeatureName,
	SUBAGENT_FEATURE_NAME,
} from "./features.ts";
export type {
	LiveSessionContextCategory,
	LiveSessionContextItem,
	LiveSessionContextSystemPart,
	LiveSessionContextTool,
	LiveSessionContextView,
} from "./live-sessions.ts";
export {
	applyLiveSessionSummaryPatch,
	type BtwFeatureCommand,
	LIVE_SESSION_MAX_BUFFER_BYTES,
	LIVE_SESSION_MAX_COMMAND_BYTES,
	LIVE_SESSION_MAX_EVENT_BYTES,
	LIVE_SESSION_MAX_IMAGE_BYTES,
	LIVE_SESSION_MAX_IMAGE_TOTAL_BYTES,
	LIVE_SESSION_MAX_IMAGES,
	LIVE_SESSION_MAX_PROMPT_BYTES,
	LIVE_SESSION_MAX_SNAPSHOT_BYTES,
	LIVE_SESSION_PROTOCOL_VERSION,
	type LiveSessionBrowserEvent,
	type LiveSessionBrowserEventType,
	type LiveSessionClientMessage,
	type LiveSessionCommand,
	type LiveSessionCommandEnvelope,
	type LiveSessionCommandResult,
	type LiveSessionDetail,
	type LiveSessionEventMessage,
	type LiveSessionGoalChangedFrame,
	type LiveSessionGoalProgress,
	type LiveSessionGoodbye,
	type LiveSessionGroup,
	type LiveSessionHeartbeat,
	type LiveSessionHello,
	type LiveSessionImage,
	type LiveSessionInputChannel,
	type LiveSessionMeta,
	type LiveSessionMetaPatch,
	type LiveSessionMode,
	type LiveSessionModelOption,
	type LiveSessionQueue,
	type LiveSessionQueueItem,
	type LiveSessionReloadResult,
	type LiveSessionServerMessage,
	type LiveSessionSnapshot,
	type LiveSessionStatus,
	type LiveSessionSummary,
	type LiveSessionSummaryPatch,
	type LiveSessionUiRequest,
	parseLiveSessionCompact,
	parseLiveSessionCompacting,
	parseLiveSessionContextUsage,
	parseLiveSessionStatus,
	parseLiveSessionSummaryPatch,
	type RepoCandidate,
} from "./live-sessions.ts";
