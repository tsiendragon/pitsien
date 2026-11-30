export const LIVE_SESSION_PROTOCOL_VERSION = 2 as const;
export const LIVE_SESSION_MAX_EVENT_BYTES = 8 * 1024 * 1024;
export const LIVE_SESSION_MAX_SNAPSHOT_BYTES = 8 * 1024 * 1024;
export const LIVE_SESSION_MAX_COMMAND_BYTES = 8 * 1024 * 1024;
export const LIVE_SESSION_MAX_BUFFER_BYTES = 16 * 1024 * 1024;
export const LIVE_SESSION_MAX_PROMPT_BYTES = 128 * 1024;
export const LIVE_SESSION_MAX_IMAGE_BYTES = 3 * 1024 * 1024;
export const LIVE_SESSION_MAX_IMAGES = 4;
export const LIVE_SESSION_MAX_IMAGE_TOTAL_BYTES = 6 * 1024 * 1024;

export type LiveSessionMode = "tui" | "rpc";
export type LiveSessionStatus = "idle" | "running" | "reconnecting";

export interface LiveSessionGroup {
	id: string;
	name: string;
	sessionIds: string[];
	createdAt: string;
	updatedAt: string;
}

/**
 * Browser-side organization metadata for a live Pi session (sidebar tags +
 * pin + appearance + the tmux session hosting a dashboard-started live Pi). Persisted
 * server-side keyed by pi `sessionId`; intentionally kept out of
 * {@link LiveSessionSummary} so the versioned live-session wire protocol is
 * untouched.
 */
export interface LiveSessionMeta {
	tags: string[];
	pinned: boolean;
	/** Optional user-chosen #RRGGBB marker, separate from the running status. */
	color?: string;
	/** Optional title symbol, at most 24 UTF-16 units after trimming. */
	emoji?: string;
	/** Namespaced tmux session (`pi-dash-live-xxxxxxxx`) — terminal access path. */
	tmux?: string;
	updatedAt: string;
}

export type LiveSessionMetaPatch = Partial<Pick<LiveSessionMeta, "tags" | "pinned" | "color" | "emoji">>;

/**
 * A repo the Live Pi start field offers by keyword: a direct child of a folder
 * configured in `liveSessions.repoRoots`. Dashboard-local REST shape; it is not
 * part of the live-session wire protocol.
 */
export interface RepoCandidate {
	name: string;
	path: string;
	/** Checkout marker (`.git` present) — the completion menu labels these rows. */
	git: boolean;
}

/**
 * What the model was actually sent, normalized by the bridge's `context-view.ts`.
 * Read-only view for the dashboard's context inspector; not a wire protocol type
 * (the command result is opaque JSON on the wire).
 *
 * `version` is absent when the running Pi session uses an older build of the
 * extension: a missing field then means "not reported", not "empty".
 */
export type LiveSessionContextCategory =
	| "system"
	| "tools"
	| "user"
	| "assistant"
	| "tool_call"
	| "tool_result"
	| "reasoning"
	| "other";

export interface LiveSessionContextItem {
	index: number;
	kind: "message" | "tool_call" | "tool_result" | "reasoning" | "other";
	category: LiveSessionContextCategory;
	role: string;
	label: string;
	/** Readable text, already clipped by the bridge when it is very long. */
	text: string;
	/** True character count before clipping. */
	chars: number;
	/** Approximate tokens (see `estimateTokens` in the bridge). */
	tokens: number;
	images?: number;
	truncated?: boolean;
}

export interface LiveSessionContextTool {
	name: string;
	description: string;
	descriptionChars: number;
	parameters: string;
	parametersChars: number;
	tokens: number;
	truncated?: boolean;
}

export interface LiveSessionContextSystemPart {
	kind: "base" | "context_file" | "skills" | "guidelines";
	label: string;
	chars: number;
	tokens: number;
	count?: number;
}

export interface LiveSessionContextView {
	/** Shape version of this view; absent = the session runs an older extension build. */
	version?: number;
	/** `provider_request` = the latest real payload; `reconstructed` = approximation. */
	source: "provider_request" | "reconstructed";
	/** Detected provider wire format (`openai-responses`, `anthropic-messages`, …). */
	format: string;
	generatedAt: number;
	capturedAt?: number;
	model?: { provider: string; id: string };
	system: { text: string; chars: number; tokens: number; truncated?: boolean };
	systemParts: LiveSessionContextSystemPart[];
	tools: LiveSessionContextTool[];
	messages: LiveSessionContextItem[];
	totals: { tokens: number; chars: number; byCategory: Record<LiveSessionContextCategory, number> };
	/** pi's own context usage, for calibration against the estimate. */
	contextUsage?: { tokens: number | null; contextWindow: number; percent: number | null };
	/** Non-content request fields (model, reasoning, tool_choice, …), JSON-rendered. */
	settings: Record<string, string>;
	truncated: boolean;
}

