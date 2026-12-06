package com.sam.pidash.ui.live

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Spacing

/**
 * The transcript's empty state (docs/startup-cache-result.md).
 *
 * A session opened cold has two different waits and they must not look alike: reading the
 * encrypted local snapshot (fast, local, usually yields content) and the first server sync
 * (network, may be slow). The first one gets a quiet placeholder; only the second keeps the
 * full-screen spinner. Everything here is derived from plain values so the choice is testable
 * without a Compose harness.
 */

/** Which wait the empty transcript is in, or that there is nothing left to wait for. */
internal enum class LiveTranscriptEmptyState { CachePending, FirstSync, NoMessages }

/** The header line above the empty transcript; `null` when the transcript has content. */
internal fun liveTranscriptEmptyState(
    hasDetail: Boolean,
    cacheLoading: Boolean,
    visibleRows: Int,
): LiveTranscriptEmptyState? = when {
    // The state only describes an empty transcript; rendered rows always win over it.
    visibleRows > 0 -> null
    hasDetail -> LiveTranscriptEmptyState.NoMessages
    cacheLoading -> LiveTranscriptEmptyState.CachePending
    else -> LiveTranscriptEmptyState.FirstSync
}

internal const val LiveCachePendingTag = "live-cache-pending"

/**
 * The startup banner: a disk snapshot exists on screen but the server has not replaced it yet.
 * Only shown when the last sync also failed, so a healthy reconnect keeps today's quiet line.
 */
internal fun liveCacheSyncFailureBanner(
    hasCachedSnapshot: Boolean,
    error: String?,
): String? = if (hasCachedSnapshot && error != null) "同步失败，显示本机缓存" else null

/** Quiet local-read placeholder: no spinner, no timing claim, one line. */
@Composable
internal fun LiveCachePendingPlaceholder(maxHeight: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .heightIn(min = maxHeight)
            .testTag(LiveCachePendingTag)
            .semantics { contentDescription = "正在读取本机缓存" },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.padding(Spacing.md),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            Text(
                "正在读取本机缓存…",
                style = PiType.footnote,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

internal const val LiveFirstSyncTag = "live-first-sync"

/**
 * The empty transcript, one branch per wait.
 *
 * `CachePending` is a local disk read that usually yields content, so it gets no spinner and no
 * "first open" claim; `FirstSync` is the network wait that can be slow; `NoMessages` is a session
 * that really is empty. Kept as one composable so each branch is exercised directly.
 */
@Composable
internal fun LiveTranscriptEmpty(state: LiveTranscriptEmptyState, maxHeight: Dp, modifier: Modifier = Modifier) {
    if (state == LiveTranscriptEmptyState.CachePending) {
        LiveCachePendingPlaceholder(maxHeight, modifier)
        return
    }
    val firstSync = state == LiveTranscriptEmptyState.FirstSync
    Box(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .heightIn(min = maxHeight)
            .testTag(if (firstSync) LiveFirstSyncTag else LiveNoMessagesTag),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            if (firstSync) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Text(
                if (firstSync) "正在同步会话详情…" else "这段会话还没有消息。",
                style = PiType.footnote,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                if (firstSync) "首次打开需要拉取完整记录，稍等片刻。" else "在下方输入框发一条消息即可开始。",
                style = PiType.caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

internal const val LiveNoMessagesTag = "live-no-messages"