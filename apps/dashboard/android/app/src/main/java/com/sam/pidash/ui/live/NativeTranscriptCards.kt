package com.sam.pidash.ui.live

import androidx.compose.foundation.Image
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import com.sam.pidash.domain.model.wholeMessageText
import com.sam.pidash.domain.model.LiveTimelineItem
import com.sam.pidash.domain.model.TranscriptRow
import com.sam.pidash.domain.model.thinkingLabel
import com.sam.pidash.ui.common.CopyTextAction
import com.sam.pidash.ui.common.rememberCopyText
import com.sam.pidash.ui.common.InsetSeparator
import com.sam.pidash.ui.common.rememberAttachmentBitmap
import com.sam.pidash.ui.common.ImageViewerDialog
import com.sam.pidash.ui.common.Collapsible
import com.sam.pidash.ui.common.MetaAction
import com.sam.pidash.ui.common.StatusDot
import com.sam.pidash.ui.common.PulsingDot
import com.sam.pidash.ui.common.FileKindChip
import com.sam.pidash.ui.common.ToolKindIcon
import com.sam.pidash.ui.common.fileChipLabel
import com.sam.pidash.ui.common.fileKind
import com.sam.pidash.ui.common.fileKindColor
import com.sam.pidash.ui.common.toolKind
import com.sam.pidash.ui.common.toolPathArgument
import com.sam.pidash.ui.markdown.MarkdownBody
import com.sam.pidash.ui.markdown.TappableText
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.codeTextStyle
import com.sam.pidash.ui.theme.Tints
import com.sam.pidash.ui.theme.Radii
import com.sam.pidash.ui.theme.Spacing
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Native transcript cards.
 *
 * Visual rules: the transcript is the product, so it gets the reading type scale and
 * the only accent in the screen; chrome (step rows, metadata actions) stays at 11 sp
 * so a long session never turns into one grey block. Presentation still matches the
 * WebUI — one line per tool call, output collapsed, 12-line reply clipping. A clipped
 * reply carries its own "展开全文（N 行）" door into [MessageContentSheet]; the MoreVert
 * menu keeps the same destination instead of being the only one.
 */

private const val DETAIL_CHARS = 120

/** Tag on a compact user bubble: the surface whose height must come from its own text. */
internal const val MessageBubbleTag = "message-bubble"

/** Tag on a compact reply's reading column, so a test can check that prose gets the full width. */
internal const val MessageBodyTag = "message-body"

/** The ⋮ touch target: pointer input is clipped to its box, so the whole box is 48 dp. */
private val MessageMenuTarget = 48.dp

private val isToolItem = { item: LiveTimelineItem ->
    item.role == "tool" || item.role == "toolResult" || item.toolCallId != null
}

/** `cd /repo && npm test` — one readable line instead of raw JSON. */
internal fun toolArgumentPreview(item: LiveTimelineItem): String {
    val raw = item.toolArgs?.trim().orEmpty()
    val parsed = raw.takeIf { it.startsWith("{") }?.let {
        runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull()
    }
    val primary = listOf("command", "path", "file_path", "filePath", "pattern", "url", "prompt", "description")
        .firstNotNullOfOrNull { key -> (parsed?.get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } }
    if (item.toolArgsOmitted) return "参数按需加载"
    val text = primary ?: parsed?.entries?.joinToString(" ") { (key, value) ->
        val shown: String = (value as? JsonPrimitive)?.contentOrNull ?: value.toString()
        "$key=$shown"
    } ?: raw
    return text.replace('\n', ' ').trim().let { if (it.length > DETAIL_CHARS) it.take(DETAIL_CHARS) + "…" else it }
}

private fun toolOutput(item: LiveTimelineItem): String =
    if (item.toolOutputOmitted) "输出按需加载；点顶部「加载完整记录」"
    else item.text.trim().takeIf { it.isNotEmpty() && it != "已完成" && it != "执行中…" }.orEmpty()