/**
 * Minimal checklist progress the live-session wire carries.
 *
 * The dashboard's own `GoalProgress` (from `apps/dashboard/shared/src/goal-anchor.ts`)
 * is a superset of these fields (milestone/action counters, goal status); it
 * extends this shape in the Dashboard's re-export so the wire protocol does not
 * depend on dashboard-only goal-anchor parsing. Values are copied verbatim, so
 * `done`/`total`/`needsUser`/`stale` must keep their dashboard meaning.
 */
export interface LiveSessionGoalProgress {
	done: number;
	total: number;
	/** Open blockers whose disposition is `needs_user`. */
	needsUser: number;
	/** True when the checklist is probably out of date; see `goalStaleness`. */
	stale: boolean;
}

export interface LiveSessionSummary {
	processInstanceId: string;
	sessionId: string;
	role?: "main" | "subagent";
	parentSessionId?: string;
	parentToolCallId?: string;
	subagentWorkId?: string;
	/** Workflow task identity from trace provenance, separate from the Pi session ID. */
	subagentTaskId?: string;
	sessionFile?: string;
	sessionName?: string;
	pid: number;
	cwd: string;
	canonicalCwd: string;
	mode: LiveSessionMode;
	model?: { provider: string; id: string };
	thinkingLevel?: string;
	status: LiveSessionStatus;
	claim: {
		state: "unclaimed" | "claimed";
		leaseId?: string;
		expiresAt?: number;
	};
	startedAt: number;
	lastActivityAt: number;
	revision: number;
	eventSequence: number;
	contextUsage?: {
		tokens: number | null;
		contextWindow: number;
		percent: number | null;
	};
	/**
	 * Where auto-compaction will actually fire for this session, resolved by the
	 * bridge from the same policy its trigger uses (`auto-compact-target` target vs
	 * pi's `reserveTokens` guard). Additive: absent = older bridge, and a consumer
	 * that ignores it simply draws no threshold marker.
	 *
	 * `candidates` names every enabled policy with its own token count so a UI can
	 * explain which one binds.
	 */
	compact?: {
		enabled: boolean;
		triggerTokens: number;
		candidates: { source: string; tokens: number }[];
	};
	/**
	 * Compaction running in this session right now, or absent when none is.
	 *
	 * pi gives extensions no “compaction started” event — only
	 * `session_before_compact` before and `session_compact` /
	 * `session_compact_failed` after — and its `isIdle()` is false for the whole
	 * run, so without this a dashboard could only say “工作中” while the
	 * summarization model was busy. The bridge holds inputs sent in that window
	 * and flushes them when this clears. Additive: absent = older bridge.
	 */
	compacting?: {
		/** When the compaction started (epoch ms). */
		since: number;
		/** What triggered it: /compact, the context threshold, or overflow recovery. */
		reason: "manual" | "threshold" | "overflow";
		/** True when the aborted turn is retried after this compaction. */
		willRetry: boolean;
	};
	/**
	 * Additive, optional capability list advertised by the bridge. Absent = older
	 * bridge. Adding values is backward compatible in both directions and does NOT
	 * change {@link LIVE_SESSION_PROTOCOL_VERSION}.
	 *
	 * `session_tree` = the bridge registers the `/ls-navigate` and `/ls-fork`
	 * extension commands. The dashboard must NOT send those commands without it:
	 * pi falls back to submitting an unrecognized `/command` text as a normal model
	 * prompt, which would pollute the conversation.
	 * `session_shutdown` = the bridge accepts a dedicated `ctx.shutdown()` command;
	 * never simulate shutdown by sending `/exit` through the prompt input channel.
	 */
	capabilities?: string[];
	git?: {
		root?: string;
		branch?: string;
		/** `origin` (or the first configured remote), with URL credentials removed. */
		remoteUrl?: string;
	};
	/**
	 * Checklist state of this session's goal anchor, derived from its own entries.
	 * Additive: absent = no goal was ever set (or an older server) and a consumer
	 * that ignores it simply draws no badge. Computed server-side so every row of
	 * the session list can show progress without shipping every session's timeline
	 * to the browser.
	 */
	goal?: LiveSessionGoalProgress;
}

