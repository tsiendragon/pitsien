package com.sam.pidash

import com.sam.pidash.data.local.VoiceHand
import com.sam.pidash.ui.live.VoiceFabPosition
import com.sam.pidash.ui.live.clampVoiceFabPosition
import com.sam.pidash.ui.live.defaultVoiceFabPosition
import com.sam.pidash.ui.live.voiceFabOffsetPx
import org.junit.Assert.assertEquals
import org.junit.Test

/** Bounds and inset-aware offset calculations for the one-handed voice FAB. */
class VoiceFabPlacementTest {
    @Test fun clampKeepsCoordinatesInsideNormalizedBounds() {
        assertEquals(VoiceFabPosition(0f, 1f), clampVoiceFabPosition(-2f, 3f))
    }

    @Test fun clampReplacesNanCoordinatesWithTheDefault() {
        assertEquals(VoiceFabPosition(0.5f, 0f), clampVoiceFabPosition(Float.NaN, 0f))
    }

    @Test fun defaultsPlaceTheFabAtTheSelectedBottomCorner() {
        assertEquals(VoiceFabPosition(0f, 1f), defaultVoiceFabPosition(VoiceHand.LEFT))
        assertEquals(VoiceFabPosition(1f, 1f), defaultVoiceFabPosition(VoiceHand.RIGHT))
    }

    @Test fun offsetUsesNormalizedAvailableSpaceAndInsets() {
        assertEquals(
            72f to 128f,
            voiceFabOffsetPx(VoiceFabPosition(0.5f, 1f), 200, 200, 56f, 16f),
        )
    }

    @Test fun offsetClampsToInsetsWhenTheContainerIsSmallerThanTheFab() {
        assertEquals(
            16f to 16f,
            voiceFabOffsetPx(VoiceFabPosition(1f, 1f), 50, 40, 72f, 16f),
        )
    }
}
