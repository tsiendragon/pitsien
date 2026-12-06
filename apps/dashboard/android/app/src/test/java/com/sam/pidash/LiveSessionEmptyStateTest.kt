package com.sam.pidash

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.unit.dp
import com.sam.pidash.ui.live.LiveCachePendingTag
import com.sam.pidash.ui.live.LiveFirstSyncTag
import com.sam.pidash.ui.live.LiveNoMessagesTag
import com.sam.pidash.ui.live.LiveTranscriptEmpty
import com.sam.pidash.ui.live.LiveTranscriptEmptyState
import com.sam.pidash.ui.live.liveCacheSyncFailureBanner
import com.sam.pidash.ui.live.liveTranscriptEmptyState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Which wait the empty transcript shows (docs/startup-cache-result.md). A cold session reads
 * the local snapshot first, so it must not present that read as the slow first server sync.
 */
@RunWith(AndroidJUnit4::class)
class LiveSessionEmptyStateTest {

    @get:Rule val compose = createComposeRule()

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

    // The screen branch and the repository flag are wired together; nothing above proves it.
    // Reading the flag without using it left the placeholder as dead code once already.
    @Test fun theScreenCollectsTheRepositoryCacheFlag() {
        val screen = File("src/main/java/com/sam/pidash/ui/live/LiveSessionScreen.kt").readText()
        assertTrue(
            "the screen must collect live.cacheLoading",
            screen.contains("live.cacheLoading.collectAsState()"),
        )
        assertTrue(
            "the empty state must be chosen, not a bare detail == null check",
            screen.contains("liveTranscriptEmptyState("),
        )
        assertTrue(
            "the cached-snapshot failure must be named",
            screen.contains("liveCacheSyncFailureBanner("),
        )
    }

    @Test fun theRepositoryFlagCoversTheWholeDiskRead() {
        // Set before the launch and cleared in `finally`, so a missing cache entry cannot leave
        // the placeholder spinning forever.
        val repo = File("src/main/java/com/sam/pidash/data/repo/LivePiRepository.kt").readText()
        val read = repo.substringAfter("private fun loadCachedDetail")
            .substringBefore("private fun cachedSnapshotStillMatches")
        assertTrue("the flag is raised before the async read",
            read.indexOf("_cacheLoading.value = _cacheLoading.value + key") < read.indexOf("scope.launch"))
        assertTrue("the flag is cleared unconditionally",
            read.contains("} finally {") && read.contains("_cacheLoading.value = _cacheLoading.value - key"))
        assertTrue("focus starts the cached read", repo.contains("loadCachedDetail(key)"))
    }

    @Test fun theCachePendingBranchShowsNoSpinner() {
        compose.setContent { LiveTranscriptEmpty(LiveTranscriptEmptyState.CachePending, 400.dp) }
        compose.onNodeWithTag(LiveCachePendingTag).assertIsDisplayed()
        compose.onNodeWithText("正在读取本机缓存…").assertIsDisplayed()
        // The local read must not borrow the first-sync wording or its spinner.
        compose.onNodeWithText("首次打开需要拉取完整记录，稍等片刻。").assertDoesNotExist()
        compose.onNodeWithText("正在同步会话详情…").assertDoesNotExist()
        compose.onAllNodes(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertCountEquals(0)
    }

    @Test fun theFirstSyncBranchKeepsTheSpinnerAndSaysItNeedsTheNetwork() {
        compose.setContent { LiveTranscriptEmpty(LiveTranscriptEmptyState.FirstSync, 400.dp) }
        compose.onNodeWithTag(LiveFirstSyncTag).assertIsDisplayed()
        compose.onNodeWithText("正在同步会话详情…").assertIsDisplayed()
        compose.onNodeWithText("首次打开需要拉取完整记录，稍等片刻。").assertIsDisplayed()
    }

    @Test fun anEmptySyncedSessionPromisesNoWait() {
        compose.setContent { LiveTranscriptEmpty(LiveTranscriptEmptyState.NoMessages, 400.dp) }
        compose.onNodeWithTag(LiveNoMessagesTag).assertIsDisplayed()
        compose.onNodeWithText("这段会话还没有消息。").assertIsDisplayed()
        compose.onNodeWithText("正在读取本机缓存…").assertDoesNotExist()
        compose.onNodeWithText("正在同步会话详情…").assertDoesNotExist()
    }
}