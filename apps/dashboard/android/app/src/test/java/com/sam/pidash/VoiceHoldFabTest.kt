package com.sam.pidash

import android.animation.ValueAnimator
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sam.pidash.data.local.VoiceHand
import com.sam.pidash.domain.model.VoiceInputPhase
import com.sam.pidash.ui.live.VoiceFabAlphaSemantics
import com.sam.pidash.ui.live.VOICE_FAB_ACTIVE_ALPHA
import com.sam.pidash.ui.live.VOICE_FAB_DISABLED_ALPHA
import com.sam.pidash.ui.live.VOICE_FAB_IDLE_ALPHA
import com.sam.pidash.ui.live.VoiceHoldFab
import com.sam.pidash.ui.theme.PiDashTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowValueAnimator
import org.robolectric.util.ReflectionHelpers

/** Press timing, cancellation, hands-free locking and accessibility of the voice FAB. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class VoiceHoldFabTest {
    @get:Rule val compose = createComposeRule()
    private var starts = 0
    private var stops = 0
    private var cancels = 0
    private var clicks = 0
    private var dragEnds = 0
    private var dragged = Offset.Zero
    private var phase by mutableStateOf(VoiceInputPhase.Idle)
    private var density = 1f

    private fun fixture(
        initialPhase: VoiceInputPhase = VoiceInputPhase.Idle,
        side: VoiceHand = VoiceHand.OFF,
        enabled: Boolean = true,
        dragEnabled: Boolean = false,
    ) {
        dragged = Offset.Zero
        dragEnds = 0
        phase = initialPhase
        compose.setContent {
            density = LocalDensity.current.density
            PiDashTheme {
                Surface {
                    Box(Modifier.size(120.dp), contentAlignment = Alignment.Center) {
                        VoiceHoldFab(
                            phase = phase,
                            side = side,
                            onStart = { starts++; phase = VoiceInputPhase.Listening },
                            onStop = { stops++; phase = VoiceInputPhase.Transcribing },
                            onCancel = { cancels++; phase = VoiceInputPhase.Idle },
                            onClick = {
                                clicks++
                                phase = if (phase == VoiceInputPhase.Idle) {
                                    VoiceInputPhase.Listening
                                } else {
                                    VoiceInputPhase.Transcribing
                                }
                            },
                            enabled = enabled,
                            onDrag = { delta -> if (dragEnabled) dragged += delta },
                            onDragEnd = { if (dragEnabled) dragEnds++ },
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun setAnimatorDurationScale(scale: Float) {
        ReflectionHelpers.callStaticMethod<Void>(
            ShadowValueAnimator::class.java,
            "setDurationScale",
            ReflectionHelpers.ClassParameter.from(java.lang.Float.TYPE, scale),
        )
    }

    private fun startHold() {
        compose.onNodeWithTag("voice-hold-fab").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(200)
    }

    @Test fun shortTapStartsLockedAndSecondTapStopsRecording() {
        fixture()
        compose.onNodeWithTag("voice-hold-fab").performTouchInput { down(center); up() }
        compose.mainClock.advanceTimeBy(200)
        compose.runOnIdle {
            assertEquals(1, starts)
            assertEquals(0, stops)
            assertEquals(VoiceInputPhase.Listening, phase)
        }
        compose.onNodeWithTag("voice-hold-fab").performTouchInput { down(center); up() }
        compose.runOnIdle {
            assertEquals(1, starts)
            assertEquals(1, stops)
            assertEquals(VoiceInputPhase.Transcribing, phase)
        }
    }

    @Test fun idleDragBeyondThresholdOnlyReportsMovementAndDragEnd() {
        fixture(dragEnabled = true)
        compose.onNodeWithTag("voice-hold-fab").performTouchInput {
            down(center)
            moveBy(Offset(30f, 0f), delayMillis = 20)
            moveBy(Offset(20f, 10f), delayMillis = 20)
            up()
        }
        compose.runOnIdle {
            assertEquals(0, starts)
            assertEquals(0, stops)
            assertEquals(0, clicks)
            assertEquals(1, dragEnds)
            assertEquals(Offset(50f, 10f), dragged)
        }
    }

    @Test fun idleTapBelowDragThresholdRetainsTapBehavior() {
        fixture(dragEnabled = true)
        compose.onNodeWithTag("voice-hold-fab").performTouchInput {
            down(center)
            moveBy(Offset(4f, 0f))
            up()
        }
        compose.runOnIdle {
            assertEquals(1, starts)
            assertEquals(0, dragEnds)
            assertEquals(Offset.Zero, dragged)
        }
    }

    @Test fun idleAndActivePhasesExposeTheirSurfaceAlpha() {
        fixture(initialPhase = VoiceInputPhase.Idle)
        assertEquals(
            VOICE_FAB_IDLE_ALPHA,
            compose.onNodeWithTag("voice-hold-fab").fetchSemanticsNode().config[VoiceFabAlphaSemantics],
            0f,
        )
        phase = VoiceInputPhase.Listening
        compose.waitForIdle()
        assertEquals(
            VOICE_FAB_ACTIVE_ALPHA,
            compose.onNodeWithTag("voice-hold-fab").fetchSemanticsNode().config[VoiceFabAlphaSemantics],
            0f,
        )
    }

    @Test fun disabledPhaseExposesItsSurfaceAlpha() {
        fixture(enabled = false)
        assertEquals(
            VOICE_FAB_DISABLED_ALPHA,
            compose.onNodeWithTag("voice-hold-fab").fetchSemanticsNode().config[VoiceFabAlphaSemantics],
            0f,
        )
    }

    @Test fun holdingPast150MsStartsBeforeRelease() {
        fixture()
        startHold()
        compose.runOnIdle { assertEquals(1, starts); assertEquals(0, stops) }
        compose.onNodeWithTag("voice-hold-fab").performTouchInput { up() }
    }

    @Test fun releasingAStartedHoldStopsRecording() {
        fixture()
        startHold()
        compose.onNodeWithTag("voice-hold-fab").performTouchInput { up() }
        compose.runOnIdle { assertEquals(1, starts); assertEquals(1, stops) }
    }

    private fun lockHandsFree() {
        fixture()
        startHold()
        compose.onNodeWithTag("voice-hold-fab").performTouchInput {
            moveBy(Offset(0f, -31f * density))
            up()
        }
    }

    @Test fun movingUp30DpBeforeReleaseLocksInsteadOfStopping() {
        lockHandsFree()
        compose.runOnIdle { assertEquals(1, starts); assertEquals(0, stops) }
        compose.onNodeWithTag("voice-hold-fab")
            .assertContentDescriptionEquals("正在录音，点击结束")
    }

    @Test fun anotherTapAfterLockingStopsRecording() {
        lockHandsFree()
        compose.onNodeWithTag("voice-hold-fab").performTouchInput { down(center); up() }
        compose.runOnIdle { assertEquals(1, starts); assertEquals(1, stops); assertEquals(0, clicks) }
    }

    @Test fun movingLeft80DpCancelsInsteadOfStopping() {
        fixture()
        startHold()
        compose.onNodeWithTag("voice-hold-fab").performTouchInput {
            moveBy(Offset(-81f * density, 0f))
            up()
        }
        compose.runOnIdle { assertEquals(1, starts); assertEquals(0, stops); assertEquals(1, cancels) }
    }

    @Test fun idleHasTheTapOrHoldDescription() {
        fixture(initialPhase = VoiceInputPhase.Idle)
        compose.onNodeWithTag("voice-hold-fab")
            .assertContentDescriptionEquals("开始语音输入，点击或按住说话")
    }

    @Test fun listeningHasTheTapToStopDescription() {
        fixture(initialPhase = VoiceInputPhase.Listening)
        compose.onNodeWithTag("voice-hold-fab")
            .assertContentDescriptionEquals("正在录音，点击结束")
    }

    @Test fun connectingHasTheConnectionDescription() {
        fixture(initialPhase = VoiceInputPhase.Connecting)
        compose.onNodeWithTag("voice-hold-fab")
            .assertContentDescriptionEquals("正在连接语音识别")
    }

    @Test fun transcribingHasTheTranscriptDescription() {
        fixture(initialPhase = VoiceInputPhase.Transcribing)
        compose.onNodeWithTag("voice-hold-fab")
            .assertContentDescriptionEquals("正在整理语音文字")
    }

    @Test fun selectedHandAppearsInTheAccessibilityDescription() {
        fixture(side = VoiceHand.RIGHT)
        compose.onNodeWithTag("voice-hold-fab")
            .assertContentDescriptionEquals("开始语音输入，点击或按住说话（右手）")
    }

    @Test fun semanticClickIsTheTalkBackTogglePath() {
        fixture()
        compose.onNodeWithTag("voice-hold-fab").performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(1, clicks); assertEquals(0, starts) }
        compose.onNodeWithTag("voice-hold-fab").performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(2, clicks); assertEquals(0, stops) }
    }

    @Test fun connectingTapCancelsInsteadOfSwallowingTheClick() {
        fixture(initialPhase = VoiceInputPhase.Connecting)
        compose.onNodeWithTag("voice-hold-fab").performTouchInput { down(center); up() }
        compose.runOnIdle {
            assertEquals(1, cancels)
            assertEquals(VoiceInputPhase.Idle, phase)
        }
        phase = VoiceInputPhase.Connecting
        compose.waitForIdle()
        compose.onNodeWithTag("voice-hold-fab").performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(2, cancels) }
    }

    @Test fun transcribingClickRequestsVisibleFeedback() {
        fixture(initialPhase = VoiceInputPhase.Transcribing)
        compose.onNodeWithTag("voice-hold-fab").performTouchInput { down(center); up() }
        compose.runOnIdle { assertEquals(1, clicks) }
        compose.onNodeWithTag("voice-hold-fab").performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(2, clicks) }
    }

    @Test fun unavailableButtonIsDisabledButClickStillExplainsWhy() {
        fixture(enabled = false)
        compose.onNodeWithTag("voice-hold-fab").assertIsNotEnabled()
        compose.onNodeWithTag("voice-hold-fab").performTouchInput { down(center); up() }
        compose.runOnIdle {
            assertEquals(1, clicks)
            assertEquals(0, starts)
        }
        compose.onNodeWithTag("voice-hold-fab").performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(2, clicks) }
    }

    @Test fun hitAreaIs72DpAroundThe56DpButton() {
        fixture()
        val bounds = compose.onNodeWithTag("voice-hold-fab").getUnclippedBoundsInRoot()
        assertEquals(72.dp, bounds.right - bounds.left)
    }

    @Test fun listeningStillRendersWithAnimatorsDisabled() {
        val oldScale = ValueAnimator.getDurationScale()
        try {
            setAnimatorDurationScale(0f)
            assertFalse(ValueAnimator.areAnimatorsEnabled())
            fixture(initialPhase = VoiceInputPhase.Listening)
            compose.onNodeWithTag("voice-hold-fab")
                .assertIsDisplayed()
                .assertContentDescriptionEquals("正在录音，点击结束")
        } finally {
            setAnimatorDurationScale(oldScale)
        }
    }
}
