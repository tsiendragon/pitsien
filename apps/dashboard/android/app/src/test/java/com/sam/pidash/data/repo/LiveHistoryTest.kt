package com.sam.pidash.data.repo

import com.sam.pidash.domain.model.LiveDetail
import com.sam.pidash.domain.model.LiveEntryPage
import com.sam.pidash.domain.model.LiveSummary
import com.sam.pidash.domain.model.MAX_TRANSCRIPT_ENTRIES
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure rules behind "load older": entry identity, cursor arithmetic, prepend dedupe, rebase
 * continuity and the local ceiling. No repository, no network, no Android runtime.
 */
class LiveHistoryTest {

    /* ---------------------------------------------------------------- identity */

    @Test fun entryIdentityComesFromTheServerIdNotFromPosition() {
        assertEquals("entry:m1", liveEntryIdentity(message("m1")))
        assertEquals("entry:e1", liveEntryIdentity(buildJsonObject {
            put("type", "message_end"); put("data", buildJsonObject { put("entryId", "e1") })
        }))
        assertEquals("stream:s1", liveEntryIdentity(buildJsonObject {
            put("type", "message_update"); put("data", buildJsonObject { put("messageId", "s1") })
        }))
        assertEquals("stream:r1", liveEntryIdentity(buildJsonObject {
            put("type", "message_start"); put("data", buildJsonObject {
                put("message", buildJsonObject { put("responseId", "r1") })
            })
        }))
        assertEquals("tool:t1", liveEntryIdentity(buildJsonObject {
            put("type", "tool_execution_start"); put("data", buildJsonObject { put("toolCallId", "t1") })
        }))
        assertEquals("feature:f1", liveEntryIdentity(buildJsonObject {
            put("type", "live_feature_snapshot"); put("data", buildJsonObject { put("feature", "f1") })
        }))
        assertEquals("event:turn_start:7", liveEntryIdentity(turnStart(7)))
    }

    @Test fun rowsWithoutAServerIdHaveNoIdentityAndAreNeverDeduplicated() {
        assertNull(liveEntryIdentity(buildJsonObject { put("type", "turn_start") }))
        assertNull(liveEntryIdentity(turnStartWith(sequence = 0)))
        assertNull(liveEntryIdentity(JsonPrimitive("not an entry")))
        // Two anonymous turn_start rows are both real history: neither is dropped.
        val loaded = prependOlder(listOf(turnStartWith()), listOf(turnStartWith()))
        assertEquals(listOf("turn_start", "turn_start"), loaded.map { it.type() })
    }

    /* ------------------------------------------------------------------ cursor */

    @Test fun cursorIsTheRetainedRowsNeitherTheWindowNorTheLoadedPagesCover() {
        val tail = detail(entries = 4, totalEntries = 10)
        assertEquals(6, historyCursor(tail, loadedOlder = 0))
        assertEquals(2, historyCursor(tail, loadedOlder = 4))
        assertNull(historyCursor(tail, loadedOlder = 6))
        assertNull(historyCursor(tail, loadedOlder = 9))
    }

    @Test fun olderServerThatDoesNotReportATotalHasNoCursor() {
        assertNull(historyCursor(detail(entries = 4, totalEntries = 0), loadedOlder = 0))
        assertNull(historyCursor(detail(entries = 4, totalEntries = -1), loadedOlder = 0))
    }

    @Test fun nextCursorComesOnlyFromAPageThatStillHasMore() {
        assertEquals(15, nextHistoryCursor(LiveEntryPage(hasMore = true, nextBefore = 15)))
        assertNull(nextHistoryCursor(LiveEntryPage(hasMore = false, nextBefore = 15)))
        assertNull(nextHistoryCursor(LiveEntryPage(hasMore = true, nextBefore = 0)))
        assertNull(nextHistoryCursor(LiveEntryPage(hasMore = true, nextBefore = null)))
        assertNull(nextHistoryCursor(LiveEntryPage()))
    }

    /* ----------------------------------------------------------------- prepend */

    @Test fun anOlderPageIsPrependedInFrontOfTheLiveWindow() {
        val loaded = prependOlder(listOf(message("w1"), message("w2")), listOf(message("o1"), message("o2")))
        assertEquals(listOf("o1", "o2", "w1", "w2"), loaded.ids())
    }

