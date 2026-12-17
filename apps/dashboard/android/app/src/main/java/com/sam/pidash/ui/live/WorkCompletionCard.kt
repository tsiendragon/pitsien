package com.sam.pidash.ui.live

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.sam.pidash.data.remote.liveWorkStatusLabel
import com.sam.pidash.domain.model.LiveWorkCompletion
import com.sam.pidash.ui.common.FailureGlyph
import com.sam.pidash.ui.common.SuccessGlyph
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Radii
import com.sam.pidash.ui.theme.Spacing

internal const val CompletionCardTag = "conversation-completion-card"

private val CompletionFailureStatuses = setOf("failed", "failure", "error")

internal fun workCompletionFailed(completion: LiveWorkCompletion): Boolean =
    completion.status.lowercase() in CompletionFailureStatuses

/** A result excerpt contains only the record's body, with visual whitespace collapsed. */
internal fun workCompletionExcerpt(completion: LiveWorkCompletion?): String? =
    completion?.output?.trim()?.replace(Regex("\\s+"), " ")?.takeIf { it.isNotEmpty() }

/** One unanchored Workbench result at its real transcript position. */
@Composable
internal fun WorkCompletionCard(
    row: ConversationRow.Completion,
    onOpen: (LiveWorkCompletion) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val completion = row.completion
    val title = row.label ?: completion.workId
    val status = liveWorkStatusLabel(completion.status)
    val failed = workCompletionFailed(completion)
    val output = workCompletionExcerpt(completion)
    val meta = listOfNotNull(
        when (completion.kind) {
            "workflow" -> "工作流"
            "agent" -> "子 Agent"
            else -> null
        },
        completion.sessionId?.let { "会话 $it" },
        completion.runId?.let { "运行 $it" },
    ).joinToString(" · ")
    val description = listOfNotNull(
        "查看工作结果：$title",
        status,
        output,
        meta.takeIf { it.isNotBlank() },
    ).joinToString("，")

    Column(
        Modifier.fillMaxWidth()
            .testTag(CompletionCardTag)
            .clip(Radii.chip)
            .clickable(
                onClickLabel = "查看工作结果 $title",
                role = Role.Button,
                onClick = { onOpen(completion) },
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
            if (failed) FailureGlyph() else SuccessGlyph(tint = scheme.onSurfaceVariant)
            Text(
                title,
                modifier = Modifier.weight(1f),
                style = PiType.footnote.copy(fontWeight = FontWeight.SemiBold),
                color = if (failed) scheme.error else scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                status,
                style = PiType.caption,
                color = if (failed) scheme.error else scheme.onSurfaceVariant,
                maxLines = 1,
            )
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = scheme.onSurfaceVariant,
            )
        }
        Text(
            output ?: WorkOutputMissing,
            style = if (output == null) PiType.caption else PiType.footnote,
            color = if (output == null) scheme.onSurfaceVariant else scheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (meta.isNotBlank()) Text(
            meta,
            style = PiType.micro,
            color = scheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
