package com.sam.pidash.ui.live

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sam.pidash.data.remote.LiveSubagentWorkflow
import com.sam.pidash.domain.model.LiveTimelineItem
import com.sam.pidash.domain.model.isDetailThinking
import com.sam.pidash.domain.model.isDetailTool
import com.sam.pidash.domain.model.thinkingBadge
import com.sam.pidash.ui.common.FailureGlyph
import com.sam.pidash.ui.common.PulsingDot
import com.sam.pidash.ui.common.StatusDot
import com.sam.pidash.ui.common.SuccessGlyph
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Radii
import com.sam.pidash.ui.theme.Spacing
import com.sam.pidash.ui.theme.Tints
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * The one conversation view: user bubbles, card-less replies and one grey line per tool run.
 *
 * Reading order is the projection's real order (`projectLiveTimeline`), so a message that
 * arrives between two tool calls stays between them instead of being hoisted into a card
 * header. Four shapes only:
 *
 * - a user turn keeps the existing compact bubble,
 * - an assistant turn keeps the existing card-less Markdown body,
 * - a run of tool calls becomes one grey summary line that opens the existing
 *   [StepListSheet] → [StepDetailDialog] drill-down,
 * - the end of the conversation (the agent's own status line, real subagent/workflow work and
 *   the real background card) is one appended item at the current tail of the transcript.
 *
 * Subagent/workflow work used to be pinned above the transcript. In a long conversation that
 * header sits a thousand rows away from where the reader is, which is why real screenshots
 * showed no delegation at all: the work has to end the conversation, next to the main agent's
 * own status line, not start it.
 *
 * Thinking prose is never retained by the protocol, so a thinking-only block collapses to the
 * existing badge. Counts in the summary come from the items themselves; nothing is invented
 * (no duration, exit code or sub-agent body — see docs/session-detail-mock-plan.md §暂不做).
 */
internal sealed interface ConversationRow {
    val id: String

    data class Message(val item: LiveTimelineItem) : ConversationRow {
        override val id: String get() = "conv-message:${item.id}"
        val isUser: Boolean get() = item.role == "user"
    }

    /** Blank assistant text with retained thinking; only the badge survives. */
    data class Thinking(val items: List<LiveTimelineItem>) : ConversationRow {
        override val id: String get() = "conv-thinking:${items.first().id}"
        val count: Int get() = items.sumOf { it.thinkingCount }
    }

    data class Tools(val items: List<LiveTimelineItem>) : ConversationRow {
        override val id: String get() = "conv-tools:${items.first().id}"
        val failed: Int get() = items.count { it.isError || it.status == "error" }
        val running: Int get() = items.count { !it.isError && it.status == "running" }
        val unknown: Int get() = items.count { !it.isError && it.status !in setOf("done", "running", "error") }
        val allDone: Boolean get() = failed == 0 && running == 0 && unknown == 0
        /** First failing step, else the first running one, else the first: what a reader needs. */
        val focus: LiveTimelineItem
            get() = items.firstOrNull { it.isError || it.status == "error" }
                ?: items.firstOrNull { it.status == "running" }
                ?: items.first()
        val digest: String
            get() = toolOperationSummary(focus)
    }
}

/**
 * Pure grouping, so order and counts are testable without Compose.
 *
 * A run of consecutive tool calls is one summary — even a single call, because that is the
 * line a reader taps; a thinking-only run never splits a tool run in two, and neither run is
 * merged across a message, so turns cannot bleed into each other.
 */
