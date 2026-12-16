package com.sam.pidash.ui.live

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sam.pidash.data.remote.activityReplies
import com.sam.pidash.data.remote.activityTools
import com.sam.pidash.domain.model.ActivityPhase
import com.sam.pidash.domain.model.ActivityStatus
import com.sam.pidash.domain.model.FollowUpKind
import com.sam.pidash.domain.model.wholeActivityText
import com.sam.pidash.domain.model.thinkingBadge
import com.sam.pidash.domain.model.LiveActivity
import com.sam.pidash.domain.model.LiveTimelineItem
import com.sam.pidash.domain.model.activityStatus
import com.sam.pidash.domain.model.followUpSummary
import com.sam.pidash.domain.model.quoteOrCommentKind
import com.sam.pidash.ui.common.rememberCopyText
import com.sam.pidash.ui.common.MetaAction
import com.sam.pidash.ui.common.MetaText
import com.sam.pidash.ui.common.StatusDot
import com.sam.pidash.ui.common.PulsingDot
import com.sam.pidash.ui.markdown.MarkdownBody
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Tints
import com.sam.pidash.ui.theme.Radii
import com.sam.pidash.ui.theme.Spacing

private const val CARD_REPLY_LINES = 16
private const val CARD_REPLY_CHARS = 1400

/**
 * WebUI-style Activity Card for mobile:
 * - Header: user request badge + prompt text
 * - Body: progress notes, one door to the step list (`⚡ 执行步骤`), quote/comment
 *   follow-ups, and rendered Markdown reply
 * - Footer: turn status badge + action to open full record / quote / fork
 */
