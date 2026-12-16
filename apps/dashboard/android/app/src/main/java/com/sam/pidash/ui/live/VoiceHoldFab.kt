// One-handed hold-to-talk FAB; callers own positioning, recording and permissions.

package com.sam.pidash.ui.live

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.sam.pidash.data.local.VoiceHand
import com.sam.pidash.domain.model.VoiceInputPhase
import com.sam.pidash.ui.common.animatorsEnabled
import com.sam.pidash.ui.common.breathingAlpha
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal val VoiceFabAlphaSemantics = SemanticsPropertyKey<Float>("VoiceFabAlpha")

/** A 56 dp voice FAB with a 72 dp hit area and no recording-controller dependency. */
@Composable
internal fun VoiceHoldFab(
    phase: VoiceInputPhase,
    side: VoiceHand,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onCancel: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    testTag: String = "voice-hold-fab",
    onDrag: (Offset) -> Unit = {},
    onDragEnd: () -> Unit = {},
) {
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val dragThresholdPx = with(density) { 12.dp.toPx() }
    val voiceFabAlpha = when {
        !enabled -> VOICE_FAB_DISABLED_ALPHA
        phase == VoiceInputPhase.Idle -> VOICE_FAB_IDLE_ALPHA
        else -> VOICE_FAB_ACTIVE_ALPHA
    }
    val currentPhase by rememberUpdatedState(phase)
    val currentOnStart by rememberUpdatedState(onStart)
    val currentOnStop by rememberUpdatedState(onStop)
    val currentOnCancel by rememberUpdatedState(onCancel)
    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnDrag by rememberUpdatedState(onDrag)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)
    var locked by remember { mutableStateOf(false) }

    LaunchedEffect(phase) {
        if (phase == VoiceInputPhase.Idle || phase == VoiceInputPhase.Transcribing) locked = false
    }

    fun semanticClick() {
        when {
            !enabled -> currentOnClick()
            currentPhase == VoiceInputPhase.Connecting -> currentOnCancel()
            currentPhase == VoiceInputPhase.Transcribing -> currentOnClick()
            currentPhase == VoiceInputPhase.Idle -> {
                locked = true
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                currentOnClick()
            }
            currentPhase == VoiceInputPhase.Listening -> {
                locked = false
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                currentOnClick()
            }
        }
    }

    Box(
        modifier
            .size(VoiceFabSize + SpacingTouchPadding * 2)
            .testTag(testTag)
            .semantics {
                this[VoiceFabAlphaSemantics] = voiceFabAlpha
                contentDescription = voiceHoldDescription(currentPhase, side)
                // Unavailable ASR keeps a disabled appearance, but its click explains the reason.
                if (!enabled) disabled()
                onClick {
                    semanticClick()
                    true
                }
            }
            // Phase deliberately is not a key: onStart normally changes Idle to Connecting while
            // this pointer is still down, and that release must still stop, lock or cancel recording.
            .pointerInput(enabled) {
                coroutineScope {
                    awaitPointerEventScope {
                    while (true) {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (currentPhase == VoiceInputPhase.Transcribing) {
                            currentOnClick()
                            continue
                        }
                        val disabledIdle = !enabled && currentPhase == VoiceInputPhase.Idle
                        if (!enabled && !disabledIdle) {
                            currentOnClick()
                            continue
                        }
                        if (currentPhase == VoiceInputPhase.Connecting) {
                            currentOnCancel()
                            continue
                        }
                        val lockedTap = locked && currentPhase == VoiceInputPhase.Listening
                        if (currentPhase != VoiceInputPhase.Idle && !lockedTap) continue

                        val origin = down.position
                        var offset = Offset.Zero
                        var started = false
                        var dragging = false
                        var released = false
                        val holdTimer = if (lockedTap || disabledIdle) null else launch {
                            delay(TAP_TIMEOUT_MS)
                            val action = resolveVoiceHoldAction(
                                pressDurationMs = TAP_TIMEOUT_MS,
                                horizontalOffsetPx = offset.x,
                                verticalOffsetPx = offset.y,
                                isLocked = false,
                                dpPerPx = 1f / density.density,
                            )
                            if (!released && !started && !dragging && action != VoiceHoldAction.Ignore &&
                                action != VoiceHoldAction.Cancelled
                            ) {
                                started = true
                                if (action == VoiceHoldAction.LockedHandsFree) locked = true
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                currentOnStart()
                            }
                        }

                        var change: PointerInputChange = down
                        while (change.pressed) {
                            change = awaitPointerEvent().changes.first { it.id == down.id }
                            if (change.pressed) {
                                offset = change.position - origin
                                var beganDragging = false
                                if (!dragging && !started && !lockedTap && currentPhase == VoiceInputPhase.Idle &&
                                    change.uptimeMillis - down.uptimeMillis < TAP_TIMEOUT_MS &&
                                    offset.getDistance() >= dragThresholdPx
                                ) {
                                    dragging = true
                                    beganDragging = true
                                    holdTimer?.cancel()
                                    currentOnDrag(offset)
                                }
                                if (change.positionChange() != Offset.Zero) {
                                    if (dragging && !beganDragging) currentOnDrag(change.positionChange())
                                    change.consume()
                                }
                            }
                        }
                        released = true
                        holdTimer?.cancel()
                        offset = change.position - origin
                        if (dragging) {
                            currentOnDragEnd()
                            continue
                        }
                        if (!change.changedToUp()) continue

                        if (started || lockedTap) {
                            when (resolveVoiceHoldAction(
                                pressDurationMs = change.uptimeMillis - down.uptimeMillis,
                                horizontalOffsetPx = offset.x,
                                verticalOffsetPx = offset.y,
                                isLocked = lockedTap,
                                dpPerPx = 1f / density.density,
                            )) {
                                VoiceHoldAction.LockedHandsFree -> {
                                    locked = true
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                }
                                VoiceHoldAction.Cancelled -> {
                                    locked = false
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    currentOnCancel()
                                }
                                VoiceHoldAction.StopAndCommit -> {
                                    locked = false
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    currentOnStop()
                                }
                                VoiceHoldAction.Ignore, VoiceHoldAction.StartListening -> Unit
                            }
                        } else if (disabledIdle) {
                            currentOnClick()
                        } else {
                            when (resolveVoiceHoldAction(
                                pressDurationMs = change.uptimeMillis - down.uptimeMillis,
                                horizontalOffsetPx = offset.x,
                                verticalOffsetPx = offset.y,
                                isLocked = false,
                                dpPerPx = 1f / density.density,
                            )) {
                                VoiceHoldAction.StartListening, VoiceHoldAction.LockedHandsFree -> {
                                    locked = true
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    currentOnStart()
                                }
                                else -> haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }
                    }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (phase == VoiceInputPhase.Listening) VoicePulseRing()
        Surface(
            modifier = Modifier.size(VoiceFabSize).alpha(voiceFabAlpha),
            shape = CircleShape,
            color = if (phase == VoiceInputPhase.Listening) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
        ) {
            Box(contentAlignment = Alignment.Center) {
                when (phase) {
                    VoiceInputPhase.Idle -> MicGlyph(MaterialTheme.colorScheme.onSurfaceVariant)
                    VoiceInputPhase.Listening -> Box(
                        Modifier.size(18.dp).background(
                            MaterialTheme.colorScheme.error,
                            RoundedCornerShape(2.dp),
                        ),
                    )
                    VoiceInputPhase.Connecting, VoiceInputPhase.Transcribing -> CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

const val VOICE_FAB_IDLE_ALPHA = 0.62f
const val VOICE_FAB_ACTIVE_ALPHA = 0.92f
const val VOICE_FAB_DISABLED_ALPHA = 0.35f

private val VoiceFabSize = 56.dp
private val SpacingTouchPadding = 8.dp

private fun voiceHoldDescription(phase: VoiceInputPhase, side: VoiceHand): String {
    val description = when (phase) {
        VoiceInputPhase.Idle -> "开始语音输入，点击或按住说话"
        VoiceInputPhase.Listening -> "正在录音，点击结束"
        VoiceInputPhase.Connecting -> "正在连接语音识别"
        VoiceInputPhase.Transcribing -> "正在整理语音文字"
    }
    return when (side) {
        VoiceHand.OFF -> description
        VoiceHand.LEFT -> "$description（左手）"
        VoiceHand.RIGHT -> "$description（右手）"
    }
}

@Composable
private fun VoicePulseRing() {
    val animate = animatorsEnabled()
    val fraction = if (animate) {
        val transition = rememberInfiniteTransition(label = "voice-recording")
        val value by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
            label = "voice-breath",
        )
        value
    } else 0f
    Box(
        Modifier.size(VoiceFabSize + SpacingTouchPadding * 2).padding(2.dp)
            .alpha(breathingAlpha(animate, fraction))
            .border(2.dp, MaterialTheme.colorScheme.error, CircleShape),
    )
}

/** Material's core icon set has no microphone; this matches the composer's glyph. */
@Composable
private fun MicGlyph(tint: Color) {
    Canvas(Modifier.size(18.dp)) {
        val width = size.width
        val height = size.height
        val stroke = Stroke(width = width * 0.085f, cap = StrokeCap.Round)
        drawRoundRect(
            color = tint,
            topLeft = Offset(width * 0.36f, height * 0.08f),
            size = Size(width * 0.28f, height * 0.47f),
            cornerRadius = CornerRadius(width * 0.14f, height * 0.14f),
        )
        drawArc(
            color = tint,
            startAngle = 0f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(width * 0.22f, height * 0.24f),
            size = Size(width * 0.56f, height * 0.46f),
            style = stroke,
        )
        drawLine(
            color = tint,
            start = Offset(width * 0.5f, height * 0.70f),
            end = Offset(width * 0.5f, height * 0.84f),
            strokeWidth = stroke.width,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = tint,
            start = Offset(width * 0.35f, height * 0.86f),
            end = Offset(width * 0.65f, height * 0.86f),
            strokeWidth = stroke.width,
            cap = StrokeCap.Round,
        )
    }
}