    @Test fun aPageThatRepeatsTheBoundaryRowIsDeduplicatedOnce() {
        val loaded = prependOlder(
            listOf(message("w1"), message("w2")),
            listOf(message("o1"), message("w1")),
        )
        assertEquals(listOf("o1", "w1", "w2"), loaded.ids())
    }

    @Test fun duplicatesInsideOnePageAreCollapsedAndOrderIsKept() {
        val loaded = prependOlder(
            listOf(message("w1")),
            listOf(message("o2"), message("o1"), message("o2"), message("o1")),
        )
        assertEquals(listOf("o2", "o1", "w1"), loaded.ids())
    }

    @Test fun aFullyDuplicatedPageLeavesTheTranscriptUntouched() {
        val loaded = listOf(message("w1"), message("w2"))
        assertTrue(prependOlder(loaded, listOf(message("w2"), message("w1"))) === loaded)
        assertTrue(prependOlder(loaded, emptyList()) === loaded)
    }

    @Test fun streamAndToolRowsAcrossTheBoundaryUseTheirOwnIds() {
        val loaded = listOf(stream("s1"), tool("t1"))
        val page = listOf(tool("t0"), stream("s1"))
        assertEquals(listOf("tool:t0", "stream:s1", "tool:t1"), prependOlder(loaded, page).map { liveEntryIdentity(it) })
    }

    /* ------------------------------------------------------------ composition */

    @Test fun anEmptyOlderListStillAdmitsThatTheServerRetainsMore() {
        val truncated = composeTranscript(detail(entries = 4, totalEntries = 10), emptyList())
        assertEquals(4, truncated.entries.size)
        assertTrue(truncated.entriesTruncated)

        val complete = composeTranscript(detail(entries = 4, totalEntries = 4), emptyList())
        assertFalse(complete.entriesTruncated)
    }

    @Test fun prependingKeepsTheServerTotalSoTruncationStaysHonest() {
        val tail = detail(entries = 2, totalEntries = 10)
        val published = composeTranscript(tail, listOf(message("o1"), message("o2"), message("o3")))
        assertEquals(listOf("o1", "o2", "o3", "w1", "w2"), published.entries.ids())
        assertEquals(10, published.totalEntries)
        assertTrue(published.entriesTruncated)
    }

    @Test fun anOlderServerWithoutATotalFallsBackToItsOwnTruncationFlag() {
        val tail = detail(entries = 2, totalEntries = 0).copy(entriesTruncated = true)
        val published = composeTranscript(tail, listOf(message("o1")))
        assertEquals(3, published.entries.size)
        assertTrue(published.entriesTruncated)
    }

    /* ------------------------------------------------------------------ rebase */

    @Test fun aContiguousWindowKeepsEveryRowBeforeItsEarliestRepeat() {
        val loaded = listOf(message("o1"), message("o2"), message("w1"), message("w2"))
        val window = listOf(message("w1"), message("w2"), message("w3"))
        assertEquals(listOf("o1", "o2"), rebaseHistory(loaded, window)!!.ids())
    }

    @Test fun aWindowThatOnlyRepeatsTheNewestRowKeepsAllOlderRows() {
        val loaded = listOf(message("o1"), message("o2"))
        val window = listOf(message("o2"), message("w1"))
        assertEquals(listOf("o1"), rebaseHistory(loaded, window)!!.ids())
    }

    @Test fun aDiscontinuousWindowReportsThatTheOldRowsCannotBeAnchored() {
        // Retention evicted the boundary: the window repeats nothing this transcript holds.
        assertNull(rebaseHistory(listOf(message("o1"), message("o2")), listOf(message("w9"))))
        // Rows without an id cannot anchor either, so the caller must drop instead of holing.
        assertNull(rebaseHistory(listOf(message("o1"), turnStartWith()), listOf(turnStartWith(), message("w1"))))
    }

    @Test fun rebaseHandlesTheEmptySidesWithoutGuessing() {
        assertEquals(emptyList<JsonElement>(), rebaseHistory(emptyList(), listOf(message("w1"))))
        val loaded = listOf(message("o1"))
        assertTrue(rebaseHistory(loaded, emptyList()) === loaded)
    }

