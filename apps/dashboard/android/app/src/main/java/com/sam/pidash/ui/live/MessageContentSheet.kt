package com.sam.pidash.ui.live

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sam.pidash.domain.model.LiveTimelineItem
import com.sam.pidash.domain.model.wholeMessageText
import com.sam.pidash.ui.common.CopyTextAction
import com.sam.pidash.ui.common.MetaAction
import com.sam.pidash.ui.markdown.MarkdownBody
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Radii
import com.sam.pidash.ui.theme.Spacing
import com.sam.pidash.ui.theme.Tints

/** Tag on the sheet's scrolling body, so a test can scroll it and read where a long reply ends. */
internal const val MessageContentSheetTag = "message-content-sheet"

/** The one title, used by the sheet header and by its close button's spoken label. */
internal const val MessageContentTitle = "完整回复"

/**
 * The inline door under a clipped reply. The count is the reply's real line count
 * (`transcriptPreview(...).lineCount`), never the number of lines that happen to be visible.
 */
internal fun messageExpandLabel(lineCount: Int): String = "展开全文（$lineCount 行）"

/** The same fact for TalkBack, which cannot see the chevron. */
internal fun messageExpandDescription(lineCount: Int): String = "展开全文，共 $lineCount 行"

/**
 * "展开全文（N 行）" under a clipped reply: the reply's own way into [MessageContentSheet].
 *
 * It sits in the reading column instead of a `MoreVert` menu, so a reader who hits the preview's
 * last line finds the door right there. It stays a flat primary label — no card, no border —
 * because the transcript is the product and only real chrome earns a surface. The whole 48 dp
 * row is the target, and the label wraps instead of being clipped at 200 % font scale.
 */
@Composable
internal fun MessageExpandAction(
    lineCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier
            .heightIn(min = 48.dp)
            .clip(Radii.chip)
            .clickable(onClickLabel = "展开全文", role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = messageExpandDescription(lineCount)
            }
            .wrapContentHeight(Alignment.CenterVertically)
            .padding(end = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xxs),
    ) {
        Text(
            messageExpandLabel(lineCount),
            style = PiType.caption.copy(fontWeight = FontWeight.SemiBold),
            color = scheme.primary,
            maxLines = 2,
        )
        Icon(
            Icons.Filled.KeyboardArrowDown,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = scheme.primary,
        )
    }
}

/**
 * The whole reply in one reading surface: the transcript clips a long answer to
 * `transcriptPreview`, and this sheet is the door to the rest of it.
 *
 * It renders `item.text` unchanged through the same [MarkdownBody] the transcript uses — no
 * summary, no re-truncation, no invented content — so links, paths, code and tables behave
 * exactly as they do in the feed. The sheet is 92 % of the window and only its body scrolls,
 * which keeps the title, the close button and the actions in reach at the end of a long reply.
 *
 * Identity and lifetime are the caller's: the caller keeps it open keyed on the item's stable
 * id, so streaming text grows the body instead of closing the sheet. Copy, quote and annotate
 * reuse the message's existing actions; quote and annotate dismiss first because both hand the
 * reader on to the composer or the annotation dialog above this layer.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun MessageContentSheet(
    item: LiveTimelineItem,
    onDismiss: () -> Unit,
    onOpenPath: (String) -> Unit = {},
    onOpenUrl: (String) -> Unit = {},
    onQuote: ((LiveTimelineItem) -> Unit)? = null,
    onAnnotate: ((LiveTimelineItem) -> Unit)? = null,
    enabled: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val whole = remember(item) { wholeMessageText(item) }
    val lineCount = remember(item.text) { transcriptPreview(item.text, expanded = true).lineCount }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = Radii.sheet,
        containerColor = scheme.surface,
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f)) {
            Row(
                Modifier.fillMaxWidth().padding(start = Spacing.lg, end = Spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    Modifier.weight(1f).padding(vertical = Spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xxs),
                ) {
                    Text(MessageContentTitle, style = PiType.pageTitle)
                    // The count is the real one, so "完整回复" cannot contradict the entry that
                    // opened it ("展开全文（N 行）").
                    Text(
                        "$lineCount 行 · ${item.text.length} 字",
                        style = PiType.caption,
                        color = scheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                    Icon(
                        Icons.Filled.Close,
                        "关闭$MessageContentTitle",
                        Modifier.size(20.dp),
                        tint = scheme.onSurfaceVariant,
                    )
                }
            }
            HorizontalDivider(color = scheme.outline.copy(alpha = Tints.Hairline))

            Column(
                Modifier.fillMaxWidth().weight(1f)
                    .verticalScroll(rememberScrollState())
                    .testTag(MessageContentSheetTag)
                    .padding(horizontal = Spacing.lg, vertical = Spacing.md),
            ) {
                // Verbatim: the whole body, at the same type scale the transcript reads at.
                MarkdownBody(
                    item.text,
                    onOpenPath = onOpenPath,
                    onOpenUrl = onOpenUrl,
                    style = PiType.body.copy(
                        color = if (item.isError) scheme.error else scheme.onSurface,
                    ),
                )
            }
            HorizontalDivider(color = scheme.outline.copy(alpha = Tints.Hairline))

            // Actions live outside the scroll: the end of a long reply must not push them away.
            Row(
                Modifier.fillMaxWidth()
                    .padding(start = Spacing.md, end = Spacing.sm, top = Spacing.xs, bottom = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FlowRow(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    if (item.text.isNotEmpty()) CopyTextAction(item.text, "复制正文")
                    if (whole.isNotEmpty()) CopyTextAction(whole, "复制整条消息")
                    if (onQuote != null && item.text.isNotBlank()) {
                        MetaAction("引用", { onDismiss(); onQuote(item) }, enabled)
                    }
                    if (onAnnotate != null && item.text.isNotBlank()) {
                        MetaAction("批注", { onDismiss(); onAnnotate(item) }, enabled)
                    }
                }
                MetaAction("关闭", onDismiss, tint = scheme.onSurfaceVariant)
            }
        }
    }
}