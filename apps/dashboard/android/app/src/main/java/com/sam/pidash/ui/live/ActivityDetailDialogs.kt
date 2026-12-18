package com.sam.pidash.ui.live

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sam.pidash.domain.model.LiveTimelineItem
import com.sam.pidash.ui.common.CopyTextAction
import com.sam.pidash.ui.common.FailureGlyph
import com.sam.pidash.ui.common.MetaAction
import com.sam.pidash.ui.markdown.TappableText
import com.sam.pidash.ui.theme.Hairline
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Radii
import com.sam.pidash.ui.theme.Spacing
import com.sam.pidash.ui.theme.Tints
import com.sam.pidash.ui.theme.codeTextStyle
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

private const val DETAIL_DISPLAY_LIMIT = 65_536

/** Tag on the section that holds the step's real file/URL links, so tests can find it. */
internal const val StepDetailLinksTag = "step-detail-links"

private fun detailText(value: String): String =
    if (value.length > DETAIL_DISPLAY_LIMIT) {
        value.take(DETAIL_DISPLAY_LIMIT) + "\n（展示已截断；复制会保留完整原文）"
    } else value

private fun toolArgsObject(item: LiveTimelineItem): JsonObject? {
    val raw = item.toolArgs?.trim().orEmpty()
    if (!raw.startsWith("{")) return null
    return runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
}

