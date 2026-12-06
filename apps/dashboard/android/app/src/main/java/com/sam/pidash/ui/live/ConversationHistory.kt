package com.sam.pidash.ui.live

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sam.pidash.data.repo.LiveHistoryState
import com.sam.pidash.ui.common.FailureGlyph
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Radii
import com.sam.pidash.ui.theme.Spacing
import com.sam.pidash.ui.theme.Tints

/** Key of the top history item: one item in front of the conversation rows. */
internal const val ConversationHistoryKey = "conv-history"

/** Tag on that item, so a test reads the same row a reader sees. */
internal const val ConversationHistoryHeaderTag = "conversation-history-header"

internal const val HistoryLoadLabel = "加载更早消息"
internal const val HistoryLoadingLabel = "正在加载更早消息…"
internal const val HistoryOfflineLabel = "联网后加载更早内容"
internal const val HistoryRetryLabel = "重试"

/** The local in-memory ceiling was reached: say so instead of pretending the start is reached. */
internal const val HistoryCappedNote = "已达到本机保留上限，更早的消息不会继续加载"

/** A resync could not anchor the loaded rows: the transcript is no longer continuous. */
internal const val HistoryDroppedNote = "重新同步后，本机已加载的更早消息丢失，历史不连续"

/**
 * What the top of the transcript says about older history.
 *
 * Only real state earns a row. "No more pages" draws nothing — the absence of the row is the
 * statement that the retained start has been reached, so there is no "已经加载全部" claim to
 * make. Offline is not a failure: the cache is readable, but older rows need the server.
 */
internal data class ConversationHistoryHeader(
    /** The server still retains rows older than the earliest loaded one. */
    val hasMore: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
    val capped: Boolean = false,
    val dropped: Boolean = false,
    /** This transcript is the local cache; the server cannot be asked right now. */
    val offline: Boolean = false,
) {
    val notes: List<String>
        get() = buildList {
            if (capped) add(HistoryCappedNote)
            if (dropped) add(HistoryDroppedNote)
        }

    /** Headline of the row; null when the notes below it are the only thing to say. */
    val title: String?
        get() = when {
            loading -> HistoryLoadingLabel
            error != null -> error
            hasMore && offline -> HistoryOfflineLabel
            hasMore && !capped -> HistoryLoadLabel
            else -> null
        }

    /** Only a row that can actually say something is laid out; no placeholder otherwise. */
    val visible: Boolean get() = title != null || notes.isNotEmpty()

    /** A tap fetches another page, or retries the page that failed. */
    val canLoad: Boolean get() = !loading && !capped && (error != null || (hasMore && !offline))
}

/**
 * The one place the repository's paging state becomes what the top of the list says.
 *
 * `offline` is the cached-snapshot case: the reader can read what was saved, and the row says
 * what a connection will add. `retained` is the snapshot's own truncation flag, so a cached
 * transcript that was never complete still says older content exists.
 */
internal fun conversationHistoryHeader(
    state: LiveHistoryState?,
    offline: Boolean,
    retained: Boolean,
): ConversationHistoryHeader {
    val more = state?.hasMore == true || retained
    return ConversationHistoryHeader(
        hasMore = more,
        // Offline reads a saved page set; a spinner or a retry here would promise a request
        // that cannot be made.
        loading = !offline && state?.loading == true,
        error = if (offline) null else state?.error,
        capped = state?.capped == true,
        dropped = state?.dropped == true,
        offline = offline,
    )
}

/**
 * Where the reader was, recorded before older history is prepended.
 *
 * The history header is a list item of its own at index 0, so while the reader taps it the first
 * visible item is that header, not a conversation row. `LazyColumn` anchors on the header and a
 * prepended page then pushes the row being read a whole page down. Recording the first visible
 * conversation row instead lets the prepend put the reader back on exactly that row.
 */
internal data class ConversationScrollAnchor(
    val key: String,
    /** Absolute list index of the row when it was recorded (the header occupies index 0). */
    val index: Int,
    /** Pixels between the viewport top and the row's top; restored as it was. */
    val offset: Int,
)

/** First visible conversation row of the current layout, or null when only header/tail shows. */
internal fun captureConversationAnchor(state: LazyListState): ConversationScrollAnchor? {
    val item = state.layoutInfo.visibleItemsInfo.firstOrNull {
        it.key != ConversationHistoryKey && it.key != ConversationTailKey
    } ?: return null
    val key = item.key as? String ?: return null
    return ConversationScrollAnchor(key, item.index, item.offset)
}

/** Keys of every item the timeline lays out, in order: header, conversation rows, tail. */
internal fun conversationItemKeys(
    rowKeys: List<String>,
    historyVisible: Boolean,
    tailVisible: Boolean,
): List<String> = buildList {
    if (historyVisible) add(ConversationHistoryKey)
    addAll(rowKeys)
    if (tailVisible) add(ConversationTailKey)
}

/** Index the recorded row moved to, or null when it did not move forward (nothing prepended). */
internal fun restoredConversationIndex(anchor: ConversationScrollAnchor, keys: List<String>): Int? {
    val index = keys.indexOf(anchor.key)
    if (index < 0 || index <= anchor.index) return null
    return index
}

/** True when the top of the list is the history item: the reader is at the oldest loaded row. */
internal fun isHistoryPrepend(firstKey: Any?): Boolean = firstKey == ConversationHistoryKey

/**
 * The top item: one row for "load earlier", its spinner, its failure with a retry, or the
 * offline/capped/dropped statement. It is never a fold and never a claim it cannot back.
 */
@Composable
internal fun ConversationHistoryHeaderRow(
    header: ConversationHistoryHeader,
    onLoadOlder: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val notes = header.notes
    val title = header.title
    val primary = title ?: notes.firstOrNull() ?: return
    val extras = if (title == null) notes.drop(1) else notes
    val description = buildString {
        append(primary)
        extras.forEach { append("，").append(it) }
    }
    Column(
        modifier = modifier.fillMaxWidth()
            .testTag(ConversationHistoryHeaderTag)
            .clip(Radii.chip)
            .then(
                if (header.canLoad) {
                    Modifier.clickable(role = Role.Button, onClickLabel = HistoryLoadLabel, onClick = onLoadOlder)
                } else Modifier
            )
            .semantics(mergeDescendants = true) { contentDescription = description }
            .heightIn(min = 48.dp)
            .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
        verticalArrangement = Arrangement.spacedBy(Spacing.xxs),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            when {
                header.loading -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                header.error != null -> FailureGlyph()
                header.hasMore && !header.offline -> Icon(
                    Icons.Filled.KeyboardArrowUp,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = scheme.onSurfaceVariant,
                )
                else -> Icon(
                    Icons.Filled.KeyboardArrowUp,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = scheme.onSurfaceVariant.copy(alpha = Tints.Border),
                )
            }
            Text(
                primary,
                modifier = Modifier.weight(1f),
                style = if (title == null) PiType.micro else PiType.footnote.copy(fontWeight = FontWeight.Medium),
                color = if (header.error != null) scheme.error else scheme.onSurfaceVariant,
                maxLines = 2,
            )
            if (header.error != null && header.canLoad) TextButton(onClick = onLoadOlder) {
                Text(HistoryRetryLabel)
            }
        }
        extras.forEach { note ->
            Text(
                note,
                modifier = Modifier.padding(start = 24.dp),
                style = PiType.micro,
                color = scheme.onSurfaceVariant,
                maxLines = 3,
            )
        }
    }
}