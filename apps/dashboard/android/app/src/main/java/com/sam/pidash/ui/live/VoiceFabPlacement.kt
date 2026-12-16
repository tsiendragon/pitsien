// Pure normalized position math for the one-handed voice FAB.

package com.sam.pidash.ui.live

import com.sam.pidash.data.local.VoiceHand

data class VoiceFabPosition(val x: Float, val y: Float)

/** Safe fallback for invalid normalized coordinates and a disabled hand selection. */
val DEFAULT_VOICE_FAB_POSITION = VoiceFabPosition(0.5f, 0.5f)

/** Returns a normalized position, replacing NaN coordinates with the safe fallback. */
fun clampVoiceFabPosition(x: Float, y: Float): VoiceFabPosition = VoiceFabPosition(
    x = if (x.isNaN()) DEFAULT_VOICE_FAB_POSITION.x else x.coerceIn(0f, 1f),
    y = if (y.isNaN()) DEFAULT_VOICE_FAB_POSITION.y else y.coerceIn(0f, 1f),
)

/** Returns the default bottom-corner position for the selected hand. */
fun defaultVoiceFabPosition(hand: VoiceHand): VoiceFabPosition = when (hand) {
    VoiceHand.LEFT -> VoiceFabPosition(0f, 1f)
    VoiceHand.RIGHT -> VoiceFabPosition(1f, 1f)
    VoiceHand.OFF -> DEFAULT_VOICE_FAB_POSITION
}

/** Maps a normalized position to the FAB's top-left offset while preserving its inset. */
fun voiceFabOffsetPx(
    position: VoiceFabPosition,
    containerWidthPx: Int,
    containerHeightPx: Int,
    fabSizePx: Float,
    insetPx: Float,
): Pair<Float, Float> {
    val clamped = clampVoiceFabPosition(position.x, position.y)
    val availableWidth = (containerWidthPx - fabSizePx - 2 * insetPx).coerceAtLeast(0f)
    val availableHeight = (containerHeightPx - fabSizePx - 2 * insetPx).coerceAtLeast(0f)
    return insetPx + clamped.x * availableWidth to insetPx + clamped.y * availableHeight
}
