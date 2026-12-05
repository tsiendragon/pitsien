package com.sam.pidash.ui.live

import com.sam.pidash.domain.model.LiveTimelineItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Links one tool step really mentions, prepared for the step detail dialog.
 *
 * The detail dialog shows commands and outputs as plain, selectable text; finding a path in a log
 * and then having to retype it is the actual annoyance. Rendering a whole log as Markdown would
 * invent links inside arbitrary text, so links come from two decided places only:
 *
 * - a tool argument that *is* a path (`path` / `file_path` / `filePath`): the tool was told to
 *   touch that file, which is the strongest evidence a step has and already what the row summary
 *   shows;
 * - an absolute path (`/…`, `~/…`), a relative path with a directory (`docs/report.html`) or an
 *   `http(s)` URL that literally occurs in the arguments or in the output.
 *
 * A bare file name (`report.html`) gets no button: nothing there says which file on which disk was
 * meant. A relative path is resolved by the caller through the existing `FileLinkPath.resolve`
 * against the session cwd — the same rule Markdown links already follow. No new file or network
 * access happens here; the caller's existing preview callback decides what may be read.
 */
internal data class StepDetailLink(
    /** What the button says: the target itself, verbatim. */
    val label: String,
    val target: String,
    val url: Boolean,
)

/** Most links offered per section; a pathological log must not become a link dump. */
private const val MAX_LINKS = 8

/** Argument fields that denote a file the tool was told to read, write or patch. */
private val PATH_ARG_KEYS = listOf("path", "file_path", "filePath")

/** A URL is never a path, so URLs are cut out of the text before paths are searched. */
private val URL_TOKEN = Regex("""https?://[A-Za-z0-9\-._~:/?#@!$&*+,;=%]+""")

/**
 * File-name tokens: an absolute/`~`/`./` path, or a relative path that keeps a directory.
 * The extension must start with a letter, so `2024/03.15` stays text instead of becoming a link.
 */
private val PATH_TOKEN = Regex(
    """(?:~|\.{0,2})?/(?:[\w.@~+-]+/)*[\w.@~+-]+\.[A-Za-z][A-Za-z0-9]{0,7}""" +
        """|(?:[\w.@~+-]+/)+[\w.@~+-]+\.[A-Za-z][A-Za-z0-9]{0,7}""",
)

private fun trimToken(raw: String): String = raw.trimEnd('.', ',', ':', ';', '!', '?', '\'', '"', '`')

private fun argumentsObject(item: LiveTimelineItem): JsonObject? {
    val raw = item.toolArgs?.trim().orEmpty()
    if (raw.isEmpty() || !raw.startsWith("{")) return null
    return runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
}

private fun JsonObject.value(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

/** The path this step was pointed at, if any; null for a command-only call or an unloaded record. */
internal fun toolPathArgument(item: LiveTimelineItem): String? {
    if (item.toolArgsOmitted) return null
    val args = argumentsObject(item) ?: return null
    return PATH_ARG_KEYS.firstNotNullOfOrNull { args.value(it) }
}

/** `http(s)` links found in [text], in order, without duplicates. */
internal fun urlsInText(text: String, limit: Int = MAX_LINKS): List<String> {
    if (text.isBlank() || limit <= 0) return emptyList()
    return URL_TOKEN.findAll(text)
        .map { trimToken(it.value) }
        .filter { it.length > 8 && it.substringAfter("://", "").length > 1 }
        .distinct()
        .take(limit)
        .toList()
}

/** File paths found in [text], in order, without duplicates and without any URL inside them. */
internal fun pathsInText(text: String, limit: Int = MAX_LINKS): List<String> {
    if (text.isBlank() || limit <= 0) return emptyList()
    return PATH_TOKEN.findAll(URL_TOKEN.replace(text, " "))
        .map { trimToken(it.value) }
        .filter { it.length > 3 && !it.contains("://") && !it.startsWith("//") }
        .distinct()
        .take(limit)
        .toList()
}

/**
 * Every link the detail dialog may offer for one step: the tool's own path argument first, then
 * anything explicitly named in the arguments or the output.
 *
 * Omitted (compact sync) bodies are skipped — the dialog already says they are not loaded, and
 * guessing from a partial record is exactly what this must not do.
 */
internal fun stepDetailLinks(item: LiveTimelineItem): List<StepDetailLink> {
    val args = if (item.toolArgsOmitted) "" else item.toolArgs.orEmpty()
    val output = if (item.toolOutputOmitted) "" else item.text.orEmpty()
    val links = LinkedHashSet<StepDetailLink>()

    toolPathArgument(item)?.takeIf { !it.contains("://") }?.let { path ->
        links += StepDetailLink(label = path, target = path, url = false)
    }
    pathsInText(args).forEach { links += StepDetailLink(it, it, url = false) }
    pathsInText(output).forEach { links += StepDetailLink(it, it, url = false) }
    urlsInText(args).forEach { links += StepDetailLink(it, it, url = true) }
    urlsInText(output).forEach { links += StepDetailLink(it, it, url = true) }
    return links.toList()
}