internal fun groupConversation(items: List<LiveTimelineItem>): List<ConversationRow> {
    val rows = mutableListOf<ConversationRow>()
    val tools = mutableListOf<LiveTimelineItem>()
    val thoughts = mutableListOf<LiveTimelineItem>()
    fun flush() {
        if (tools.isNotEmpty()) {
            rows += ConversationRow.Tools(tools.toList())
            tools.clear()
        }
        if (thoughts.isNotEmpty()) {
            rows += ConversationRow.Thinking(thoughts.toList())
            thoughts.clear()
        }
    }
    items.forEach { item ->
        when {
            isDetailTool(item) -> {
                if (thoughts.isNotEmpty()) flush()
                tools += item
            }
            isDetailThinking(item) -> {
                if (tools.isNotEmpty()) flush()
                thoughts += item
            }
            // Nothing to draw: a blank assistant row without images, error or thinking would
            // only add an empty line to the conversation.
            item.role == "assistant" && item.text.isBlank() && item.images.isEmpty() &&
                !item.isError && item.thinkingCount == 0 -> Unit
            else -> {
                flush()
                rows += ConversationRow.Message(item)
            }
        }
    }
    flush()
    return rows
}

/** Tag on the timeline list so tests can read it like a reader would. */
internal const val ConversationListTag = "conversation-timeline"

/**
 * Tag on the conversation's work summary line, so the tail order can be read by a test.
 *
 * The work line lives inside the appended tail item (after the transcript, next to the agent's
 * status line), not pinned above it: in a long conversation a header sits a thousand rows away
 * from where the reader is. It carries no key of its own anymore — there is one tail key.
 */
internal const val WorkSummaryRowTag = "work-summary-row"

/**
 * Tag on the summary line's breathing dot, so a test can assert the motion exists without
 * looking at colour: the state is written beside it in words, and this only marks "running".
 */
internal const val WorkSummaryRunningTag = "work-summary-running"

/**
 * Identity of one tool step: its call id, else the projected row id. Nothing that changes while
 * the call is still running (arguments, output, status, omitted flags) takes part.
 */
private fun stepKeyOf(item: LiveTimelineItem): String =
    item.toolCallId?.takeIf { it.isNotBlank() } ?: item.id.ifBlank { "step" }

/**
 * `LazyColumn` keys for the whole conversation: unique, and derived only from stable identities.
 *
 * A tool run is anchored on its first step, so streaming output, a late full record or one more
 * step in the same run keeps the same key — the reader's sheet stays open and the new content is
 * shown. Prepending older history (`takeLast(1000)` backfill) leaves every later row's key
 * untouched, so row state (reply expansion, menus) and the scroll anchor survive instead of
 * being reset by an index prefix.
 *
 * The projection can repeat an id (a merged tool call/result pair, a repeated message id), so a
 * repeated base gets a deterministic `#n` suffix in first-occurrence order — the same rule the
 * step list uses for its own rows.
 */
internal fun conversationRowKeys(rows: List<ConversationRow>): List<String> {
    val seen = HashMap<String, Int>()
    return rows.map { row ->
        val base = when (row) {
            is ConversationRow.Message -> "conv-message:${row.item.id.ifBlank { "message" }}"
            is ConversationRow.Thinking ->
                "conv-thinking:${row.items.firstOrNull()?.id.orEmpty().ifBlank { "thinking" }}"
            is ConversationRow.Tools ->
                "conv-tools:${row.items.firstOrNull()?.let(::stepKeyOf) ?: "tool"}"
        }
        val count = seen[base] ?: 0
        seen[base] = count + 1
        if (count == 0) base else "$base#$count"
    }
}

/** One grey summary line per tool run: real counts, real first step, one door. */
internal fun conversationSummaryDescription(row: ConversationRow.Tools): String = buildList {
    add("查看执行步骤：${row.items.size} 步")
    if (row.digest.isNotBlank()) add(row.digest)
    if (row.failed > 0) add("${row.failed} 失败")
    if (row.running > 0) add("${row.running} 进行中")
    if (row.unknown > 0) add("${row.unknown} 状态未确认")
}.joinToString("，")

/**
 * A conservative, human-readable summary made only from the tool's actual name and arguments.
 *
 * The row is one line on a phone, so it says what the call *did* ("读取 /repo/a.kt") instead of
 * repeating the tool's own name and a JSON fragment. A `description` argument, when the tool
 * sends one, is the tool's own words and wins; otherwise a handful of name/argument pairs are
 * mapped, and anything unrecognized falls back to `name · argument preview`.
 */
