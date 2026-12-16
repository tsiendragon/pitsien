package com.sam.pidash.ui.live

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.foundation.isSystemInDarkTheme
import com.sam.pidash.ui.theme.CodeColors
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Spacing
import com.sam.pidash.ui.theme.Tints
import com.sam.pidash.ui.theme.codeTextStyle

/** One parsed source line; file/hunk headers never count as additions or removals. */
internal enum class DiffLineKind { ADDED, REMOVED, HUNK, HEADER, CONTEXT }

internal data class DiffLine(val kind: DiffLineKind, val text: String)

internal data class DiffStats(val added: Int, val removed: Int) {
    val hasChanges: Boolean get() = added > 0 || removed > 0
    val summary: String get() = "+$added -$removed"
}

internal const val DiffViewTag = "diff-view"

private val hunkHeader = Regex("^@@ -\\d+(?:,\\d+)? \\+\\d+(?:,\\d+)? @@.*$")

private fun isFileHeader(line: String): Boolean =
    line.startsWith("--- ") || line.startsWith("+++ ") || line == "---" || line == "+++"

private fun isDiffAnchor(line: String): Boolean =
    line.startsWith("diff --git ") || isFileHeader(line) || hunkHeader.matches(line)

private fun isDiffMetadata(line: String): Boolean =
    line.startsWith("diff --git ") || line.startsWith("index ") ||
        line.startsWith("old mode ") || line.startsWith("new mode ") ||
        line.startsWith("new file mode ") || line.startsWith("deleted file mode ") ||
        line.startsWith("similarity index ") || line.startsWith("dissimilarity index ") ||
        line.startsWith("rename from ") || line.startsWith("rename to ") ||
        line.startsWith("copy from ") || line.startsWith("copy to ") ||
        line.startsWith("Binary files ") || line.startsWith("\\ No newline")

/**
 * Parses unified-diff and `git diff` fragments without dropping any source text.
 *
 * A structural anchor (`---`/`+++`, a hunk header, or `diff --git`) is required, so ordinary
 * tool output that merely contains lines beginning with `+` or `-` stays Markdown. Text around
 * the diff is retained as context; `+++`/`---` file headers are classified before `+`/`-` lines
 * and therefore never inflate [DiffStats]. Pure Kotlin for unit tests and cheap remembering.
 */
internal fun parseUnifiedDiff(text: String): List<DiffLine> {
    if (text.isBlank()) return emptyList()
    val source = text.replace("\r\n", "\n").replace('\r', '\n').split('\n').toMutableList()
    if (source.lastOrNull()?.isEmpty() == true) source.removeAt(source.lastIndex)
    if (source.none(::isDiffAnchor)) return emptyList()
    return source.map { line ->
        val kind = when {
            hunkHeader.matches(line) -> DiffLineKind.HUNK
            isFileHeader(line) || isDiffMetadata(line) -> DiffLineKind.HEADER
            line.startsWith("+") -> DiffLineKind.ADDED
            line.startsWith("-") -> DiffLineKind.REMOVED
            else -> DiffLineKind.CONTEXT
        }
        DiffLine(kind, line)
    }
}

internal fun diffStats(lines: List<DiffLine>): DiffStats {
    var added = 0
    var removed = 0
    lines.forEach { line ->
        when (line.kind) {
            DiffLineKind.ADDED -> added++
            DiffLineKind.REMOVED -> removed++
            else -> Unit
        }
    }
    return DiffStats(added, removed)
}

/** The edit/patch/write family whose successful output may be a source diff. */
internal fun isDiffToolName(toolName: String?): Boolean {
    val name = toolName?.trim()?.lowercase().orEmpty()
    return name.contains("edit") || name.contains("patch") || name.contains("write")
}

/**
 * Monospace, selectable-when-nested diff lines with a compact `+N -M` summary.
 *
 * Added lines use the theme's green code-string colour, removals the theme error colour, and
 * hunk/file headers are muted. Tints come from [Tints], so the same lines remain legible in
 * light and dark themes. Horizontal scrolling preserves long source lines on a 360 dp phone;
 * the surrounding transcript's `SelectionContainer` keeps every line selectable.
 */
@Composable
internal fun DiffView(lines: List<DiffLine>, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val codeColors = CodeColors.of(isSystemInDarkTheme())
    val stats = remember(lines) { diffStats(lines) }
    Column(modifier.fillMaxWidth().testTag(DiffViewTag)) {
        Text(
            text = buildAnnotatedString {
                withStyle(SpanStyle(color = codeColors.string)) { append("+${stats.added}") }
                append(" ")
                withStyle(SpanStyle(color = scheme.error)) { append("-${stats.removed}") }
            },
            style = PiType.caption,
            modifier = Modifier.padding(bottom = Spacing.xs).semantics {
                contentDescription = "代码变更：新增 ${stats.added} 行，删除 ${stats.removed} 行"
            },
        )
        Column(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            lines.forEach { line ->
                val foreground: Color
                val background: Color
                when (line.kind) {
                    DiffLineKind.ADDED -> {
                        foreground = codeColors.string
                        background = codeColors.string.copy(alpha = Tints.Tint)
                    }
                    DiffLineKind.REMOVED -> {
                        foreground = scheme.error
                        background = scheme.error.copy(alpha = Tints.Tint)
                    }
                    DiffLineKind.HUNK, DiffLineKind.HEADER -> {
                        foreground = scheme.onSurfaceVariant
                        background = Color.Transparent
                    }
                    DiffLineKind.CONTEXT -> {
                        foreground = scheme.onSurface
                        background = Color.Transparent
                    }
                }
                Text(
                    text = line.text,
                    style = codeTextStyle(PiType.monoMicro),
                    color = foreground,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip,
                    modifier = Modifier.background(background).padding(horizontal = Spacing.xs),
                )
            }
        }
    }
}