@Composable
internal fun NativeActivityCard(
    activity: LiveActivity,
    onOpen: () -> Unit,
    onOpenPath: (String) -> Unit = {},
    onOpenUrl: (String) -> Unit = {},
    /** Compact sync: the step list asks the screen for the full record. */
    onRequestFullDetail: () -> Unit = {},
    /** State of that on-demand load, so the step list can be honest about missing bodies. */
    fullDetailLoading: Boolean = false,
    fullDetailError: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val status = activityStatus(activity)
    val firstUser = activity.items.firstOrNull { it.role == "user" }
    val prompt = firstUser?.text?.trim().orEmpty()
    val followUps = remember(activity.items, firstUser) {
        activity.items.filter { it.role == "user" && it !== firstUser && it.text.isNotBlank() }
    }
    val tools = remember(activity.items) { activityTools(activity) }
    val replies = remember(activity.items) { activityReplies(activity) }
    val latestReply = replies.lastOrNull()
    val copy = rememberCopyText()
    var copyMenuOpen by remember(activity.id) { mutableStateOf(false) }
    val progressNotes = remember(activity.items, replies) {
        val replyIds = replies.map { it.id }.toSet()
        activity.items.filter {
            it.role == "assistant" && it.text.isNotBlank() && it.id !in replyIds &&
                (it.intermediate || it.channel == "commentary")
        }
    }
    val thinking = remember(activity.items) { thinkingBadge(activity.items.sumOf { it.thinkingCount }) }
    // Compact sync leaves arguments/outputs unloaded; only then is "加载完整记录" meaningful.
    val detailIsCompact = remember(activity.items) {
        activity.items.any { it.toolArgsOmitted || it.toolOutputOmitted || it.imagesOmitted }
    }

    // The activity card is a summary first: execution steps open a list on demand so a long
    // turn never stretches the feed into a wall. The header carries step/failure/running counts.
    var stepsOpen by remember(activity.id) { mutableStateOf(false) }
    var promptExpanded by remember(activity.id) { mutableStateOf(false) }
    var replyExpanded by remember(activity.id) { mutableStateOf(false) }

    val accent = when {
        status.failed -> scheme.error
        status.running -> scheme.primary
        else -> null
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = Radii.card,
        color = scheme.surface,
        border = BorderStroke(1.dp, accent?.copy(alpha = Tints.Border) ?: scheme.outline.copy(alpha = Tints.Border)),
        tonalElevation = 1.dp,
    ) {
        Column(Modifier.fillMaxWidth()) {
            // ── 1. Activity Header (User Request) ──
            Column(
                Modifier.fillMaxWidth()
                    .background(scheme.secondaryContainer.copy(alpha = Tints.Block))
                    .clickable { promptExpanded = !promptExpanded }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Surface(
                        color = scheme.primary.copy(alpha = Tints.TintSoft),
                        shape = RoundedCornerShape(99.dp),
                    ) {
                        Text(
                            if (firstUser != null) "用户请求" else "窗口内活动",
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            style = PiType.micro.copy(fontWeight = FontWeight.SemiBold),
                            color = scheme.primary,
                        )
                    }
                    // Step counts live in the trace header below; repeating them here doubled the noise.
                    if (followUps.isNotEmpty()) MetaText("追问 ${followUps.size}")
                }
                if (prompt.isNotBlank()) {
                    SelectionContainer {
                        Text(prompt, style = PiType.userMessage.copy(fontWeight = FontWeight.Medium),
                            color = scheme.onSurface, maxLines = if (promptExpanded) 24 else 4,
                            overflow = TextOverflow.Ellipsis)
                    }
                } else if (firstUser?.images?.isNotEmpty() == true) {
                    MetaText("用户发送了 ${firstUser.images.size} 张图片")
                } else {
                    MetaText("已有活动（窗口内记录）")
                }
            }

            HorizontalDivider(color = scheme.outline.copy(alpha = Tints.Hairline))

            // ── 2. Activity Body ──
            Column(
                Modifier.fillMaxWidth().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Progress / Plan notes
                if (progressNotes.isNotEmpty()) {
                    Column(
                        Modifier.fillMaxWidth()
                            .background(scheme.surfaceVariant.copy(alpha = Tints.Block), RoundedCornerShape(8.dp))
                            .border(1.dp, scheme.outline.copy(alpha = Tints.Hairline), RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            "进度说明 · ${progressNotes.size}",
                            style = PiType.micro.copy(fontWeight = FontWeight.SemiBold),
                            color = scheme.onSurfaceVariant,
                        )
                        progressNotes.takeLast(3).forEach { note ->
                            SelectionContainer {
                                Text("• ${note.text.replace('\n', ' ').trim()}", style = PiType.footnote,
                                    color = scheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }

                // The step header shares one component with the full-record page: same box,
                // pill and chevron. Here it is a door, not a fold — the steps themselves are
                // too long to inline in a feed, so they open in a bottom sheet.
                if (tools.isNotEmpty()) {
                    val runningCount = tools.count { it.status == "running" }
                    val errorCount = tools.count { it.isError }
                    val states = buildList {
                        if (errorCount > 0) add(TraceState("$errorCount 步失败", TraceTone.ERROR))
                        if (runningCount > 0) add(TraceState("$runningCount 步执行中", TraceTone.RUNNING))
                    }
                    val stepCount = tools.size
                    val foldedSummary = remember(tools) {
                        val focus = tools.firstOrNull { it.isError || it.status == "error" }
                            ?: tools.firstOrNull { it.status == "running" }
                            ?: tools.first()
                        listOfNotNull(
                            focus.toolName?.takeIf { it.isNotBlank() },
                            toolArgumentPreview(focus).takeIf { it.isNotBlank() },
                        ).joinToString(" · ")
                    }
                    TraceBlock(
                        title = "执行步骤",
                        counts = listOfNotNull(
                            "$stepCount 步",
                            thinking.takeIf { it.isNotEmpty() },
                            "全部完成".takeIf { states.isEmpty() },
                        ).joinToString(" · "),
                        states = states,
                        // A door, not a fold: no 展开/收起 hint and no collapsible body.
                        expanded = false,
                        onToggle = {
                            stepsOpen = true
                            // One automatic load per open; the screen ignores a second request
                            // while it is loading or when it is not on the compact projection.
                            if (detailIsCompact) onRequestFullDetail()
                        },
                        summary = foldedSummary,
                        isAction = true,
                        // The door names the destination; a bare chevron read as "expand me".
                        trailing = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    "查看 $stepCount 个执行步骤",
                                    style = PiType.micro,
                                    color = scheme.onSurfaceVariant,
                                )
                                Icon(
                                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = scheme.onSurfaceVariant,
                                )
                            }
                        },
                    ) {}
                }

                // Follow-ups (`引用追问` / `批注追问`)
                followUps.forEach { followUp ->
                    val kind = if (quoteOrCommentKind(followUp.text) == FollowUpKind.COMMENT) "批注追问" else "引用追问"
                    val summaryText = followUpSummary(followUp.text)
                    Column(
                        Modifier.fillMaxWidth()
                            .background(scheme.tertiaryContainer.copy(alpha = Tints.Block), RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(kind, style = PiType.micro.copy(fontWeight = FontWeight.SemiBold), color = scheme.tertiary)
                        SelectionContainer { Text(summaryText, style = PiType.footnote, color = scheme.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                    }
                }

                // Final Reply (`activity-reply-markdown`)
                if (latestReply != null && latestReply.text.isNotBlank()) {
                    val lines = latestReply.text.split('\n')
                    val isLong = lines.size > CARD_REPLY_LINES || latestReply.text.length > CARD_REPLY_CHARS
                    val visibleText = if (isLong && !replyExpanded) {
                        val lineCut = lines.take(CARD_REPLY_LINES).joinToString("\n")
                        val budget = minOf(lineCut.length, CARD_REPLY_CHARS)
                        markdownPreviewPrefix(latestReply.text, budget) + "\n…"
                    } else {
                        latestReply.text
                    }
                    MarkdownBody(
                        visibleText,
                        onOpenPath = onOpenPath,
                        onOpenUrl = onOpenUrl,
                        style = PiType.subhead.copy(color = if (latestReply.isError) scheme.error else scheme.onSurface),
                    )
                    if (isLong) {
                        MetaAction(
                            text = if (replyExpanded) "收起长回复" else "展开完整回复（${lines.size} 行）",
                            onClick = { replyExpanded = !replyExpanded },
                        )
                    }
                } else if (status.running) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PulsingDot(scheme.primary)
                        Text("${status.label}…", style = PiType.footnote, color = scheme.primary)
                    }
                } else if (tools.isEmpty() && progressNotes.isEmpty()) {
                    MetaText("本轮暂无正文回复")
                }
            }

            HorizontalDivider(color = scheme.outline.copy(alpha = Tints.Hairline))

            // ── 3. Activity Footer ──
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .background(scheme.surfaceVariant.copy(alpha = Tints.Block))
                    .clickable(onClick = onOpen)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                ActivityStatusPill(status)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (activity.items.isNotEmpty()) Box {
                        MetaAction("复制", { copyMenuOpen = true }, tint = scheme.primary)
                        DropdownMenu(expanded = copyMenuOpen, onDismissRequest = { copyMenuOpen = false }) {
                            val whole = if (copyMenuOpen) wholeActivityText(activity.items) else ""
                            DropdownMenuItem(text = { Text("复制整条消息") }, enabled = whole.isNotEmpty(),
                                onClick = { copyMenuOpen = false; copy(whole) })
                            if (!latestReply?.text.isNullOrBlank()) DropdownMenuItem(text = { Text("复制回复") },
                                onClick = { copyMenuOpen = false; copy(latestReply?.text.orEmpty()) })
                            if (prompt.isNotBlank()) DropdownMenuItem(text = { Text("复制请求") },
                                onClick = { copyMenuOpen = false; copy(firstUser?.text.orEmpty()) })
                            if (progressNotes.isNotEmpty()) DropdownMenuItem(text = { Text("复制进度") },
                                onClick = { copyMenuOpen = false; copy(progressNotes.joinToString("\n\n") { it.text }) })
                        }
                    }
                    Text(
                        "查看详情",
                        style = PiType.micro.copy(fontWeight = FontWeight.Medium),
                        color = scheme.primary,
                    )
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null,
                        modifier = Modifier.size(16.dp), tint = scheme.primary,
                    )
                }
            }
        }
    }
    if (stepsOpen) {
        StepListSheet(
            steps = tools,
            onDismiss = { stepsOpen = false },
            loading = fullDetailLoading,
            error = fullDetailError,
            onLoadFullDetail = onRequestFullDetail,
            onOpenPath = onOpenPath,
            onOpenUrl = onOpenUrl,
        )
    }
}

/**
 * Turn status pill, shared by activity cards and the full-record page so the same state
 * never looks like two different things.
 */
@Composable
internal fun ActivityStatusPill(status: ActivityStatus, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier,
        color = when {
            status.failed -> scheme.errorContainer
            status.running -> scheme.primary.copy(alpha = Tints.TintSoft)
            else -> scheme.secondaryContainer
        },
        shape = RoundedCornerShape(99.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            when {
                status.failed -> StatusDot(scheme.error, size = 6.dp)
                status.running -> PulsingDot(scheme.primary)
                // Waiting for a human is not "done": a dot, never a check mark.
                status.phase == ActivityPhase.WAITING -> StatusDot(scheme.onSecondaryContainer, size = 6.dp)
                else -> Icon(
                    Icons.Filled.Check, contentDescription = null,
                    modifier = Modifier.size(13.dp), tint = scheme.primary,
                )
            }
            Text(
                status.label,
                style = PiType.micro.copy(fontWeight = FontWeight.SemiBold),
                color = when {
                    status.failed -> scheme.onErrorContainer
                    status.running -> scheme.primary
                    else -> scheme.onSecondaryContainer
                },
            )
        }
    }
}