internal fun toolOperationSummary(item: LiveTimelineItem): String {
    val parsed = item.toolArgs?.trim()?.takeIf { it.startsWith("{") }?.let {
        runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull()
    }
    fun value(key: String): String? =
        (parsed?.get(key) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
    value("description")?.let { return it }

    val name = item.toolName.orEmpty().lowercase()
    val path = value("path") ?: value("file_path") ?: value("filePath")
    val summary = when {
        name.contains("read") && path != null -> "读取 $path"
        (name.contains("edit") || name.contains("patch")) && path != null -> "修改 $path"
        name.contains("write") && path != null -> "写入 $path"
        name.contains("bash") || name == "shell" ->
            value("command")?.let { "执行 ${it.replace(Regex("\\s+"), " ").trim()}" }
        name.contains("search") || name.contains("grep") || name.contains("find") ->
            value("pattern")?.let { "搜索 $it" }
        else -> null
    }
    return summary ?: buildList {
        item.toolName?.takeIf(String::isNotBlank)?.let(::add)
        toolArgumentPreview(item).takeIf(String::isNotBlank)?.let(::add)
    }.joinToString(" · ").ifBlank { item.toolName?.takeIf(String::isNotBlank) ?: "工具操作" }
}

@Composable
internal fun ConversationTimeline(
    rows: List<ConversationRow>,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(),
    onOpenPath: (String) -> Unit = {},
    onOpenUrl: (String) -> Unit = {},
    onFork: ((String) -> Unit)? = null,
    enabled: Boolean = true,
    onQuote: ((LiveTimelineItem) -> Unit)? = null,
    onAnnotate: ((LiveTimelineItem) -> Unit)? = null,
    onLoadImages: (() -> Unit)? = null,
    /** Compact sync: the step sheet says what is missing and offers the one existing loader. */
    fullDetailLoading: Boolean = false,
    fullDetailError: String? = null,
    onLoadFullDetail: () -> Unit = {},
    /**
     * Real Workbench work of the open session, already reduced by the screen to what may be
     * shown (a snapshot that is not live is passed as stale). Null draws no line at all.
     */
    work: LiveSubagentWorkflow? = null,
    workStale: Boolean = false,
    /**
     * The real end of the conversation — the agent's own status line, the background card and
     * the proof-job entry — appended as one list item after the transcript (see
     * docs/conversation-unified-view-plan.md).
     */
    tail: ConversationTail = ConversationTail(),
    onOpenBackground: () -> Unit = {},
    onOpenProofJobs: () -> Unit = {},
    /**
     * Older-history row in front of the transcript: "load earlier", its spinner or its failure,
     * and the offline/capped/dropped statements. Null or invisible draws no item at all.
     */
    history: ConversationHistoryHeader? = null,
    onLoadOlder: () -> Unit = {},
) {
    // Which tool run has its step list open, by that run's stable identity — never by position
    // and never keyed on the snapshot itself. `remember(rows)` used to compare whole rows, so any
    // streaming output or arriving full record closed the sheet the reader had just opened;
    // anchoring on the run keeps it open (with the new content) and only a run that really
    // disappears closes it.
    var openGroupKey by remember { mutableStateOf<String?>(null) }
    // Keys are pure content-stable identities; remembering them is only a cache, not state.
    val rowKeys = remember(rows) { conversationRowKeys(rows) }
    // The opened run is resolved from its key on every snapshot, so the sheet follows the same
    // run as its content grows (streaming output, late full record, one more step) and shows the
    // new content; a repeated identity keeps its deterministic `#n` ordinal, so a duplicate run
    // that vanishes closes the sheet instead of silently opening its neighbour.
    val openTarget = openGroupKey?.let { key ->
        val index = rowKeys.indexOf(key)
        (rows.getOrNull(index) as? ConversationRow.Tools)?.let { group -> index to group }
    }
    // Only a run that is really gone (compacted away, truncated, turn deleted) closes the sheet;
    // the stale key is cleared so the same identity arriving later does not reopen it by surprise.
    LaunchedEffect(openGroupKey, openTarget == null) {
        if (openGroupKey != null && openTarget == null) openGroupKey = null
    }

    // Only content-stable identities take part, so a cache refresh that adds no row keeps the
    // list (and its scroll anchor) untouched.
    val workSummary = remember(work) { liveWorkSummary(work) }
    val showWorkSummary = work != null && workSummary.hasAny
    // The open sheet is anchored on the snapshot it was opened for, never on the row: streaming
    // work keeps it open and updates it, and it only closes when nothing is left to show.
    var workSummaryOpen by remember { mutableStateOf(false) }
    LaunchedEffect(workSummaryOpen, showWorkSummary) {
        if (workSummaryOpen && !showWorkSummary) workSummaryOpen = false
    }

    // Where the reader was before older history was asked for. Recorded on the tap (while the
    // header is still the first visible item) and applied once the rows really were prepended,
    // so the row being read stays under the thumb instead of the list jumping to the new rows
    // or to the newest message.
    var pendingAnchor by remember { mutableStateOf<ConversationScrollAnchor?>(null) }
    val showHistory = history?.visible == true
    val showTail = (work != null && showWorkSummary) || !tail.isEmpty
    // Non-null exactly when the top item is laid out, so the builder below reads one value.
    val historyHeader = history?.takeIf { it.visible }
    LaunchedEffect(rowKeys, showHistory, showTail) {
        val anchor = pendingAnchor ?: return@LaunchedEffect
        pendingAnchor = null
        val keys = conversationItemKeys(rowKeys, showHistory, showTail)
        val index = restoredConversationIndex(anchor, keys) ?: return@LaunchedEffect
        state.scrollToItem(index, -anchor.offset)
    }

    LazyColumn(
        state = state,
        modifier = modifier.fillMaxWidth().testTag(ConversationListTag),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        if (historyHeader != null) {
            item(key = ConversationHistoryKey) {
                ConversationHistoryHeaderRow(
                    header = historyHeader,
                    onLoadOlder = {
                        pendingAnchor = captureConversationAnchor(state)
                        onLoadOlder()
                    },
                )
            }
        }
        itemsIndexed(rows, key = { index, _ -> rowKeys[index] }) { index, row ->
            when (row) {
                is ConversationRow.Message -> NativeMessageCard(
                    item = row.item,
                    onOpenPath = onOpenPath,
                    onOpenUrl = onOpenUrl,
                    onFork = onFork,
                    enabled = enabled,
                    onQuote = onQuote,
                    onAnnotate = onAnnotate,
                    compactUser = true,
                    compactAssistant = !row.isUser,
                    onLoadImages = onLoadImages,
                )
                is ConversationRow.Thinking -> if (row.count > 0) Text(
                    thinkingBadge(row.count),
                    style = PiType.caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                        .semantics { contentDescription = "思考 ${row.count} 次" },
                )
                is ConversationRow.Tools -> ConversationToolSummary(
                    row = row,
                    onOpen = {
                        openGroupKey = rowKeys[index]
                        // Compact sync omits arguments/outputs; opening the sheet is the moment
                        // the reader needs them, so reuse the screen's one loader.
                        if (row.items.any { it.toolArgsOmitted || it.toolOutputOmitted || it.imagesOmitted }) {
                            onLoadFullDetail()
                        }
                    },
                )
            }
        }
        // The tail of the conversation, in reading order: what the main agent is doing now, the
        // real subagent/workflow work it delegated, then background commands and proof jobs.
        // One item, so the screen's count is `rows.size + (0 or 1)` — see
        // [conversationItemCount].
        if (showTail) {
            item(key = ConversationTailKey) {
                Column(
                    Modifier.fillMaxWidth().padding(top = Spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    tail.statusLine?.let { ConversationStatusLine(it) }
                    if (work != null && showWorkSummary) WorkSummaryRow(
                        summary = workSummary,
                        stale = workStale,
                        onOpen = { workSummaryOpen = true },
                    )
                    tail.background?.let { background ->
                        ConversationBackgroundCard(
                            summary = background,
                            stale = tail.backgroundStale,
                            onOpen = onOpenBackground,
                        )
                    }
                    tail.proofJobs?.let { text ->
                        ConversationWorkRow(
                            text = text,
                            actionLabel = "查看证明任务",
                            tag = ConversationProofJobsTag,
                            onOpen = onOpenProofJobs,
                        )
                    }
                }
            }
        }
    }

    openTarget?.let { (_, group) ->
        StepListSheet(
            steps = group.items,
            onDismiss = { openGroupKey = null },
            loading = fullDetailLoading,
            error = fullDetailError,
            onLoadFullDetail = onLoadFullDetail,
            // Passed through, not wrapped: the same openers the message cards already use, so a
            // step that names `docs/report.html` or an absolute path opens the existing preview.
            onOpenPath = onOpenPath,
            onOpenUrl = onOpenUrl,
        )
    }

    if (workSummaryOpen && work != null) {
        WorkSummarySheet(
            work = work,
            stale = workStale,
            onDismiss = { workSummaryOpen = false },
        )
    }
}

/** Key of the single appended end-of-conversation item (status line, work, background). */
internal const val ConversationTailKey = "conv-tail"

/**
 * Exact number of `LazyColumn` items [ConversationTimeline] will lay out for one snapshot.
 *
 * The subagent/workflow summary lives inside the appended tail item, so it never adds an item
 * of its own: that is what keeps the empty-state guard and the scroll follower in step with the
 * list. A snapshot with work but no other tail row still counts as one item, so a session whose
 * transcript is empty does not show the "no messages" placeholder next to real work.
 */
internal fun conversationItemCount(
    rows: List<ConversationRow>,
    work: LiveSubagentWorkflow?,
    tail: ConversationTail,
    /** The top history item counts too: it is one `LazyColumn` item in front of the rows. */
    history: ConversationHistoryHeader? = null,
): Int {
    val workShown = work != null && liveWorkSummary(work).hasAny
    val tailItems = if (workShown || !tail.isEmpty) 1 else 0
    val historyItems = if (history?.visible == true) 1 else 0
    return historyItems + rows.size + tailItems
}

/**
 * A block of consecutive tool calls as one grey line — the shape Claude Code's phone app uses
 * for "what ran", not a shrunken card. It is a door, never a fold: the steps themselves are
 * too long to inline, so a tap opens [StepListSheet].
 *
 * One line, always: the step count, the operation summary, and a status word only when it is
 * not "done" (the check glyph already says that). The summary keeps the reader's information
 * density instead of wrapping a count block into three rows on a narrow phone.
 */
@Composable
private fun ConversationToolSummary(row: ConversationRow.Tools, onOpen: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val description = remember(row) { conversationSummaryDescription(row) }
    Row(
        Modifier.fillMaxWidth()
            .clip(Radii.chip)
            .background(scheme.surfaceVariant.copy(alpha = Tints.Block))
            .clickable(
                onClickLabel = "查看 ${row.items.size} 个执行步骤",
                role = Role.Button,
                onClick = onOpen,
            )
            .semantics(mergeDescendants = true) { contentDescription = description }
            .heightIn(min = 48.dp)
            .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        when {
            // A failure is a red cross, and the same line says `N 失败` in words: shape and
            // text both carry the state, so colour is never the only signal.
            row.failed > 0 -> FailureGlyph()
            row.running > 0 -> PulsingDot(scheme.primary)
            row.allDone -> SuccessGlyph()
            else -> StatusDot(scheme.onSurfaceVariant, size = 6.dp)
        }
        Text(
            "${row.items.size} 步",
            style = PiType.caption.copy(fontWeight = FontWeight.Medium),
            color = scheme.onSurfaceVariant,
            maxLines = 1,
        )
        Text(
            row.digest,
            style = PiType.monoMicro,
            color = scheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        val status = when {
            row.failed > 0 -> "${row.failed} 失败"
            row.running > 0 -> "${row.running} 运行中"
            else -> null
        }
        if (status != null) Text(
            status,
            style = PiType.micro,
            color = if (row.failed > 0) scheme.error else scheme.primary,
            maxLines = 1,
        )
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = scheme.onSurfaceVariant,
        )
    }
}