    /* ------------------------------------------------------------- local ceiling */

    @Test fun pagesBeyondTheLocalCeilingDropTheOldestRowsAndReportTheCut() {
        val window = (1..3).map { message("w$it") }
        val page = (1..MAX_TRANSCRIPT_ENTRIES + 500).map { message("o$it") }
        val merged = prependOlder(window, page)
        assertEquals(MAX_TRANSCRIPT_ENTRIES + 3, merged.size)

        // Exactly the repository's rule: keep the newest rows, then flag the cut.
        val rows = merged.takeLast(MAX_TRANSCRIPT_ENTRIES)
        val capped = rows.size < merged.size || rows.size >= MAX_TRANSCRIPT_ENTRIES
        val state = (LiveHistoryState(hasMore = false, pages = 1).copy(capped = capped))

        assertEquals(MAX_TRANSCRIPT_ENTRIES, rows.size)
        assertEquals("o504", rows.first().id())
        assertEquals("w3", rows.last().id())
        assertTrue(state.capped)
        assertFalse(state.canLoad)
    }

    @Test fun appendingAFullWindowToAFullTranscriptStillUsesTheAgreedCeiling() {
        // The newest window (w1..w2) must survive any local cut: only the oldest rows go.
        val window = detail(entries = 2, totalEntries = MAX_TRANSCRIPT_ENTRIES + 2)
        val full = (1..MAX_TRANSCRIPT_ENTRIES).map { message("e$it") }
        val published = composeTranscript(window, full)
        assertEquals(MAX_TRANSCRIPT_ENTRIES + 2, published.totalEntries)
        assertEquals("w2", published.entries.last().id())
        val rows = published.entries.takeLast(MAX_TRANSCRIPT_ENTRIES)
        assertEquals(MAX_TRANSCRIPT_ENTRIES, rows.size)
        assertEquals("e$MAX_TRANSCRIPT_ENTRIES", rows.dropLast(2).last().id())
        assertEquals(listOf("w1", "w2"), rows.takeLast(2).ids())
        assertEquals("e3", rows.first().id())
        assertTrue(published.totalEntries > rows.size)
    }

    @Test fun canLoadOnlyWhenRowsRemainAndNothingIsInFlight() {
        assertTrue(LiveHistoryState(hasMore = true).canLoad)
        assertFalse(LiveHistoryState(hasMore = true, loading = true).canLoad)
        assertFalse(LiveHistoryState(hasMore = true, capped = true).canLoad)
        assertFalse(LiveHistoryState(hasMore = false).canLoad)
    }

    /* ---------------------------------------------------------------- fixtures */

    private fun detail(entries: Int, totalEntries: Int) = LiveDetail(
        summary = LiveSummary(processInstanceId = process, sessionId = "session-fixture", cwd = "/fixture"),
        entries = (1..entries).map { message("w$it") },
        totalEntries = totalEntries,
        entriesTruncated = totalEntries > entries,
    )

    private fun message(id: String) = buildJsonObject { put("type", "message"); put("id", id) }
    private fun stream(id: String) = buildJsonObject {
        put("type", "message_end"); put("data", buildJsonObject { put("messageId", id) })
    }
    private fun tool(id: String) = buildJsonObject {
        put("type", "tool_execution_end"); put("data", buildJsonObject { put("toolCallId", id) })
    }
    private fun turnStart(sequence: Long) = buildJsonObject {
        put("type", "turn_start"); put("sequence", JsonPrimitive(sequence))
    }
    private fun turnStartWith(sequence: Int? = null) = buildJsonObject {
        put("type", "turn_start")
        if (sequence != null) put("sequence", JsonPrimitive(sequence))
    }

    private fun List<*>.ids() = map { ((it as JsonObject)["id"]!!).toString().trim('"') }
    private fun JsonElement.id() = (this as JsonObject)["id"]!!.toString().trim('"')
    private fun JsonElement.type() = (this as JsonObject)["type"]!!.toString().trim('"')

    private companion object {
        const val process = "process-fixture"
    }
}