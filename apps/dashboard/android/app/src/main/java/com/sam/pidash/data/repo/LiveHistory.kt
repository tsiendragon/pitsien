package com.sam.pidash.data.repo

import com.sam.pidash.domain.model.LiveDetail
import com.sam.pidash.domain.model.LiveEntryPage
import com.sam.pidash.domain.model.MAX_TRANSCRIPT_ENTRIES
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Identity of one raw transcript entry, as the server gives it — never derived from position.
 *
 * The snapshot window and an older page come from the same retained array, so the only safe way
 * to tell "this entry is already loaded" from "this is the same text twice" is the id the server
 * assigns: the persisted message entry id, the streaming message id, the tool call id or the
 * feature snapshot's feature name. An entry whose type carries none of them gets no identity and
 * is therefore never deduplicated; that is deliberate, because two identical `turn_start`
 * rows are legitimate and dropping one would lose real history.
 */
internal fun liveEntryIdentity(entry: JsonElement): String? {
    val obj = entry as? JsonObject ?: return null
    val type = obj.text("type") ?: return null
    val data = obj["data"] as? JsonObject
    if (type == "message") return obj.text("id")?.let { "entry:$it" }
    data?.text("entryId")?.let { return "entry:$it" }
    when (type) {
        "message_start", "message_update", "message_end" ->
            (data?.text("messageId") ?: data?.obj("message")?.text("responseId"))
                ?.let { return "stream:$it" }
        "tool_execution_start", "tool_execution_update", "tool_execution_end" ->
            data?.text("toolCallId")?.let { return "tool:$it" }
        "live_feature_snapshot" -> data?.text("feature")?.let { return "feature:$it" }
    }
    // Sequence 0 is the "not assigned yet" placeholder some rows carry, so it identifies nothing.
    val sequence = obj["sequence"]?.jsonPrimitive?.contentOrNull ?: data?.text("sequence")
    return sequence?.toLongOrNull()?.takeIf { it > 0 }?.let { "event:$type:$it" }
}

private fun JsonObject.text(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

/**
 * Older retained entries that the snapshot window did not include.
 *
 * The server keeps at most `maxTimelineEntries` rows and the snapshot carries only the newest
 * window, so `totalEntries - entries.size - loadedOlder` is exactly the number of rows the
 * reader could still load. Zero or less means the retained start has been reached.
 */
internal fun historyCursor(tail: LiveDetail, loadedOlder: Int): Int? {
    if (tail.totalEntries <= 0) return null
    return (tail.totalEntries - tail.entries.size - loadedOlder).takeIf { it > 0 }
}

/** Next cursor from one page; a page that reports no `nextBefore` has reached the start. */
internal fun nextHistoryCursor(page: LiveEntryPage): Int? =
    page.nextBefore?.takeIf { it > 0 }?.takeIf { page.hasMore }

/**
 * The published transcript: older loaded entries in front of the authoritative live window.
 *
 * `totalEntries` stays the server's count, so `entriesTruncated` keeps meaning "the server still
 * retains rows this transcript does not contain" — whether they were never fetched or were cut
 * locally. That is the one rule the cache and the UI both read.
 */
internal fun composeTranscript(tail: LiveDetail, older: List<JsonElement>): LiveDetail {
    if (older.isEmpty()) return tail.copy(entriesTruncated = olderRetained(tail, tail.entries.size))
    val entries = older + tail.entries
    return tail.copy(
        entries = entries,
        totalEntries = maxOf(tail.totalEntries, entries.size),
        entriesTruncated = olderRetained(tail, entries.size),
    )
}

private fun olderRetained(tail: LiveDetail, loaded: Int): Boolean =
    if (tail.totalEntries > 0) tail.totalEntries > loaded else tail.entriesTruncated

/**
 * Prepend one older page, dropping entries this transcript already holds.
 *
 * Pages are fetched by cursor, so they normally do not overlap; the identity check only removes
 * the boundary row a resync can repeat. Order inside the page is preserved, and rows without a
 * stable identity are kept as they are. The page itself is cut to the local ceiling from the
 * front first, so one oversized page can never push the transcript past what is kept.
 */
internal fun prependOlder(loaded: List<JsonElement>, page: List<JsonElement>): List<JsonElement> {
    if (page.isEmpty()) return loaded
    val known = HashSet<String>(loaded.size)
    loaded.forEach { entry -> liveEntryIdentity(entry)?.let(known::add) }
    val oldest = page.takeLast(MAX_TRANSCRIPT_ENTRIES)
    val fresh = ArrayList<JsonElement>(oldest.size)
    oldest.forEach { entry ->
        val identity = liveEntryIdentity(entry)
        if (identity == null || known.add(identity)) fresh += entry
    }
    return if (fresh.isEmpty()) loaded else fresh + loaded
}

/**
 * What of the already loaded transcript survives an authoritative window, or null when the
 * window cannot be anchored in it.
 *
 * The newest window always restates the entries it covers, so the result is exactly the loaded
 * rows *before* the earliest row the window repeats. When no loaded row appears in the window at
 * all the two lists cannot be proven contiguous (retention eviction, a reconnect that rebuilt the
 * timeline, or more than a window of new entries in one step); the caller then drops the old rows
 * instead of rendering a list with a hole in it.
 */
internal fun rebaseHistory(loaded: List<JsonElement>, window: List<JsonElement>): List<JsonElement>? {
    if (loaded.isEmpty()) return emptyList()
    if (window.isEmpty()) return loaded
    val positions = HashMap<String, Int>(loaded.size)
    loaded.forEachIndexed { index, entry -> liveEntryIdentity(entry)?.let { positions[it] = index } }
    for (entry in window) {
        val identity = liveEntryIdentity(entry) ?: continue
        val index = positions[identity] ?: continue
        return loaded.subList(0, index).toList()
    }
    return null
}

/**
 * Paging state of one transcript. Published per [com.sam.pidash.domain.model.SessionKey] so a
 * second session's spinner or retry never appears under another session's header.
 */
data class LiveHistoryState(
    /** A page request is in flight; the button shows a spinner and ignores taps. */
    val loading: Boolean = false,
    /** Last failure text, shown next to a retry action. */
    val error: String? = null,
    /** The server still retains rows older than the earliest loaded one. */
    val hasMore: Boolean = false,
    /** Accepted pages for this session identity; zero for a freshly synced transcript. */
    val pages: Int = 0,
    /** Local in-memory ceiling reached; further pages are refused rather than leaving a hole. */
    val capped: Boolean = false,
    /** Older rows this transcript had were dropped by a resync; history is not continuous. */
    val dropped: Boolean = false,
) {
    /** True when tapping the header may fetch another page. */
    val canLoad: Boolean get() = hasMore && !loading && !capped
}