// Pure click-to-talk and hold gesture decisions, independent of Compose and Android UI.

package com.sam.pidash.ui.live

const val TAP_TIMEOUT_MS = 150L
const val LOCK_UP_DP = 30f
const val CANCEL_LEFT_DP = 80f

sealed interface VoiceHoldAction {
    data object Ignore : VoiceHoldAction
    data object StartListening : VoiceHoldAction
    data object LockedHandsFree : VoiceHoldAction
    data object Cancelled : VoiceHoldAction
    data object StopAndCommit : VoiceHoldAction
}

/** Resolves one hold gesture from its duration, offset and hands-free state. */
fun resolveVoiceHoldAction(
    pressDurationMs: Long,
    horizontalOffsetPx: Float,
    verticalOffsetPx: Float,
    isLocked: Boolean,
    dpPerPx: Float,
): VoiceHoldAction = when {
    -horizontalOffsetPx * dpPerPx >= CANCEL_LEFT_DP -> VoiceHoldAction.Cancelled
    -verticalOffsetPx * dpPerPx >= LOCK_UP_DP && !isLocked -> VoiceHoldAction.LockedHandsFree
    isLocked -> VoiceHoldAction.StopAndCommit
    pressDurationMs < TAP_TIMEOUT_MS -> VoiceHoldAction.StartListening
    else -> VoiceHoldAction.StopAndCommit
}
