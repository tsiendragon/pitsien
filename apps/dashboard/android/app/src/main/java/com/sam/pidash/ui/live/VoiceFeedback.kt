// User-visible ASR availability and microphone-permission decisions for live voice input.

package com.sam.pidash.ui.live

import com.sam.pidash.domain.model.AsrConfig

internal const val MICROPHONE_SETTINGS_NOTICE = "麦克风权限已被拒绝，请到系统设置里为 PiDash 开启麦克风"
internal const val TRANSCRIBING_NOTICE = "正在转写…"
internal const val ASR_CONFIG_LOADING_NOTICE = "正在获取语音识别配置…"

internal data class VoiceAvailability(
    val available: Boolean,
    val unavailableReason: String?,
)

/** Preserve the server's reason; a failed config request is itself the visible failure reason. */
internal fun voiceAvailability(result: Result<AsrConfig>): VoiceAvailability = result.fold(
    onSuccess = { config ->
        VoiceAvailability(
            available = config.available,
            unavailableReason = if (config.available) null
            else config.reason?.takeIf { it.isNotBlank() } ?: "语音识别不可用",
        )
    },
    onFailure = { error ->
        VoiceAvailability(false, "无法获取语音识别配置：${error.message ?: "请求失败"}")
    },
)

/** Request normally until a recorded denial and the platform both say a request cannot prompt. */
internal fun startVoiceWithPermission(
    permissionGranted: Boolean,
    requestedBefore: Boolean,
    shouldShowRationale: () -> Boolean,
    start: () -> Unit,
    requestPermission: () -> Unit,
    showSettingsNotice: () -> Unit,
) {
    when {
        permissionGranted -> start()
        requestedBefore && !shouldShowRationale() -> showSettingsNotice()
        else -> requestPermission()
    }
}