export interface LiveSessionHello {
	type: "hello";
	protocolVersion: typeof LIVE_SESSION_PROTOCOL_VERSION;
	brokerToken: string;
	processInstanceId: string;
	pid: number;
	cwd: string;
	mode: LiveSessionMode;
	sessionId: string;
}

export interface LiveSessionSnapshot {
	type: "snapshot";
	processInstanceId: string;
	revision: number;
	sequence: number;
	summary: LiveSessionSummary;
	entries: unknown[];
}

export interface LiveSessionEventMessage {
	type: "event";
	processInstanceId: string;
	sequence: number;
	event: {
		type: string;
		data?: unknown;
		[key: string]: unknown;
	};
}

export interface LiveSessionCommandResult {
	type: "command_result";
	requestId: string;
	ok: boolean;
	result?: unknown;
	error?: { code: string; message: string };
}

export interface LiveSessionHeartbeat {
	type: "heartbeat";
	processInstanceId: string;
	at: number;
}

export interface LiveSessionGoodbye {
	type: "goodbye";
	processInstanceId: string;
	reason: string;
}

export type LiveSessionClientMessage =
	| LiveSessionHello
	| LiveSessionSnapshot
	| LiveSessionEventMessage
	| LiveSessionCommandResult
	| LiveSessionHeartbeat
	| LiveSessionGoodbye;

/** Which input surface/channel a message was sent from; drives queue attribution and (later) per-channel routing. */
export type LiveSessionInputChannel = "web" | "terminal" | "chatapp" | "mobile";

export interface LiveSessionImage {
	type: "image";
	data: string;
	mimeType: string;
}

/**
 * Commands the BTW side-chat adapter accepts (`extensions/btw/bridge.ts`).
 * The dashboard panel exposes all of them, so its whitelist must stay in sync.
 */
export type BtwFeatureCommand =
	| { type: "open" }
	| { type: "close" }
	| { type: "submit"; text: string }
	| { type: "abort" }
	| { type: "refresh-parent" };

export type LiveSessionCommand =
	| { type: "resync" }
	| { type: "claim"; browserClientId: string; requestedLeaseMs: number }
	| { type: "renew"; leaseId: string }
	| { type: "release"; leaseId: string }
	| {
			type: "input";
			text: string;
			images?: LiveSessionImage[];
			/** Input origin. Required so the shared queue never guesses attribution. */
			channel: LiveSessionInputChannel;
			deliverAs?: "steer" | "followUp";
	  }
	| { type: "abort"; leaseId: string }
	| { type: "set_session_name"; name: string }
	| { type: "get_models" }
	/** Read-only: what this session sends to the model. Dashboard-local REST shape
	 *  (`LiveSessionContextView`); answered by the bridge's `get_context` command. */
	| { type: "get_context" }
	| { type: "set_model"; provider: string; modelId: string }
	| { type: "compact"; leaseId: string }
	| { type: "reload" }
	| { type: "shutdown" }
	| { type: "feature_command"; leaseId: string; feature: "btw"; command: BtwFeatureCommand }
	| {
			type: "feature_command";
			leaseId: string;
			feature: "background-commands";
			command: { type: "background"; toolCallId: string };
	  }
	/** Read-only snapshot of prompts the bridge still holds before dispatch. */
	| { type: "get_queue" }
	/** Withdraw one still-queued prompt; a dispatched prompt cannot be recalled. */
	| { type: "cancel_queue_item"; id: string }
	| { type: "answer_ui"; id: string; value?: string; cancelled?: boolean }
	| { type: "answer_sudo"; id: string; password?: string; cancelled?: boolean };

/**
 * One decision the dashboard recorded: an extension request settled, a sudo run
 * authorized, or a queued prompt withdrawn. Never contains a password or sudo argv.
 */
export interface LiveSessionAuditEntry {
	at: number;
	processInstanceId: string;
	sessionId?: string;
	action: "allowed" | "denied" | "answered" | "cancelled" | "authorized" | "withdrawn";
	method?: "confirm" | "select" | "input" | "editor" | "sudo" | "queue";
	title?: string;
	client?: string;
	detail?: string;
}

/** One prompt the bridge is still holding before dispatch (`get_queue`). */
export interface LiveSessionQueueItem {
	id: string;
	text: string;
	channel: string;
	deliverAs?: "steer" | "followUp";
	imageCount: number;
}

