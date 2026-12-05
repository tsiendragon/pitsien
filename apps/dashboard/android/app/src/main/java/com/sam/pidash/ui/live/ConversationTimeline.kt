package com.sam.pidash.ui.live

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.filled.Check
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
import com.sam.pidash.domain.model.LiveTimelineItem
import com.sam.pidash.domain.model.isDetailThinking
import com.sam.pidash.domain.model.isDetailTool
import com.sam.pidash.domain.model.thinkingBadge
import com.sam.pidash.ui.common.PulsingDot
import com.sam.pidash.ui.common.StatusDot
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Radii
import com.sam.pidash.ui.theme.Spacing
import com.sam.pidash.ui.theme.Tints

/**
 * The default "活动" view as one continuous conversation instead of turn cards.
 *
 * Reading order is the projection's real order (`projectLiveTimeline`), so a message that
 * arrives between two tool calls stays between them instead of being hoisted into a card
 * header. Three shapes only:
 *
 * - a user turn keeps the existing compact bubble,
 * - an assistant turn keeps the existing card-less Markdown body,
 * - a run of tool calls becomes one grey summary line that opens the existing
 *   [StepListSheet] → [StepDetailDialog] drill-down.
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
            get() = listOfNotNull(
                focus.toolName?.takeIf { it.isNotBlank() },
                toolArgumentPreview(focus).takeIf { it.isNotBlank() },
            ).joinToString(" · ")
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
    if (row.failed > 0) add("${row.failed} 失败")
    if (row.running > 0) add("${row.running} 进行中")
    if (row.unknown > 0) add("${row.unknown} 状态未确认")
    if (row.digest.isNotBlank()) add(row.digest)
}.joinToString("，")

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

    LazyColumn(
        state = state,
        modifier = modifier.fillMaxWidth().testTag(ConversationListTag),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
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
    }

    openTarget?.let { (_, group) ->
        StepListSheet(
            steps = group.items,
            onDismiss = { openGroupKey = null },
            loading = fullDetailLoading,
            error = fullDetailError,
            onLoadFullDetail = onLoadFullDetail,
        )
    }
}

/**
 * A block of consecutive tool calls as one grey line — the shape Claude Code's phone app uses
 * for "what ran", not a shrunken card. It is a door, never a fold: the steps themselves are
 * too long to inline, so a tap opens [StepListSheet].
 */
@OptIn(ExperimentalLayoutApi::class)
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
            row.failed > 0 -> StatusDot(scheme.error, size = 6.dp)
            row.running > 0 -> PulsingDot(scheme.primary)
            row.allDone -> Icon(
                Icons.Filled.Check,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = scheme.primary,
            )
            else -> StatusDot(scheme.onSurfaceVariant, size = 6.dp)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            // Counts first and written out, so a folded run still says what happened even
            // without colour, and long state text wraps instead of squeezing the digest.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(
                    "${row.items.size} 步",
                    style = PiType.footnote.copy(fontWeight = FontWeight.SemiBold),
                    color = scheme.onSurface,
                )
                if (row.failed > 0) Text(
                    "${row.failed} 失败",
                    style = PiType.micro.copy(fontWeight = FontWeight.SemiBold),
                    color = scheme.error,
                )
                if (row.running > 0) Text(
                    "${row.running} 进行中",
                    style = PiType.micro.copy(fontWeight = FontWeight.SemiBold),
                    color = scheme.primary,
                )
                if (row.unknown > 0) Text(
                    "${row.unknown} 状态未确认",
                    style = PiType.micro,
                    color = scheme.onSurfaceVariant,
                )
            }
            if (row.digest.isNotBlank()) Text(
                row.digest,
                style = PiType.monoMicro,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = scheme.onSurfaceVariant,
        )
    }
}