private fun isRunCode(item: LiveTimelineItem) =
    item.toolName?.lowercase()?.let { "run" in it && "code" in it } == true

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NativeStepCard(
    item: LiveTimelineItem,
    onOpenPath: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    showArguments: Boolean = false,
    precedingThinking: List<LiveTimelineItem> = emptyList(),
    onLoadImages: (() -> Unit)? = null,
    /**
     * Activity view passes this to keep the card compact: a tap opens the full
     * command/output in a dialog instead of expanding an unbounded inline block.
     * The full-record page leaves it null and keeps its existing inline expansion.
     */
    onOpenDetail: ((LiveTimelineItem) -> Unit)? = null,
) {
    var open by remember(item.id) { mutableStateOf(false) }
    val detailMode = onOpenDetail != null
    val scheme = MaterialTheme.colorScheme
    val name = if (isRunCode(item)) "Run Code" else item.toolName ?: "工具"
    val detail = toolArgumentPreview(item)
    val output = toolOutput(item)
    val diff = remember(item.toolName, output) {
        if (isDiffToolName(item.toolName)) parseUnifiedDiff(output).takeIf { diffStats(it).hasChanges }
        else null
    }
    val arguments = item.toolArgs?.takeIf { showArguments && it.isNotBlank() }?.let {
        if (it.length > 65_536) it.take(65_536) + "\n（展示已截断；可复制原文，或在 WebUI 查看）" else it
    }
    val thinkingCount = precedingThinking.sumOf { it.thinkingCount } + item.thinkingCount
    val hasCopyableArgs = !item.toolArgs.isNullOrBlank()
    val kind = toolKind(item.toolName)
    val pathArgument = toolPathArgument(item.toolArgs)
    val pathKind = fileKind(pathArgument)
    val pathLabel = fileChipLabel(pathArgument)
    val expandable = detailMode || output.isNotEmpty() || hasCopyableArgs || (showArguments && item.images.isNotEmpty())
    val active = item.isError || item.status == "error" || item.status == "running"
    Column(Modifier.fillMaxWidth().animateContentSize()) {
        Row(
            Modifier.fillMaxWidth()
                .then(if (expandable) Modifier.clickable {
                    if (detailMode) onOpenDetail?.invoke(item) else open = !open
                } else Modifier)
                .then(if (detailMode || (showArguments && expandable)) Modifier.heightIn(min = 48.dp) else Modifier)
                .then(if (detailMode) Modifier else Modifier.padding(vertical = 3.dp)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (active) {
                if (item.isError || item.status == "error") StatusDot(scheme.error)
                else PulsingDot(scheme.primary, size = 5.dp)
                Spacer(Modifier.size(6.dp))
            }
            if (kind != null) {
                ToolKindIcon(
                    kind = kind,
                    tint = if (item.isError || item.status == "error") scheme.error else scheme.onSurfaceVariant,
                )
                Spacer(Modifier.size(Spacing.xs))
            }
            Text(
                name,
                style = PiType.monoMicro,
                color = if (item.isError || item.status == "error") scheme.error else scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (showArguments) Modifier.widthIn(max = 96.dp) else Modifier,
            )
            if (pathKind != null && pathLabel != null) {
                Spacer(Modifier.size(Spacing.xs))
                FileKindChip(pathKind)
                Spacer(Modifier.size(3.dp))
                Text(
                    pathLabel,
                    style = PiType.micro,
                    color = fileKindColor(pathKind),
                    maxLines = 1,
                )
            }
            if (detail.isNotEmpty()) {
                Spacer(Modifier.size(Spacing.sm))
                Text(
                    detail,
                    style = PiType.monoMicro,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            } else Spacer(Modifier.weight(1f))
            val statusLabel = when {
                item.isError || item.status == "error" -> "失败"
                item.status == "running" -> "进行中"
                item.status != "done" -> "未确认"
                else -> null
            }
            if (showArguments && statusLabel != null) {
                Text(
                    statusLabel,
                    style = PiType.caption,
                    color = if (item.isError || item.status == "error") scheme.error else scheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.padding(start = Spacing.xs),
                )
            }
            if (thinkingCount > 0) ThinkingLabel(
                count = thinkingCount,
                modifier = Modifier.padding(start = Spacing.sm),
            )
            if (expandable) Icon(
                imageVector = if (detailMode) Icons.AutoMirrored.Filled.KeyboardArrowRight
                    else if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = if (detailMode) "查看步骤详情"
                    else if (showArguments || hasCopyableArgs) { if (open) "收起记录" else "展开记录" }
                    else { if (open) "收起输出" else "展开输出" },
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.padding(start = Spacing.xs).size(16.dp),
            )
        }
        Collapsible(visible = !detailMode && open && expandable) {
            SelectionContainer {
                Column(
                    Modifier.fillMaxWidth()
                        .padding(top = Spacing.xs, bottom = Spacing.sm)
                        .background(scheme.surfaceVariant.copy(alpha = Tints.Tint), Radii.chip)
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(Spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        CopyTextAction(wholeMessageText(item), "复制整条")
                        if (hasCopyableArgs && !item.toolArgsOmitted) CopyTextAction(item.toolArgs.orEmpty(), "复制参数")
                        if (output.isNotEmpty() && !item.toolOutputOmitted) CopyTextAction(item.text, "复制输出")
                    }
                    if (arguments != null) {
                        Text("参数", style = PiType.caption, color = scheme.onSurfaceVariant)
                        Text(arguments, style = codeTextStyle(PiType.mono), color = scheme.onSurface)
                    }
                    if (output.isNotEmpty()) {
                        if (arguments != null) Text("输出", style = PiType.caption, color = scheme.onSurfaceVariant)
                        if (diff != null) DiffView(diff)
                        else MarkdownBody(output, onOpenPath = onOpenPath, onOpenUrl = onOpenUrl, style = codeTextStyle(PiType.mono))
                    }
                    if (showArguments) TimelineImages(item, onLoadImages)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NativeMessageCard(
    item: LiveTimelineItem,
    onOpenPath: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onFork: ((String) -> Unit)? = null,
    enabled: Boolean = true,
    onQuote: ((LiveTimelineItem) -> Unit)? = null,
    onAnnotate: ((LiveTimelineItem) -> Unit)? = null,
    compactUser: Boolean = false,
    compactAssistant: Boolean = false,
    expandedByDefault: Boolean = false,
    onLoadImages: (() -> Unit)? = null,
) {
    val copy = rememberCopyText()
    val whole = remember(item) { wholeMessageText(item) }
    var expanded by remember(item.id) { mutableStateOf(expandedByDefault) }
    val scheme = MaterialTheme.colorScheme
    val preview = remember(item.text, expanded) { transcriptPreview(item.text, expanded) }
    val long = preview.long
    val visible = preview.visible
    // A block that was withheld is named instead of silently vanishing: a table or a fence is
    // either whole in the preview or not there, and the reader is told which one it is.
    val omission = remember(preview) { transcriptPreviewOmission(preview.omitted) }
    val user = item.role == "user"

    if (user && compactUser) {
        val canFork = item.forkable && !item.entryId.isNullOrBlank() && onFork != null
        val hasActions = whole.isNotEmpty() || long || canFork
        var menuOpen by remember(item.id) { mutableStateOf(false) }
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            MessageWithMenu(
                // The surface is on the text, not on the row: the row stays 48 dp tall for the
                // target, but the bubble is only as tall as the words inside it. Painting the
                // background here used to turn the target's extra height into a blank strip
                // under every one-line message.
                modifier = Modifier.widthIn(max = minOf(560.dp, maxWidth * 0.9f)),
                hasMenu = hasActions,
                // A bubble wraps its own text; the row is only as wide as the words need.
                fillBody = false,
                // Your own words are a surface: the bubble is exactly as tall as its text and the
                // 48 dp target only adds height to the row, never a blank line under the words.
                menuAlignment = Alignment.CenterVertically,
                menu = {
                    MessageMenuButton(
                        contentDescription = if (long && !expanded) "用户消息操作，可展开全文" else "用户消息操作",
                        tint = scheme.onPrimaryContainer,
                        menuOpen = menuOpen,
                        onOpen = { menuOpen = true },
                        onDismiss = { menuOpen = false },
                    ) {
                        if (whole.isNotEmpty()) DropdownMenuItem(text = { Text("复制整条消息") },
                            onClick = { menuOpen = false; copy(whole) })
                        if (item.text.isNotBlank()) DropdownMenuItem(
                            text = { Text("复制文字") },
                            onClick = { menuOpen = false; copy(item.text) },
                        )
                        if (long) DropdownMenuItem(
                            text = { Text(if (expanded) "收起" else "展开全部（${preview.lineCount} 行）") },
                            onClick = { menuOpen = false; expanded = !expanded },
                        )
                        if (onQuote != null && item.text.isNotBlank()) DropdownMenuItem(
                            text = { Text("引用") }, enabled = enabled,
                            onClick = { menuOpen = false; onQuote(item) },
                        )
                        if (onAnnotate != null && item.text.isNotBlank()) DropdownMenuItem(
                            text = { Text("批注") }, enabled = enabled,
                            onClick = { menuOpen = false; onAnnotate(item) },
                        )
                        if (canFork) DropdownMenuItem(
                            text = { Text("分叉") }, enabled = enabled,
                            onClick = { menuOpen = false; onFork?.invoke(item.entryId.orEmpty()) },
                        )
                    }
                },
            ) {
                Column(
                    Modifier.testTag(MessageBubbleTag)
                        .testTag(MessageBodyTag)
                        .background(scheme.primaryContainer, Radii.bubble)
                        .padding(start = Spacing.md, end = if (hasActions) Spacing.xs else Spacing.md)
                        .padding(vertical = 7.dp),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    TimelineImages(item, onLoadImages)
                    if (item.text.isNotBlank()) SelectionContainer {
                        // No trailing "…": the preview ends on a block boundary, and an ellipsis
                        // after a fence would read as part of the code.
                        TappableText(
                            visible,
                            style = PiType.userMessage,
                            color = scheme.onPrimaryContainer,
                            onOpenPath = onOpenPath,
                            onOpenUrl = onOpenUrl,
                            tokenLinkColor = null,
                            tokenPathColor = null,
                        )
                    }
                }
            }
        }
        return
    }
    if (user) {
        // iOS Messages shape: your own words are the only filled surface in the screen.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Column(
                Modifier.widthIn(max = 560.dp)
                    .background(
                        scheme.primary,
                        RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomEnd = 18.dp, bottomStart = 18.dp),
                    )
                    .padding(horizontal = Spacing.md, vertical = 9.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                TimelineImages(item, onLoadImages)
                if (item.text.isNotBlank()) SelectionContainer {
                    TappableText(
                        visible,
                        style = PiType.userMessage,
                        color = scheme.onPrimary,
                        onOpenPath = onOpenPath,
                        onOpenUrl = onOpenUrl,
                        tokenLinkColor = null,
                        tokenPathColor = null,
                    )
                }
                if (long) MetaAction(
                    if (expanded) "收起" else "展开全部（${preview.lineCount} 行）",
                    { expanded = !expanded },
                    tint = scheme.onPrimary,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    val tint = scheme.onPrimary
                    if (whole.isNotEmpty()) CopyTextAction(whole, "复制整条消息", tint)
                    if (item.text.isNotBlank()) CopyTextAction(item.text, "复制文字", tint)
                    if (onQuote != null && item.text.isNotBlank()) MetaAction("引用", { onQuote(item) }, enabled, tint)
                    if (onAnnotate != null && item.text.isNotBlank()) MetaAction("批注", { onAnnotate(item) }, enabled, tint)
                    if (item.forkable && !item.entryId.isNullOrBlank() && onFork != null) {
                        MetaAction("分叉", { onFork(item.entryId) }, enabled, tint)
                    }
                }
            }
        }
        return
    }

    if (compactAssistant) {
        val hasThinking = item.thinkingCount > 0
        val hasContent = item.text.isNotBlank() || item.images.isNotEmpty() || item.isError
        var menuOpen by remember(item.id) { mutableStateOf(false) }
        // Which message has its full-text sheet open, by that message's stable id — never by
        // position and never keyed on the snapshot. Streaming text grows the open sheet instead
        // of closing it, and a message that really disappears closes it (§ below).
        var sheetItemId by remember { mutableStateOf<String?>(null) }
        val sheetItem = item.takeIf { it.id == sheetItemId }
        LaunchedEffect(sheetItemId, sheetItem == null) {
            if (sheetItemId != null && sheetItem == null) sheetItemId = null
        }
        Column(Modifier.fillMaxWidth().animateContentSize()) {
            if (hasContent) {
                val hasMenu = long || whole.isNotEmpty()
                AssistantReplyWithMenu(
                    modifier = Modifier.fillMaxWidth(),
                    hasMenu = hasMenu,
                    body = {
                        Column(
                            Modifier.fillMaxWidth().testTag(MessageBodyTag),
                            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                        ) {
                            TimelineImages(item, onLoadImages)
                            if (item.text.isNotBlank()) MarkdownBody(
                                // Clipped on block boundaries: a table or a fence is either whole or
                                // absent. No trailing "…": the door below is the way to the rest, so
                                // the ellipsis is neither the only signal nor something to hit.
                                visible,
                                onOpenPath = onOpenPath,
                                onOpenUrl = onOpenUrl,
                                style = PiType.body.copy(color = if (item.isError) scheme.error else scheme.onSurface),
                            )
                            if (omission != null) OmittedBlockNotice(omission) { sheetItemId = item.id }
                            // Outside the MoreVert menu and under the clipped body: a long reply
                            // always says in words how to read all of it.
                            else if (long && !expanded) MessageExpandAction(
                                lineCount = preview.lineCount,
                                onClick = { sheetItemId = item.id },
                            )
                            if (item.isError && item.text.isBlank()) Text("出错了", style = PiType.meta, color = scheme.error)
                        }
                    },
                    menu = {
                        MessageMenuButton(
                            // One stable label: the menu holds "复制整条消息" and the expand door,
                            // so TalkBack needs the same name whether or not this reply is clipped.
                            // A changing label also breaks exact-match lookups.
                            contentDescription = "回复操作",
                            tint = scheme.onSurfaceVariant,
                            menuOpen = menuOpen,
                            onOpen = { menuOpen = true },
                            onDismiss = { menuOpen = false },
                        ) {
                            if (whole.isNotEmpty()) DropdownMenuItem(text = { Text("复制整条消息") },
                                onClick = { menuOpen = false; copy(whole) })
                            if (item.text.isNotBlank()) DropdownMenuItem(
                                text = { Text("复制正文") }, onClick = { menuOpen = false; copy(item.text) },
                            )
                            // Same destination as the inline door; the menu is no longer the
                            // only way out of a clipped reply.
                            if (long) DropdownMenuItem(
                                text = { Text("查看全文（${preview.lineCount} 行）") },
                                onClick = { menuOpen = false; sheetItemId = item.id },
                            )
                            if (onQuote != null && item.text.isNotBlank()) DropdownMenuItem(
                                text = { Text("引用") }, enabled = enabled,
                                onClick = { menuOpen = false; onQuote(item) },
                            )
                            if (onAnnotate != null && item.text.isNotBlank()) DropdownMenuItem(
                                text = { Text("批注") }, enabled = enabled,
                                onClick = { menuOpen = false; onAnnotate(item) },
                            )
                        }
                    },
                )
            } else if (hasThinking) {
                ThinkingLabel(item.thinkingCount)
            }
        }
        if (sheetItem != null) MessageContentSheet(
            item = sheetItem,
            onDismiss = { sheetItemId = null },
            onOpenPath = onOpenPath,
            onOpenUrl = onOpenUrl,
            onQuote = onQuote,
            onAnnotate = onAnnotate,
            enabled = enabled,
        )
        return
    }

    Column(Modifier.fillMaxWidth().animateContentSize(), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        TimelineImages(item, onLoadImages)
        if (item.text.isNotBlank()) {
            MarkdownBody(
                visible,
                onOpenPath = onOpenPath,
                onOpenUrl = onOpenUrl,
                style = PiType.body.copy(color = if (item.isError) scheme.error else scheme.onSurface),
            )
            if (omission != null) OmittedBlockNotice(omission) { expanded = true }
            else if (long) MetaAction(if (expanded) "收起" else "展开全部（${preview.lineCount} 行）", { expanded = !expanded })
        }
        if (item.isError && item.text.isBlank()) Text("出错了", style = PiType.meta, color = scheme.error)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            if (whole.isNotEmpty()) CopyTextAction(whole, "复制整条消息")
            if (item.text.isNotBlank()) {
                CopyTextAction(item.text, "复制正文")
                if (onQuote != null) MetaAction("引用", { onQuote(item) }, enabled)
                if (onAnnotate != null) MetaAction("批注", { onAnnotate(item) }, enabled)
            }
        }
    }
}

/**
 * A message next to its ⋮, sharing one row without letting the icon own the prose width.
 *
 * Two things are deliberately decoupled:
 * * width — the icon owns a full 48 dp column, because Compose clips pointer input to the child's
 *   own bounds: an icon that overflows its column only looks bigger, its overflow is not tappable
 *   (measured while developing this). The compact user bubble keeps the rest of the row;
 * * height — a filled bubble paints its own surface and is exactly as tall as its text; the row is
 *   48 dp tall for the target and the bubble is centred in it, so the extra height becomes the
 *   gap between messages instead of a blank strip under a one-line message. Prose has no surface,
 *   so its content starts at the top of that row. Compact assistant replies use
 *   [AssistantReplyWithMenu] instead, preserving the prose width without reserving another row.
 */
@Composable
private fun MessageWithMenu(
    modifier: Modifier,
    hasMenu: Boolean,
    fillBody: Boolean,
    menuAlignment: Alignment.Vertical,
    menu: @Composable () -> Unit,
    body: @Composable () -> Unit,
) {
    Row(modifier, verticalAlignment = menuAlignment) {
        Box(Modifier.weight(1f, fill = fillBody)) { body() }
        if (hasMenu) Box(Modifier.size(MessageMenuTarget), contentAlignment = Alignment.Center) { menu() }
    }
}

/**
 * Full-width assistant prose with its 48 dp menu target floating at the lower-right corner.
 *
 * The target sits inside the body bounds, so the body keeps its reading width and the message
 * does not grow a row. A reply shorter than one touch target is centred in the 48 dp target.
 */
@Composable
private fun AssistantReplyWithMenu(
    modifier: Modifier,
    hasMenu: Boolean,
    body: @Composable () -> Unit,
    menu: @Composable () -> Unit,
) {
    Layout(
        modifier = modifier,
        content = {
            body()
            if (hasMenu) Box(Modifier.size(MessageMenuTarget), contentAlignment = Alignment.Center) { menu() }
        },
    ) { measurables, constraints ->
        val bodyPlaceable = measurables[0].measure(constraints.copy(minWidth = 0, minHeight = 0))
        val menuPlaceable = if (hasMenu) {
            measurables[1].measure(
                Constraints.fixed(MessageMenuTarget.roundToPx(), MessageMenuTarget.roundToPx()),
            )
        } else null
        val width = constraints.constrainWidth(maxOf(bodyPlaceable.width, menuPlaceable?.width ?: 0))
        if (menuPlaceable == null) return@Layout layout(width, bodyPlaceable.height) {
            bodyPlaceable.placeRelative(0, 0)
        }
        val target = menuPlaceable.height
        val shift = ((target - bodyPlaceable.height) / 2).coerceAtLeast(0)
        val height = constraints.constrainHeight(maxOf(bodyPlaceable.height + shift, target))
        val menuTop = height - target
        layout(width, height) {
            bodyPlaceable.placeRelative(0, shift)
            menuPlaceable.placeRelative(width - menuPlaceable.width, menuTop)
        }
    }
}

/**
 * The ⋮ itself: a 20 dp glyph inside the full 48 dp target, and the menu it opens.
 *
 * Nothing here positions the target — its caller does. The glyph is 20 dp inside a 48 dp
 * target, which is what keeps the whole target tappable.
 */
@Composable
private fun MessageMenuButton(
    contentDescription: String,
    tint: Color,
    menuOpen: Boolean,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    menu: @Composable () -> Unit,
) {
    Box {
        IconButton(onClick = onOpen, modifier = Modifier.size(MessageMenuTarget)) {
            Icon(Icons.Filled.MoreVert, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(20.dp))
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = onDismiss) { menu() }
    }
}

/**
 * "表格较长，展开全文查看" — the stand-in for a table or fence the preview dropped whole.
 *
 * A partial grid or an unterminated fence is worse than a sentence: the reader cannot tell a
 * clipped table from a one-row one. The row is a real 48 dp target in the primary colour, so
 * it reads as a door, not as disabled text.
 */
@Composable
private fun OmittedBlockNotice(text: String, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.heightIn(min = 48.dp)
            .clip(Radii.chip)
            .clickable(onClickLabel = "展开全文", role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = "$text，点按打开完整回复" }
            .wrapContentHeight(Alignment.CenterVertically),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xxs),
    ) {
        Text(
            text,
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

@Composable
private fun TimelineImages(item: LiveTimelineItem, onLoadImages: (() -> Unit)?) {
    item.images.forEachIndexed { index, image ->
        if (item.imagesOmitted || image.data.isEmpty()) OmittedImage(index, onLoadImages)
        else AttachmentImage(image.data, index)
    }
}

@Composable
private fun OmittedImage(index: Int, onLoadImages: (() -> Unit)?) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.size(160.dp).clip(RoundedCornerShape(10.dp))
            .background(scheme.surfaceVariant.copy(alpha = Tints.Block))
            .clickable(enabled = onLoadImages != null) { onLoadImages?.invoke() }
            .padding(Spacing.sm),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "图片已省略，点按加载",
            style = PiType.caption,
            color = if (onLoadImages != null) scheme.primary else scheme.onSurfaceVariant,
            modifier = Modifier.semantics { contentDescription = "附件 ${index + 1}，图片已省略，点按加载" },
        )
    }
}

@Composable
private fun AttachmentImage(data: String, index: Int) {
    val bitmap = rememberAttachmentBitmap(data)
    var open by remember(data) { mutableStateOf(false) }
    Box(
        Modifier.size(160.dp).clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = Tints.Block))
            .clickable(enabled = bitmap != null) { open = true },
    ) {
        if (bitmap != null) Image(
            bitmap,
            "附件 ${index + 1}，点按查看大图",
            Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
    }
    if (open && bitmap != null) ImageViewerDialog(bitmap) { open = false }
}