export interface LiveSessionQueue {
	/** Oldest first; every one of these can still be withdrawn. */
	items: LiveSessionQueueItem[];
	/** Already handed to pi, so it cannot be recalled. */
	active: { id: string; text: string } | null;
}

/** A pending extension UI request projected from a live session (L1 emits `extension_ui`). */
export interface LiveSessionUiRequest {
	id: string;
	method: "confirm" | "select" | "input" | "editor" | "sudo";
	command?: string;
	cwd?: string;
	host?: string;
	expiresAt?: number;
	title: string;
	message?: string;
	options?: string[];
	placeholder?: string;
	prefill?: string;
}

export interface LiveSessionCommandEnvelope {
	type: "command";
	requestId: string;
	processInstanceId: string;
	command: LiveSessionCommand;
}

export type LiveSessionServerMessage =
	| { type: "welcome"; protocolVersion: typeof LIVE_SESSION_PROTOCOL_VERSION; heartbeatMs: number }
	| { type: "reject"; code: string; message: string }
	| LiveSessionCommandEnvelope;

export interface LiveSessionDetail {
	summary: LiveSessionSummary;
	entries: unknown[];
	/** Android compact-sync projection; thinking/tool details are loaded on demand. */
	compact?: boolean;
	/**
	 * Parsed goal anchor, cached server-side so it survives long sessions whose
	 * `goal-state` entry has already scrolled out of `entries`. Absent = the
	 * session never set a goal (or an older server that only ships entries).
	 */
	goal?: unknown;
	/**
	 * Unanswered extension UI requests for this session, mirrored by the registry
	 * so a browser that reconnects or switches pages can restore its dialog.
	 * The event stream alone is not enough: `extension_ui` is one-shot, so a
	 * missed event would strand pi waiting for an answer forever.
	 */
	pendingUi?: LiveSessionUiRequest[];
}

/**
 * Outcome of the bulk `reload` endpoint: every running Pi re-reads its
 * extensions/skills/prompts/themes in one call instead of one session at a time.
 */
export interface LiveSessionReloadResult {
	/** Main sessions whose Pi process accepted the `reload` command. */
	reloaded: string[];
	/** Subagent child processes left untouched so a running task is not killed. */
	skipped: string[];
	/** Sessions that could not be reached; the batch itself still succeeds. */
	failed: { processInstanceId: string; code: string; message: string }[];
}

export interface LiveSessionModelOption {
	provider: string;
	id: string;
	name: string;
	reasoning: boolean;
	contextWindow: number;
	thinkingLevels: string[];
}

export type LiveSessionBrowserEventType =
	| "live_session_attached"
	| "live_session_snapshot"
	| "live_session_event"
	| "live_session_claim_changed"
	| "live_session_goal_changed"
	| "live_session_reconnecting"
	| "live_session_detached"
	| "live_session_error";

export interface LiveSessionBrowserEvent {
	type: LiveSessionBrowserEventType;
	data: unknown;
}

/**
 * Payload of `live_session_goal_changed`.
 *
 * The server watches session files directly, so goal changes reach the browser
 * even when the session process does not project them into snapshots (older
 * bridge code, no reload since the goal was created). `null` means the session
 * has no goal — cleared, or never set one.
 */
export interface LiveSessionGoalChangedFrame {
	processInstanceId: string;
	goal: LiveSessionGoalProgress | null;
	anchor: unknown;
}

/**
 * Parse a bridge `summary_update` payload.
 *
 * Both the registry (server-side summary) and the browser (open page) apply the
 * same telemetry, so the parsing lives here once instead of drifting in two
 * places. Unknown/invalid fields are dropped rather than trusted: a malformed
 * frame must never blank a number the UI already shows.
 *
 * `tokens`/`percent` stay nullable on purpose — right after a compaction pi has no
 * post-compaction assistant usage yet and reports `null` ("unknown"), which is not
 * the same as `0`.
 */
export function parseLiveSessionContextUsage(value: unknown): LiveSessionSummary["contextUsage"] | undefined {
	const record = asRecord(value);
	if (!record) return undefined;
	const contextWindow = record.contextWindow;
	if (typeof contextWindow !== "number" || !Number.isFinite(contextWindow) || contextWindow <= 0) return undefined;
	const tokens = numberOrNull(record.tokens);
	const percent = numberOrNull(record.percent);
	if (tokens === undefined || percent === undefined) return undefined;
	return { tokens, contextWindow, percent };
}

