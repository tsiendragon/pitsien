package com.sam.pidash

import com.sam.pidash.ui.live.LiveTranscriptEmptyState
import com.sam.pidash.ui.live.liveCacheSyncFailureBanner
import com.sam.pidash.ui.live.liveTranscriptEmptyState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Which wait the empty transcript shows (docs/startup-cache-result.md). A cold session reads
 * the local snapshot first, so it must not present that read as the slow first server sync.
 */
class LiveSessionEmptyStateTest {

    @Test fun noDetailWhileCacheLoadsIsTheQuietLocalPlaceholder() {
        assertEquals(
            LiveTranscriptEmptyState.CachePending,
            liveTranscriptEmptyState(hasDetail = false, cacheLoading = true, visibleRows = 0),
        )
    }

    @Test fun noDetailAfterAnEmptyCacheFallsBackToFirstSync() {
        assertEquals(
            LiveTranscriptEmptyState.FirstSync,
            liveTranscriptEmptyState(hasDetail = false, cacheLoading = false, visibleRows = 0),
        )
    }

    @Test fun aSyncedEmptySessionSaysItHasNoMessages() {
        assertEquals(
            LiveTranscriptEmptyState.NoMessages,
            liveTranscriptEmptyState(hasDetail = true, cacheLoading = false, visibleRows = 0),
        )
    }

    @Test fun aPendingReadNeverReplacesVisibleRows() {
        // A snapshot that already rendered rows keeps the transcript; the placeholder is not a
        // state the screen can return to once content exists.
        assertNull(liveTranscriptEmptyState(hasDetail = true, cacheLoading = true, visibleRows = 12))
        assertNull(liveTranscriptEmptyState(hasDetail = false, cacheLoading = true, visibleRows = 12))
    }

    @Test fun syncFailureIsNamedOnlyWhenACachedSnapshotIsOnScreen() {
        assertEquals("同步失败，显示本机缓存", liveCacheSyncFailureBanner(hasCachedSnapshot = true, error = "connection reset"))
        assertNull(liveCacheSyncFailureBanner(hasCachedSnapshot = true, error = null))
        assertNull(liveCacheSyncFailureBanner(hasCachedSnapshot = false, error = "connection reset"))
    }
}