package com.sam.pidash.domain.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** Live Pi uses processInstanceId/sessionId, never a synthetic chat slot key. */
@Serializable
data class LiveSummary(
    val processInstanceId: String,
    val sessionId: String,
    val sessionName: String? = null,
    val cwd: String,
    val canonicalCwd: String? = null,
    val pid: Int = 0,
    val mode: String = "tui",
    val role: String = "main",
    val parentSessionId: String? = null,
    val sessionFile: String? = null,
    val model: LiveModel? = null,
    val thinkingLevel: String? = null,
    val status: String = "idle",
    val claim: LiveClaim = LiveClaim(),
    val startedAt: Long = 0,
    val lastActivityAt: Long = 0,
    val revision: Long = 0,
    val eventSequence: Long = 0,
    val capabilities: List<String> = emptyList(),
    val contextUsage: LiveContextUsage? = null,
    val git: LiveGitInfo? = null,
) {
    val title: String get() = sessionName?.takeIf { it.isNotBlank() } ?: "Pi $pid"
    val canShutdown: Boolean get() = mode == "tui" && status != "reconnecting" && "session_shutdown" in capabilities
    /** `/clear` is an extension command; never send it as plain text without this capability. */
    val canClear: Boolean get() = mode == "tui" && status != "reconnecting" && "session_clear" in capabilities
}

@Serializable
data class LiveGitInfo(
    val root: String? = null,
    val branch: String? = null,
    /** Server-scrubbed remote URL; absent for non-git directories or repos without a remote. */
    val remoteUrl: String? = null,
)
@Serializable
data class LiveModel(val provider: String, val id: String)
@Serializable
data class LiveClaim(val state: String = "unclaimed", val leaseId: String? = null, val expiresAt: Long? = null)
@Serializable
data class LiveContextUsage(val tokens: Long? = null, val contextWindow: Long = 0, val percent: Double? = null)
@Serializable
data class LiveUiRequest(
    val id: String,
    val method: String,
    val title: String = "",
    val message: String? = null,
    val options: List<String> = emptyList(),
    val placeholder: String? = null,
    val prefill: String? = null,
    val command: String? = null,
    val cwd: String? = null,
    val host: String? = null,
    val expiresAt: Long? = null,
)
@Serializable
data class LiveDetail(
    val summary: LiveSummary,
    val entries: List<JsonElement> = emptyList(),
    val pendingUi: List<LiveUiRequest> = emptyList(),
    val goal: JsonElement? = null,
    /** Server sent the compact projection; full tool detail is optional. */
    val compact: Boolean = false,
    val replayEpoch: String? = null,
    /**
     * How many entries the server still retains for this session. The snapshot carries only
     * the newest window, so `totalEntries > entries.size` is exactly the older history the
     * reader has not loaded yet. Zero means an older dashboard that does not report it.
     */
    val totalEntries: Int = 0,
    /** The server window cut off older retained entries; there is more to fetch. */
    val entriesTruncated: Boolean = false,
)

/**
 * One page of older transcript entries from `/entries`.
 *
 * `before` is an exclusive index in the server's current retained timeline, so
 * `nextBefore` is the cursor for the next page; null means the retained start was reached.
 */
@Serializable
data class LiveEntryPage(
    val entries: List<JsonElement> = emptyList(),
    val hasMore: Boolean = false,
    val nextBefore: Int? = null,
)
/** One decision recorded by the dashboard: who settled what, and when. */
@Serializable
data class LiveAuditEntry(
    val at: Long = 0,
    val processInstanceId: String = "",
    val sessionId: String? = null,
    val action: String = "",
    val method: String? = null,
    val title: String? = null,
    val client: String? = null,
    val detail: String? = null,
)

/** A prompt the bridge is still holding before dispatch (see `get_queue`). */
@Serializable
data class LiveQueueItem(
    val id: String,
    val text: String = "",
    val channel: String = "",
    val deliverAs: String? = null,
    val imageCount: Int = 0,
)

@Serializable
data class LiveQueue(val items: List<LiveQueueItem> = emptyList(), val active: LiveQueueItem? = null)

@Serializable
data class LiveMeta(val tags: List<String> = emptyList(), val pinned: Boolean = false, val tmux: String? = null, val emoji: String = "", val color: String = "")
@Serializable
data class LiveRepoCandidate(val name: String, val path: String, val git: Boolean = false)

/** One skill advertised by the dashboard host; names are inserted as `/skill:<name>`. */
@Serializable
data class LiveSkill(val name: String, val description: String = "")
@Serializable
data class LiveStartOptions(val roots: List<String> = emptyList())
@Serializable
data class LiveModelOption(
    val provider: String,
    val id: String,
    val name: String = "",
    val reasoning: Boolean = false,
    val contextWindow: Long = 0,
    val thinkingLevels: List<String> = emptyList(),
)
@Serializable
data class LiveBackgroundTask(
    val taskId: String,
    val title: String = "",
    val status: String = "",
    val command: String = "",
    val cwd: String = "",
    val mode: String? = null,
    val toolCallId: String? = null,
    val pid: Int? = null,
    val startedAt: Long = 0,
    val endedAt: Long? = null,
    val exitCode: Int? = null,
    val exitReason: String? = null,
    val outputBytes: Long = 0,
    val outputTail: String = "",
    val outputTruncated: Boolean = false,
    val error: String? = null,
)

@Serializable
data class LiveBackgroundSnapshot(
    val revision: Int = 0,
    val generatedAt: Long = 0,
    val tasks: List<LiveBackgroundTask> = emptyList(),
)

