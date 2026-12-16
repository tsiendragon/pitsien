package com.sam.pidash.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Tool and file icons for the transcript (T1).
 *
 * Only `material-icons-core` is on the classpath, so kinds without a fitting core icon
 * (terminal, code, background, image, todo) draw a small Canvas glyph instead of pulling in
 * `material-icons-extended`. Unknown tools keep the caller's existing status dot/marker:
 * [toolKind] returns null and the row is left untouched.
 *
 * The mapping itself is pure and unit-testable without Compose: [toolKind] and [fileKind]
 * decide the kind, and `contentDescription` names it for TalkBack in Chinese.
 */

/** Visual/talkback identity of one tool call. */
enum class ToolIconKind(val contentDescription: String) {
    READ("读取"),
    MODIFY("修改"),
    TERMINAL("终端"),
    SEARCH("搜索"),
    SUBAGENT("子 Agent"),
    CODE("代码"),
    BACKGROUND("后台"),
    IMAGE("图片"),
    TODO("待办"),
}

/**
 * File kind for a path argument, used for the tiny extension-coloured chip. Colours come
 * from [fileKindColor] (the theme palette, per DesignTokenGuardTest), never literals here.
 */
enum class FileIconKind(val contentDescription: String) {
    CODE("代码文件"),
    IMAGE("图片文件"),
    DOCUMENT("文档"),
    DATA("数据文件"),
    OTHER("文件"),
}

/** Extension chip colour: one distinct theme role per kind, no new palette literals. */
@Composable
fun fileKindColor(kind: FileIconKind): Color {
    val scheme = MaterialTheme.colorScheme
    return when (kind) {
        FileIconKind.CODE -> scheme.primary
        FileIconKind.IMAGE -> scheme.tertiary
        FileIconKind.DOCUMENT -> scheme.secondary
        FileIconKind.DATA -> scheme.error
        FileIconKind.OTHER -> scheme.onSurfaceVariant
    }
}

/**
 * Case-insensitive tool-name mapping; null means "no icon, keep the generic marker".
 *
 * Prefix matches cover the real tool families: `subagent*` (start/output/stop) and
 * `background_command*` (start/output/cancel/status). `read`/`read_file`, `edit`/`patch`/
 * `write`/`write_file`, `bash`/`shell`, `search`/`grep`/`find` plus their web variants,
 * `run_code`/`code`, `image`/`screenshot`, `todo`/`todo_write`.
 */
fun toolKind(toolName: String?): ToolIconKind? {
    val name = toolName?.trim()?.lowercase().orEmpty()
    if (name.isEmpty()) return null
    return when {
        name.startsWith("subagent") -> ToolIconKind.SUBAGENT
        name.startsWith("background_command") -> ToolIconKind.BACKGROUND
        name == "run_code" || name == "code" -> ToolIconKind.CODE
        name == "bash" || name == "shell" -> ToolIconKind.TERMINAL
        name == "read" || name == "read_file" -> ToolIconKind.READ
        name == "edit" || name == "patch" || name == "write" || name == "write_file" -> ToolIconKind.MODIFY
        name == "search" || name == "grep" || name == "find" || name == "web_search" ||
            name == "websearch" || name == "web_fetch" || name == "webfetch" -> ToolIconKind.SEARCH
        name == "image" || name == "screenshot" || name == "view_image" -> ToolIconKind.IMAGE
        name == "todo" || name == "todo_write" || name == "todowrite" -> ToolIconKind.TODO
        else -> null
    }
}

/** The core-library icon for kinds that have one; null means draw the Canvas glyph. */
fun toolImageVector(kind: ToolIconKind): ImageVector? = when (kind) {
    ToolIconKind.READ -> null
    ToolIconKind.MODIFY -> Icons.Filled.Edit
    ToolIconKind.SEARCH -> Icons.Filled.Search
    ToolIconKind.SUBAGENT -> null
    ToolIconKind.TODO -> Icons.Filled.Check
    ToolIconKind.TERMINAL,
    ToolIconKind.CODE,
    ToolIconKind.BACKGROUND,
    ToolIconKind.IMAGE,
    ToolIconKind.READ -> null
}

/** File kind from a path argument: by extension, case-insensitively, no path I/O. */
fun fileKind(path: String?): FileIconKind? {
    val clean = path?.trim().orEmpty()
    if (clean.isEmpty()) return null
    val fileName = clean.substringAfterLast('/').substringAfterLast('\\')
    // Dotfiles (`.gitignore`) and extension-less names (Makefile) get no chip.
    if (fileName.startsWith('.') || !fileName.contains('.')) return null
    val extension = fileName.substringAfterLast('.', "").lowercase()
    if (extension.isEmpty()) return null
    return when (extension) {
        "kt", "kts", "java", "ts", "tsx", "js", "jsx", "mjs", "cjs", "py", "rs", "go",
        "c", "h", "cpp", "hpp", "cs", "swift", "rb", "php", "sh", "bash", "zsh", "sql",
        "html", "css", "scss", "vue", "svelte", "dart", "lua", "scala" -> FileIconKind.CODE
        "png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "ico", "avif" -> FileIconKind.IMAGE
        "md", "markdown", "txt", "rst", "adoc", "pdf", "doc", "docx" -> FileIconKind.DOCUMENT
        "json", "jsonl", "yaml", "yml", "toml", "xml", "csv", "tsv", "ini", "cfg", "lock" ->
            FileIconKind.DATA
        else -> FileIconKind.OTHER
    }
}

/** Short upper-case chip label for a path, e.g. `KT`, `PNG`, `MD`; null when not a file. */
fun fileChipLabel(path: String?): String? {
    fileKind(path) ?: return null
    val fileName = path.orEmpty().trim().substringAfterLast('/').substringAfterLast('\\')
    val extension = fileName.substringAfterLast('.', "")
    return extension.take(4).uppercase()
}

