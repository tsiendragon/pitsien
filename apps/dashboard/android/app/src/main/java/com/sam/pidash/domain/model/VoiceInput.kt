package com.sam.pidash.domain.model

import kotlinx.serialization.Serializable

/** Availability advertised by the dashboard; the API key stays on the server. */
@Serializable
data class AsrConfig(
    val available: Boolean = false,
    val reason: String? = null,
    val defaultModel: String = "",
    val maxAudioBytes: Long = 0,
    /** Older servers omit this; the app still tries polish and falls back to raw on failure. */
    val polishAvailable: Boolean? = null,
    val polishModel: String? = null,
)

/** Optional, deliberately tiny context for post-ASR cleanup. */
@Serializable
data class VoicePolishContext(
    val title: String? = null,
    val cwd: String? = null,
    val draft: String? = null,
    val recent: List<VoicePolishMessage> = emptyList(),
)

@Serializable
data class VoicePolishMessage(val role: String, val text: String)

@Serializable
data class VoicePolishResult(
    val text: String,
    val polished: Boolean = false,
    val model: String? = null,
)

/**
 * The composer's voice state. Audio is never persisted by the app: it exists only while
 * [Listening] and the in-memory socket/recorder are released on stop, error or screen exit.
 */
enum class VoiceInputPhase {
    Idle,
    Connecting,
    Listening,
    Transcribing,
}

data class VoiceInputState(
    val phase: VoiceInputPhase = VoiceInputPhase.Idle,
    /**
     * Cumulative preview: the confirmed segments followed by the segment still being recognized.
     * It stays populated while transcribing; the draft only receives text through the callback.
     */
    val interim: String = "",
    val error: String? = null,
)

/**
 * Recognized words split into the segments the provider confirmed and the unfinished tail it is
 * still revising. Keeping them apart lets a confirmed segment replace the words it was recognized
 * from, while the unfinished tail stays recoverable when no confirmation ever arrives.
 */
data class VoiceTranscript(
    val finalized: String = "",
    val provisional: String = "",
) {
    /** What the composer shows: confirmed segments followed by the unfinished one. */
    val preview: String get() = appendVoiceTranscript(finalized, provisional)

    /** Replace the unfinished tail with the provider's latest revision of it. */
    fun withProvisional(text: String): VoiceTranscript = copy(provisional = text)

    /** Confirm a segment; it supersedes the provisional tail it was transcribed from. */
    fun withFinal(text: String): VoiceTranscript =
        VoiceTranscript(finalized = appendVoiceTranscript(finalized, text))
}

/** Append a completed speech segment without replacing or gluing onto the user's draft. */
fun appendVoiceTranscript(current: String, transcript: String): String {
    val text = transcript.trim()
    if (text.isEmpty()) return current
    if (current.isBlank()) return current + text
    return current + (if (current.last().isWhitespace()) "" else " ") + text
}