@Serializable
data class LiveUsageTotals(
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val cacheReadTokens: Long = 0,
    val cacheWriteTokens: Long = 0,
    val totalTokens: Long = 0,
    val costUsd: Double = 0.0,
)

@Serializable
data class LiveUsageModel(
    val key: String,
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val cacheReadTokens: Long = 0,
    val cacheWriteTokens: Long = 0,
    val totalTokens: Long = 0,
    val costUsd: Double = 0.0,
    val effectiveUsdPerMillionTokens: Double = 0.0,
)

@Serializable
data class LiveUsageSession(
    val key: String,
    val label: String = "",
    val sessionId: String? = null,
    val sessionFile: String? = null,
    val cwd: String? = null,
    val totalTokens: Long = 0,
    val costUsd: Double = 0.0,
)

@Serializable
data class LiveUsageDay(
    val date: String,
    val totalTokens: Long = 0,
    val costUsd: Double = 0.0,
)

@Serializable
data class LiveUsageReport(
    val month: String = "",
    val timezone: String = "",
    val currency: String = "USD",
    val total: LiveUsageTotals = LiveUsageTotals(),
    val models: List<LiveUsageModel> = emptyList(),
    val sessions: List<LiveUsageSession> = emptyList(),
    val daily: List<LiveUsageDay> = emptyList(),
    val recordCount: Int = 0,
)

/** One session file in the fork family returned by `/api/session-tree`. */
@Serializable
data class LiveSessionTreeEntry(
    val key: String,
    val file: String,
    val sessionId: String? = null,
    val cwd: String? = null,
    val timestamp: String? = null,
    val entryCount: Int = 0,
    val leafId: String? = null,
    val isFocus: Boolean = false,
    val isLive: Boolean = false,
    /** Session key this file was forked from, when it belongs to the family. */
    val forkOf: String? = null,
    /** Entry id where the branches diverge. */
    val forkAnchorId: String? = null,
    val partial: Boolean = false,
)

@Serializable
data class LiveSessionTree(
    val focusKey: String = "",
    val sessions: List<LiveSessionTreeEntry> = emptyList(),
    val truncated: Boolean = false,
    val generatedAt: Long = 0,
)

@Serializable
data class LiveGroup(val id: String, val name: String, val sessionIds: List<String> = emptyList())
@Serializable
data class LiveOrder(val order: List<String> = emptyList(), val sectionOrder: List<String> = emptyList())
data class LiveOrganization(
    val groups: List<LiveGroup> = emptyList(),
    val order: LiveOrder = LiveOrder(),
    val loaded: Boolean = false,
    val error: String? = null,
)

@Serializable
data class LiveLease(val leaseId: String, val expiresAt: Long? = null)

/**
 * Ceiling for one in-memory transcript, older pages included.
 *
 * The server retains at most 1000 entries per session, so this only ever bites when the
 * client keeps several sessions' worth of loaded pages alive; reached, the oldest loaded
 * rows are dropped and the UI says so instead of silently claiming a complete history.
 */
const val MAX_TRANSCRIPT_ENTRIES = 4_000

data class AggregatedLiveSession(
    val key: SessionKey,
    val backendName: String,
    val summary: LiveSummary,
    val meta: LiveMeta = LiveMeta(),
)
data class LiveBackendState(
    val connected: Boolean = false,
    val needsToken: Boolean = false,
    val message: String? = null,
)
@Serializable
data class LiveImage(val mimeType: String, val data: String)

data class LiveTimelineItem(
    val id: String,
    val role: String,
    val text: String,
    val timestamp: Long = 0,
    /** Thinking prose is never retained; empty and visible blocks both count. */
    val thinkingCount: Int = 0,
    val toolName: String? = null,
    val isError: Boolean = false,
    val entryId: String? = null,
    val forkable: Boolean = false,
    val channel: String? = null,
    val status: String = "done",
    val intermediate: Boolean = false,
    val images: List<LiveImage> = emptyList(),
    /** Tool call identity so one call and its result stay a single transcript line. */
    val toolCallId: String? = null,
    /** Raw arguments of that call; rendered as one collapsed line, never as prose. */
    val toolArgs: String? = null,
    /** Compact sync omitted tool arguments; load full record on demand. */
    val toolArgsOmitted: Boolean = false,
    /** Compact sync omitted tool output; load full record on demand. */
    val toolOutputOmitted: Boolean = false,
    /** Compact sync omitted inline images; load full record on demand. */
    val imagesOmitted: Boolean = false,
    /** Real Workbench result carried at this transcript position. */
    val completion: LiveWorkCompletion? = null,
)

data class LiveActivity(val id: String, val title: String, val state: String, val items: List<LiveTimelineItem>)
@Serializable
data class LiveGoalProgress(val current: String? = null, val lastSummary: String? = null)
@Serializable
data class LiveGoalItem(val id: String, val title: String, val state: String? = null)
@Serializable
data class LiveGoalBlocker(
    val title: String,
    val reason: String? = null,
    /** `needs_user` means the agent is waiting on a decision, not on itself. */
    val disposition: String? = null,
    val owner: String? = null,
    val kind: String? = null,
)
@Serializable
data class LiveGoalAnchor(
    val objective: String,
    val status: String? = null,
    val progress: LiveGoalProgress = LiveGoalProgress(),
    val workItems: List<LiveGoalItem> = emptyList(),
    val blockers: List<LiveGoalBlocker> = emptyList(),
    val messagesSinceUpdate: Int = 0,
)
