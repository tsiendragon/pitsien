package com.sam.pidash

import com.sam.pidash.ui.live.VoiceHoldAction
import com.sam.pidash.ui.live.resolveVoiceHoldAction
import org.junit.Assert.assertEquals
import org.junit.Test

/** Boundary and priority checks for the click-to-talk and hold gesture state machine. */
class VoiceHoldGestureTest {
    private fun action(
        pressDurationMs: Long = 500,
        horizontalOffsetPx: Float = 0f,
        verticalOffsetPx: Float = 0f,
        isLocked: Boolean = false,
    ) = resolveVoiceHoldAction(
        pressDurationMs = pressDurationMs,
        horizontalOffsetPx = horizontalOffsetPx,
        verticalOffsetPx = verticalOffsetPx,
        isLocked = isLocked,
        dpPerPx = 1f,
    )

    @Test fun releasingBefore150MsStartsListening() {
        assertEquals(VoiceHoldAction.StartListening, action(pressDurationMs = 149))
    }

    @Test fun holdingFor150MsCommitsOnRelease() {
        assertEquals(VoiceHoldAction.StopAndCommit, action(pressDurationMs = 150))
    }

    @Test fun movingUp29DpDoesNotLockHandsFree() {
        assertEquals(VoiceHoldAction.StopAndCommit, action(verticalOffsetPx = -29f))
    }

    @Test fun movingUp30DpLocksHandsFree() {
        assertEquals(VoiceHoldAction.LockedHandsFree, action(verticalOffsetPx = -30f))
    }

    @Test fun movingLeft79DpDoesNotCancel() {
        assertEquals(VoiceHoldAction.StopAndCommit, action(horizontalOffsetPx = -79f))
    }

    @Test fun movingLeft80DpCancels() {
        assertEquals(VoiceHoldAction.Cancelled, action(horizontalOffsetPx = -80f))
    }

    @Test fun releasingAfterLockingCommits() {
        assertEquals(VoiceHoldAction.StopAndCommit, action(isLocked = true))
    }

    @Test fun movingLeftAfterLockingCancels() {
        assertEquals(
            VoiceHoldAction.Cancelled,
            action(horizontalOffsetPx = -80f, verticalOffsetPx = -30f, isLocked = true),
        )
    }

    @Test fun releasingWithoutMovementCommits() {
        assertEquals(VoiceHoldAction.StopAndCommit, action())
    }

    @Test fun pixelOffsetsUseTheCallerDensity() {
        assertEquals(
            VoiceHoldAction.Cancelled,
            resolveVoiceHoldAction(500, -40f, 0f, false, dpPerPx = 2f),
        )
        assertEquals(
            VoiceHoldAction.LockedHandsFree,
            resolveVoiceHoldAction(500, 0f, -15f, false, dpPerPx = 2f),
        )
    }
}