/** First `path` / `file_path` / `filePath` argument in a raw JSON args string, if present. */
fun toolPathArgument(toolArgs: String?): String? {
    val raw = toolArgs?.trim()?.takeIf { it.startsWith("{") } ?: return null
    val parsed = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
    return listOf("path", "file_path", "filePath").firstNotNullOfOrNull { key ->
        (parsed[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }
}

/**
 * Leading glyph for one tool row: 16 dp, matching the existing chevron/dot scale, with a
 * Chinese talkback label naming the tool kind. The row keeps its own height and tap target;
 * this composable never draws when [toolKind] is null.
 */
@Composable
fun ToolKindIcon(
    kind: ToolIconKind,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    size: Dp = 16.dp,
) {
    val imageVector = toolImageVector(kind)
    if (imageVector != null) Icon(
        imageVector = imageVector,
        contentDescription = kind.contentDescription,
        tint = tint,
        modifier = modifier.size(size),
    ) else Canvas(modifier.size(size).semantics { contentDescription = kind.contentDescription }) {
        val stroke = Stroke(width = this.size.minDimension / 9f, cap = StrokeCap.Round)
        val w = this.size.width
        val h = this.size.height
        when (kind) {
            ToolIconKind.READ -> {
                // Page outline with a folded corner and two reading lines.
                drawLine(tint, Offset(w * 0.25f, h * 0.12f), Offset(w * 0.62f, h * 0.12f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.62f, h * 0.12f), Offset(w * 0.80f, h * 0.30f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.80f, h * 0.30f), Offset(w * 0.80f, h * 0.88f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.80f, h * 0.88f), Offset(w * 0.20f, h * 0.88f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.20f, h * 0.88f), Offset(w * 0.20f, h * 0.16f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.20f, h * 0.16f), Offset(w * 0.25f, h * 0.12f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.62f, h * 0.12f), Offset(w * 0.62f, h * 0.32f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.62f, h * 0.32f), Offset(w * 0.80f, h * 0.32f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.34f, h * 0.52f), Offset(w * 0.66f, h * 0.52f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.34f, h * 0.68f), Offset(w * 0.66f, h * 0.68f), stroke.width, StrokeCap.Round)
            }
            ToolIconKind.TERMINAL -> {
                // `>` chevron + `_` prompt.
                drawLine(tint, Offset(w * 0.18f, h * 0.24f), Offset(w * 0.46f, h * 0.46f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.46f, h * 0.46f), Offset(w * 0.18f, h * 0.68f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.54f, h * 0.76f), Offset(w * 0.86f, h * 0.76f), stroke.width, StrokeCap.Round)
            }
            ToolIconKind.CODE -> {
                // `</>`: two angle brackets and a slash.
                drawLine(tint, Offset(w * 0.28f, h * 0.24f), Offset(w * 0.10f, h * 0.50f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.10f, h * 0.50f), Offset(w * 0.28f, h * 0.76f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.72f, h * 0.24f), Offset(w * 0.90f, h * 0.50f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.90f, h * 0.50f), Offset(w * 0.72f, h * 0.76f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.56f, h * 0.16f), Offset(w * 0.44f, h * 0.84f), stroke.width, StrokeCap.Round)
            }
            ToolIconKind.SUBAGENT -> {
                // Two nodes and a connecting branch: work delegated to a child agent.
                drawCircle(tint, stroke.width, Offset(w * 0.30f, h * 0.24f), style = stroke)
                drawCircle(tint, stroke.width, Offset(w * 0.70f, h * 0.72f), style = stroke)
                drawLine(tint, Offset(w * 0.38f, h * 0.34f), Offset(w * 0.62f, h * 0.62f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.30f, h * 0.36f), Offset(w * 0.30f, h * 0.84f), stroke.width, StrokeCap.Round)
            }
            ToolIconKind.BACKGROUND -> {
                // Stacked squares: work running behind the foreground.
                drawRect(tint, Offset(w * 0.30f, h * 0.10f), Size(w * 0.58f, h * 0.58f), style = stroke)
                drawRect(tint, Offset(w * 0.12f, h * 0.32f), Size(w * 0.58f, h * 0.58f), style = stroke)
            }
            ToolIconKind.IMAGE -> {
                // Framed picture: border, sun dot, mountain stroke.
                drawRect(tint, Offset(w * 0.10f, h * 0.14f), Size(w * 0.80f, h * 0.72f), style = stroke)
                drawCircle(tint, stroke.width * 0.9f, Offset(w * 0.32f, h * 0.36f))
                drawLine(tint, Offset(w * 0.16f, h * 0.78f), Offset(w * 0.44f, h * 0.50f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.44f, h * 0.50f), Offset(w * 0.62f, h * 0.68f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.62f, h * 0.68f), Offset(w * 0.76f, h * 0.54f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.76f, h * 0.54f), Offset(w * 0.84f, h * 0.66f), stroke.width, StrokeCap.Round)
            }
            else -> Unit
        }
    }
}

/**
 * Tiny extension-coloured dot for a file path argument: a 10 dp colour chip whose talkback
 * label names the file kind, plus (optionally) the extension text drawn by the caller. It
 * never changes row height — the dot is smaller than the surrounding micro text line.
 */
@Composable
fun FileKindChip(
    kind: FileIconKind,
    modifier: Modifier = Modifier,
    size: Dp = 10.dp,
) {
    val color = fileKindColor(kind)
    Canvas(modifier.size(size).semantics { contentDescription = kind.contentDescription }) {
        drawRoundRect(
            color = color,
            cornerRadius = CornerRadius(this.size.minDimension / 4f),
        )
    }
}