/**
 * A run of consecutive tool calls folded into one row: a status dot, the step count,
 * the tool names, and a chevron. Expanded steps hang off a hairline rule so the group
 * still reads as one block.
 */
@Composable
internal fun NativeStepGroup(
    group: TranscriptRow.Steps,
    onOpenPath: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onLoadImages: (() -> Unit)? = null,
) {
    var open by remember(group.id) { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val state = when {
        group.failed -> "失败" to scheme.error
        group.running -> "进行中" to scheme.primary
        else -> "已完成" to scheme.onSurfaceVariant
    }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clip(Radii.chip)
                .clickable { open = !open }.heightIn(min = 48.dp)
                .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = if (open) "收起" else "展开",
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.size(Spacing.xs))
            Text(
                "${group.items.size} 个步骤",
                style = PiType.footnote.copy(fontWeight = FontWeight.SemiBold),
                color = scheme.onSurface,
            )
            Spacer(Modifier.size(Spacing.sm))
            Text(state.first, style = PiType.micro, color = state.second)
            if (group.names.isNotEmpty()) {
                Spacer(Modifier.size(Spacing.sm))
                Text(
                    group.names.joinToString(" · "),
                    style = PiType.monoMicro,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (open) Column(Modifier.fillMaxWidth().padding(start = Spacing.md)) {
            group.items.forEachIndexed { index, item ->
                if (index > 0) InsetSeparator(inset = 0.dp)
                NativeStepCard(item, onOpenPath, onOpenUrl, onLoadImages = onLoadImages)
            }
        }
    }
}

/** A small four-point spark, drawn here because the core icon set has no light bulb. */
@Composable
private fun ThinkingSpark(tint: Color) {
    Canvas(Modifier.size(14.dp)) {
        val strokeWidth = 1.dp.toPx()
        val center = size.minDimension / 2f
        val inner = size.minDimension * 0.18f
        val outer = size.minDimension * 0.44f
        listOf(
            Offset(center, center - inner) to Offset(center, center - outer),
            Offset(center, center + inner) to Offset(center, center + outer),
            Offset(center - inner, center) to Offset(center - outer, center),
            Offset(center + inner, center) to Offset(center + outer, center),
        ).forEach { (start, end) -> drawLine(tint, start, end, strokeWidth) }
    }
}

/** One subtle line replaces the old row of repeated thinking emoji. */
@Composable
private fun ThinkingLabel(count: Int, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = "思考 $count 次"
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        ThinkingSpark(MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            thinkingLabel(count),
            style = PiType.caption,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A faint rule between logical blocks keeps long transcripts scannable. */
@Composable
internal fun TranscriptSeparator() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = Tints.Hairline))
}

@Composable
internal fun NativeTimelineRow(
    row: TranscriptRow,
    onOpenPath: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onFork: (String) -> Unit,
    enabled: Boolean,
    onQuote: (LiveTimelineItem) -> Unit,
    onAnnotate: (LiveTimelineItem) -> Unit,
    compactUser: Boolean = false,
    compactAssistant: Boolean = false,
    expandedByDefault: Boolean = false,
    onLoadImages: (() -> Unit)? = null,
) {
    when (row) {
        is TranscriptRow.Single -> {
            val item = row.item
            if (isToolItem(item)) NativeStepCard(item, onOpenPath, onOpenUrl, onLoadImages = onLoadImages)
            else NativeMessageCard(item, onOpenPath, onOpenUrl, onFork, enabled, onQuote, onAnnotate, compactUser, compactAssistant, expandedByDefault, onLoadImages)
        }
        is TranscriptRow.Steps -> NativeStepGroup(row, onOpenPath, onOpenUrl, onLoadImages)
    }
}
