package com.sam.pidash

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sam.pidash.data.local.VoiceHand
import com.sam.pidash.domain.model.AsrConfig
import com.sam.pidash.domain.model.VoiceInputPhase
import com.sam.pidash.ui.live.ComposerPill
import com.sam.pidash.ui.live.MICROPHONE_SETTINGS_NOTICE
import com.sam.pidash.ui.live.TRANSCRIBING_NOTICE
import com.sam.pidash.ui.live.VoiceHoldFab
import com.sam.pidash.ui.live.startVoiceWithPermission
import com.sam.pidash.ui.live.voiceAvailability
import com.sam.pidash.ui.theme.PiDashTheme
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Visible feedback for unavailable ASR and microphone permission decisions. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class VoiceFeedbackTest {
    @get:Rule val compose = createComposeRule()

    @Test fun unavailableAsrShowsServerReasonWithoutStartingRecording() {
        val reason = "后端进程未配置 DASHSCOPE_API_KEY，语音输入不可用。"
        val availability = voiceAvailability(Result.success(AsrConfig(available = false, reason = reason)))
        assertFalse(availability.available)
        assertEquals(reason, availability.unavailableReason)
        var starts = 0
        var notice by mutableStateOf<String?>(null)
        compose.setContent {
            PiDashTheme {
                Surface {
                    Column {
                        VoiceHoldFab(
                            phase = VoiceInputPhase.Idle,
                            side = VoiceHand.RIGHT,
                            onStart = { starts++ },
                            onStop = {},
                            onCancel = {},
                            onClick = { notice = availability.unavailableReason },
                            enabled = availability.available,
                        )
                        notice?.let { Text(it) }
                    }
                }
            }
        }

        compose.onNodeWithTag("voice-hold-fab").assertIsNotEnabled()
        compose.onNodeWithTag("voice-hold-fab").performTouchInput { down(center); up() }
        compose.onNodeWithText(reason).assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, starts) }
    }

    @Test fun unavailableComposerVoiceKeepsDisabledSemanticsAndClickFeedback() {
        val reason = "服务端返回的 ASR 原因"
        var notice by mutableStateOf<String?>(null)
        compose.setContent {
            PiDashTheme {
                Surface {
                    Box(Modifier.size(360.dp, 100.dp)) {
                        ComposerPill(
                            draft = "",
                            onDraftChange = {},
                            enabled = true,
                            canSend = false,
                            onSend = {},
                            onFocusChange = {},
                            maxHeight = 100.dp,
                            onVoice = { notice = reason },
                            voiceEnabled = false,
                        )
                        notice?.let { Text(it) }
                    }
                }
            }
        }

        compose.onNodeWithTag("composer-voice").assertIsNotEnabled().performClick()
        compose.onNodeWithText(reason).assertIsDisplayed()
    }

    @Test fun failedAsrConfigRequestHasAVisibleFailureReason() {
        val availability = voiceAvailability(Result.failure(IOException("connection refused")))
        assertFalse(availability.available)
        assertEquals("无法获取语音识别配置：connection refused", availability.unavailableReason)
    }

    @Test fun permanentlyDeniedMicrophoneSkipsTheRequestAndShowsSettingsGuidance() {
        var requests = 0
        var starts = 0
        var notice: String? = null
        startVoiceWithPermission(
            permissionGranted = false,
            requestedBefore = true,
            shouldShowRationale = { false },
            start = { starts++ },
            requestPermission = { requests++ },
            showSettingsNotice = { notice = MICROPHONE_SETTINGS_NOTICE },
        )

        assertEquals(0, requests)
        assertEquals(0, starts)
        assertEquals(MICROPHONE_SETTINGS_NOTICE, notice)
    }

    @Test fun firstMicrophoneUseStillRequestsPermissionAndRationaleIsNotAPermanentDenial() {
        var requests = 0
        repeat(2) { attempt ->
            startVoiceWithPermission(
                permissionGranted = false,
                requestedBefore = attempt == 1,
                shouldShowRationale = { true },
                start = { error("must not start without permission") },
                requestPermission = { requests++ },
                showSettingsNotice = { error("must not report a permanent denial") },
            )
        }
        assertEquals(2, requests)
    }

    @Test fun transcribingClickShowsVisibleProgressFeedback() {
        var notice by mutableStateOf<String?>(null)
        compose.setContent {
            PiDashTheme {
                Surface {
                    Column {
                        VoiceHoldFab(
                            phase = VoiceInputPhase.Transcribing,
                            side = VoiceHand.RIGHT,
                            onStart = {},
                            onStop = {},
                            onCancel = {},
                            onClick = { notice = TRANSCRIBING_NOTICE },
                        )
                        notice?.let { Text(it) }
                    }
                }
            }
        }

        compose.onNodeWithTag("voice-hold-fab").performTouchInput { down(center); up() }
        compose.onNodeWithText("正在转写…").assertIsDisplayed()
    }
}