/** Parse the effective auto-compaction trigger a bridge advertised. */
export function parseLiveSessionCompact(value: unknown): LiveSessionSummary["compact"] | undefined {
	const record = asRecord(value);
	if (!record) return undefined;
	const triggerTokens = record.triggerTokens;
	if (typeof triggerTokens !== "number" || !Number.isFinite(triggerTokens)) return undefined;
	const candidates = Array.isArray(record.candidates)
		? record.candidates.flatMap((candidate) => {
				const entry = asRecord(candidate);
				return entry &&
					typeof entry.source === "string" &&
					typeof entry.tokens === "number" &&
					Number.isFinite(entry.tokens)
					? [{ source: entry.source, tokens: entry.tokens }]
					: [];
			})
		: [];
	return { enabled: record.enabled === true, triggerTokens, candidates };
}

/** Live status a bridge reports: pi's own busy/idle view, or a dropped socket. */
export function parseLiveSessionStatus(value: unknown): LiveSessionStatus | undefined {
	return value === "idle" || value === "running" || value === "reconnecting" ? value : undefined;
}

/**
 * Parse the live compaction marker: an object while one runs, `null` when the
 * bridge says none is (a patch must be able to clear the field), `undefined`
 * when the value is unknown/invalid and must be left alone.
 */
export function parseLiveSessionCompacting(value: unknown): LiveSessionSummary["compacting"] | null | undefined {
	if (value === null) return null;
	const record = asRecord(value);
	if (!record) return undefined;
	const { since, reason, willRetry } = record;
	if (typeof since !== "number" || !Number.isFinite(since)) return undefined;
	if (reason !== "manual" && reason !== "threshold" && reason !== "overflow") return undefined;
	if (typeof willRetry !== "boolean") return undefined;
	return { since, reason, willRetry };
}

/**
 * Fields of a summary a `summary_update` event may patch.
 *
 * Snapshots carry the whole summary but are only rebuilt at connect / resync /
 * tree / fork, so anything that changes every turn (context usage, the compaction
 * trigger) or without any agent event at all (busy/idle status) travels as a
 * patch on the event stream instead.
 */
export interface LiveSessionSummaryPatch {
	status?: LiveSessionStatus;
	contextUsage?: LiveSessionSummary["contextUsage"];
	compact?: LiveSessionSummary["compact"];
	/**
	 * Running compaction, or `null` when the one that was running ended.
	 * Absent = unchanged — never “cleared”, so a partial patch cannot hide a
	 * compaction that is still holding the input queue.
	 */
	compacting?: LiveSessionSummary["compacting"] | null;
}

/**
 * Parse the data of a `summary_update` event.
 *
 * Invalid or unknown fields are dropped rather than written through: a partial
 * or corrupt patch must never overwrite a good value with a worse one.
 */
export function parseLiveSessionSummaryPatch(value: unknown): LiveSessionSummaryPatch | undefined {
	const record = asRecord(value);
	if (!record) return undefined;
	const patch: LiveSessionSummaryPatch = {};
	const status = parseLiveSessionStatus(record.status);
	if (status) patch.status = status;
	const contextUsage = parseLiveSessionContextUsage(record.contextUsage);
	if (contextUsage) patch.contextUsage = contextUsage;
	const compact = parseLiveSessionCompact(record.compact);
	if (compact) patch.compact = compact;
	const compacting = parseLiveSessionCompacting(record.compacting);
	if (compacting !== undefined) patch.compacting = compacting;
	return Object.keys(patch).length > 0 ? patch : undefined;
}

/**
 * Merge a patch into a summary in place, on the server and in the browser alike
 * (one implementation, so both can never disagree about what a patch means).
 */
export function applyLiveSessionSummaryPatch(summary: LiveSessionSummary, patch: LiveSessionSummaryPatch): void {
	if (patch.status !== undefined) summary.status = patch.status;
	if (patch.contextUsage !== undefined) summary.contextUsage = patch.contextUsage;
	if (patch.compact !== undefined) summary.compact = patch.compact;
	if (patch.compacting === null) delete summary.compacting;
	else if (patch.compacting !== undefined) summary.compacting = patch.compacting;
}

function asRecord(value: unknown): Record<string, unknown> | undefined {
	return value && typeof value === "object" && !Array.isArray(value) ? (value as Record<string, unknown>) : undefined;
}

function numberOrNull(value: unknown): number | null | undefined {
	if (value === null) return null;
	return typeof value === "number" && Number.isFinite(value) ? value : undefined;
}