private fun JsonObject.text(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

private fun toolOutputText(item: LiveTimelineItem): String =
    item.text.trim().takeIf { it.isNotEmpty() && it != "已完成" && it != "执行中…" }.orEmpty()

private fun toolStatusText(item: LiveTimelineItem): String? = when {
    item.isError || item.status == "error" -> "失败"
    item.status == "running" -> "进行中"
    item.status != "done" -> "状态未确认"
    else -> null
}

/**
 * One tool call in a short, scrollable surface. The activity card keeps only a
 * one-line summary; the exact command and output live here so expanding a long
 * turn can never stretch the feed into a wall of text.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StepDetailDialog(
    item: LiveTimelineItem,
    onDismiss: () -> Unit,
    /**
     * Opens a file named by this step through the screen's existing preview (it resolves relative
     * paths against the session cwd and decides what may be read). Null hides the file buttons.
     */
    onOpenPath: ((String) -> Unit)? = null,
    /** Same for `http(s)` links, through the app's existing browser launcher. */
    onOpenUrl: ((String) -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val parsed = toolArgsObject(item)
    val rawArgs = item.toolArgs?.trim().orEmpty()
    val command = parsed?.text("command")
    val description = parsed?.text("description")
    val output = toolOutputText(item)
    val status = toolStatusText(item)
    val name = item.toolName?.takeIf { it.isNotBlank() } ?: "工具"
    val otherArgs = if (command != null) {
        // Preserve fields such as timeout/cwd without turning the whole card into JSON.
        parsed?.entries?.filter { it.key !in setOf("command", "description") }
            ?.takeIf { it.isNotEmpty() }
            ?.joinToString("\n") { (key, value) ->
                "$key=${(value as? JsonPrimitive)?.contentOrNull ?: value}"
            }
    } else null
    // Only targets this step really names; the log itself stays plain text, never Markdown.
    val links = remember(item) { stepDetailLinks(item) }
    val fileLinks = links.filterNot { it.url }
    val urlLinks = links.filter { it.url }
    val openPath: (String) -> Unit = { path -> onOpenPath?.invoke(path) }
    val openUrl: (String) -> Unit = { url -> onOpenUrl?.invoke(url) }

    DetailShell(
        title = "步骤详情",
        subtitle = listOfNotNull(name, status).joinToString(" · "),
        onDismiss = onDismiss,
    ) {
        if (status != null) Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            // Same red cross as the step list and the tool-run summary: one step never reads as
            // a failure in the list and as plain red text in its own detail.
            if (item.isError || item.status == "error") FailureGlyph(size = 12.dp)
            Text(
                "执行状态：$status",
                style = PiType.footnote,
                color = if (item.isError || item.status == "error") scheme.error else scheme.onSurfaceVariant,
            )
        }
        if (description != null) DetailSection("说明", description, openPath, openUrl, code = false)
        if (item.toolArgsOmitted) {
            Text("完整命令/参数尚未加载；请先点会话顶部的「加载完整记录」。", style = PiType.footnote, color = scheme.onSurfaceVariant)
        } else if (command != null) DetailSection("命令", command, openPath, openUrl) else if (rawArgs.isNotBlank()) {
            DetailSection("参数", rawArgs, openPath, openUrl)
        }
        if (otherArgs != null) DetailSection("其他参数", otherArgs, openPath, openUrl)
        // One entry per real target: the file the tool was pointed at, and any absolute path or web
        // link its arguments/output literally contain. Both reuse the screen's existing openers.
        if (fileLinks.isNotEmpty() && onOpenPath != null) StepDetailLinks(
            title = "打开文件预览",
            links = fileLinks,
            prefix = "打开文件预览：",
            onOpen = onOpenPath,
        )
        if (urlLinks.isNotEmpty() && onOpenUrl != null) StepDetailLinks(
            title = "打开链接",
            links = urlLinks,
            prefix = "打开链接：",
            onOpen = onOpenUrl,
        )
        if (output.isNotBlank()) DetailSection("输出", output, openPath, openUrl)
        if (command == null && rawArgs.isBlank() && output.isBlank()) {
            Text("没有可显示的命令或输出。", style = PiType.footnote, color = scheme.onSurfaceVariant)
        }
        FlowRow(
            Modifier.fillMaxWidth().padding(top = Spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            if (command != null && !item.toolArgsOmitted) CopyTextAction(command, "复制命令")
            if (rawArgs.isNotBlank() && !item.toolArgsOmitted) CopyTextAction(rawArgs, "复制参数")
            if (output.isNotBlank() && !item.toolOutputOmitted) CopyTextAction(output, "复制输出")
        }
    }
}

/**
 * The decided doors of one step: one [MetaAction] per target. A file target goes to the screen's
 * preview (which owns path resolution and authorisation), a web link to the app's existing
 * browser launcher. Nothing here invents a file, a URL or a network call.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StepDetailLinks(
    title: String,
    links: List<StepDetailLink>,
    prefix: String,
    onOpen: (String) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().testTag(StepDetailLinksTag),
        verticalArrangement = Arrangement.spacedBy(Spacing.xxs),
    ) {
        Text(title, style = PiType.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            links.forEach { link ->
                MetaAction(
                    text = prefix + link.label,
                    onClick = { onOpen(link.target) },
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

/** Full thinking text for the selected one-line thinking row. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ThinkingDetailDialog(
    text: String,
    onDismiss: () -> Unit,
    onOpenPath: (String) -> Unit = {},
    onOpenUrl: (String) -> Unit = {},
) {
    DetailShell(
        title = "思考详情",
        subtitle = null,
        onDismiss = onDismiss,
    ) {
        SelectionContainer {
            TappableText(
                text,
                style = codeTextStyle(PiType.mono),
                color = MaterialTheme.colorScheme.onSurface,
                onOpenPath = onOpenPath,
                onOpenUrl = onOpenUrl,
            )
        }
        FlowRow(
            Modifier.fillMaxWidth().padding(top = Spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            CopyTextAction(text, "复制思考")
        }
    }
}

@Composable
private fun DetailShell(
    title: String,
    subtitle: String?,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            shape = Radii.sheet,
            color = scheme.surface,
            tonalElevation = 6.dp,
        ) {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = Spacing.lg, top = Spacing.sm, end = Spacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(title, style = PiType.pageTitle)
                        if (subtitle != null) {
                            Text(
                                subtitle,
                                style = PiType.caption,
                                color = scheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Filled.Close, "关闭", Modifier.size(20.dp))
                    }
                }
                HorizontalDivider(color = scheme.outline.copy(alpha = Tints.Hairline))
                Column(
                    Modifier.fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = Spacing.lg, vertical = Spacing.md),
                    verticalArrangement = Arrangement.spacedBy(Spacing.md),
                ) {
                    content()
                }
                HorizontalDivider(color = scheme.outline.copy(alpha = Tints.Hairline))
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End).padding(end = Spacing.sm)) {
                    Text("关闭")
                }
            }
        }
    }
}

@Composable
private fun DetailSection(
    label: String,
    text: String,
    onOpenPath: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    code: Boolean = true,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Text(label, style = PiType.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SelectionContainer {
            TappableText(
                detailText(text),
                style = if (code) codeTextStyle(PiType.mono) else PiType.subhead,
                color = MaterialTheme.colorScheme.onSurface,
                onOpenPath = onOpenPath,
                onOpenUrl = onOpenUrl,
            )
        }
    }
}