package com.sam.pidash.data.local

import android.content.Context
import com.sam.pidash.ui.live.VoiceFabPosition
import com.sam.pidash.ui.live.clampVoiceFabPosition
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Reading size for code and tool output; independent from the app-wide font scale. */
enum class CodeFontScale(val storageValue: String, val label: String, val multiplier: Float) {
    SMALL("small", "小", 0.9f),
    STANDARD("standard", "标准", 1f),
    LARGE("large", "大", 1.15f),
    XLARGE("xlarge", "特大", 1.3f);

    companion object {
        fun fromStorage(value: String?): CodeFontScale =
            entries.firstOrNull { it.storageValue == value } ?: STANDARD
    }
}

/** Which hand holds the phone when voice input uses a floating hold-to-talk button. */
enum class VoiceHand(val storageValue: String, val label: String) {
    OFF("off", "关"),
    LEFT("left", "左手"),
    RIGHT("right", "右手");

    companion object {
        fun fromStorage(value: String?): VoiceHand =
            entries.firstOrNull { it.storageValue == value } ?: OFF
    }
}

/**
 * App-wide preferences that are not about a specific session.
 *
 * Kept synchronous SharedPreferences like [DisplayPrefs]: these values are read during the
 * first composition (code size, keyboard behaviour) and a delayed read would visibly change
 * the UI after launch. Nothing secret is stored here.
 */
class SettingsPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("pidash.settings", Context.MODE_PRIVATE)

    private val _codeScale = MutableStateFlow(CodeFontScale.fromStorage(prefs.getString(KEY_CODE_SCALE, null)))
    val codeScale: StateFlow<CodeFontScale> = _codeScale.asStateFlow()

    private val _collapseKeyboard = MutableStateFlow(prefs.getBoolean(KEY_COLLAPSE_KEYBOARD, false))
    val collapseKeyboard: StateFlow<Boolean> = _collapseKeyboard.asStateFlow()

    private val _voiceHand = MutableStateFlow(VoiceHand.fromStorage(prefs.getString(KEY_VOICE_HAND, null)))
    val voiceHand: StateFlow<VoiceHand> = _voiceHand.asStateFlow()

    private val _voiceFabPosition = MutableStateFlow(readVoiceFabPosition())
    val voiceFabPosition: StateFlow<VoiceFabPosition?> = _voiceFabPosition.asStateFlow()

    private val _defaultDeliver = MutableStateFlow(prefs.getString(KEY_DELIVER, null).orEmpty())
    val defaultDeliver: StateFlow<String> = _defaultDeliver.asStateFlow()

    private val _defaultModel = MutableStateFlow(prefs.getString(KEY_MODEL, null).orEmpty())
    val defaultModel: StateFlow<String> = _defaultModel.asStateFlow()

    private val _defaultThinking = MutableStateFlow(prefs.getString(KEY_THINKING, null).orEmpty())
    val defaultThinking: StateFlow<String> = _defaultThinking.asStateFlow()

    private val _cacheEnabled = MutableStateFlow(prefs.getBoolean(KEY_CACHE_ENABLED, true))
    val cacheEnabled: StateFlow<Boolean> = _cacheEnabled.asStateFlow()

    private val _detailPrefetch = MutableStateFlow(prefs.getBoolean(KEY_DETAIL_PREFETCH, true))
    val detailPrefetch: StateFlow<Boolean> = _detailPrefetch.asStateFlow()

    private val _detailPrefetchOnMobileData = MutableStateFlow(prefs.getBoolean(KEY_DETAIL_PREFETCH_MOBILE_DATA, true))
    val detailPrefetchOnMobileData: StateFlow<Boolean> = _detailPrefetchOnMobileData.asStateFlow()

    private val _cacheMaxSessions = MutableStateFlow(
        prefs.getInt(KEY_CACHE_MAX_SESSIONS, DEFAULT_CACHE_MAX_SESSIONS).coerceIn(16, 4096),
    )
    val cacheMaxSessions: StateFlow<Int> = _cacheMaxSessions.asStateFlow()

    private val _cacheTotalMb = MutableStateFlow(
        prefs.getInt(KEY_CACHE_TOTAL_MB, DEFAULT_CACHE_TOTAL_MB).coerceIn(32, 8192),
    )
    val cacheTotalMb: StateFlow<Int> = _cacheTotalMb.asStateFlow()

    private val _cacheSessionMb = MutableStateFlow(
        prefs.getInt(KEY_CACHE_SESSION_MB, DEFAULT_CACHE_SESSION_MB).coerceIn(4, 1024),
    )
    val cacheSessionMb: StateFlow<Int> = _cacheSessionMb.asStateFlow()

    private val _cacheLimits = MutableStateFlow(computeCacheLimits())

    /** Current cache budgets derived from the three settings; session cap never exceeds the total. */
    val cacheLimits: StateFlow<LiveDetailCacheLimits> = _cacheLimits.asStateFlow()

    private fun computeCacheLimits(): LiveDetailCacheLimits = LiveDetailCacheLimits(
        maxEntries = _cacheMaxSessions.value,
        maxTotalBytes = _cacheTotalMb.value.toLong() * 1024 * 1024,
        maxEntryBytes = _cacheSessionMb.value.coerceAtMost(_cacheTotalMb.value) * 1024 * 1024,
    )

    private val _voicePolish = MutableStateFlow(prefs.getBoolean(KEY_VOICE_POLISH, true))
    val voicePolish: StateFlow<Boolean> = _voicePolish.asStateFlow()

    private val _voicePolishContext = MutableStateFlow(prefs.getBoolean(KEY_VOICE_POLISH_CONTEXT, true))
    val voicePolishContext: StateFlow<Boolean> = _voicePolishContext.asStateFlow()

    private val _voiceAsrContext = MutableStateFlow(prefs.getBoolean(KEY_VOICE_ASR_CONTEXT, true))
    val voiceAsrContext: StateFlow<Boolean> = _voiceAsrContext.asStateFlow()

    fun setCodeScale(value: CodeFontScale) {
        if (_codeScale.value == value) return
        prefs.edit().putString(KEY_CODE_SCALE, value.storageValue).apply()
        _codeScale.value = value
    }

    fun setCollapseKeyboard(value: Boolean) {
        if (_collapseKeyboard.value == value) return
        prefs.edit().putBoolean(KEY_COLLAPSE_KEYBOARD, value).apply()
        _collapseKeyboard.value = value
    }

    fun setVoiceHand(value: VoiceHand) {
        if (_voiceHand.value == value) return
        prefs.edit().putString(KEY_VOICE_HAND, value.storageValue).apply()
        _voiceHand.value = value
    }

    fun setVoiceFabPosition(value: VoiceFabPosition?) {
        val clamped = value?.let { clampVoiceFabPosition(it.x, it.y) }
        if (value != null && _voiceFabPosition.value == clamped) return
        prefs.edit().apply {
            if (clamped == null) remove(KEY_VOICE_FAB_POSITION)
            else putString(KEY_VOICE_FAB_POSITION, "${clamped.x},${clamped.y}")
        }.apply()
        _voiceFabPosition.value = clamped
    }

    private fun readVoiceFabPosition(): VoiceFabPosition? {
        val stored = try {
            prefs.getString(KEY_VOICE_FAB_POSITION, null)
        } catch (_: ClassCastException) {
            return null
        } ?: return null
        val coordinates = stored.split(',')
        if (coordinates.size != 2) return null
        val x = coordinates[0].toFloatOrNull() ?: return null
        val y = coordinates[1].toFloatOrNull() ?: return null
        if (!x.isFinite() || !y.isFinite()) return null
        return clampVoiceFabPosition(x, y)
    }

    fun setDefaultDeliver(value: String) {
        require(value in setOf("", "steer", "followUp")) { "unknown delivery mode" }
        if (_defaultDeliver.value == value) return
        prefs.edit().putString(KEY_DELIVER, value).apply()
        _defaultDeliver.value = value
    }

    fun setDefaultModel(value: String) {
        val cleaned = value.trim().take(200)
        if (_defaultModel.value == cleaned) return
        prefs.edit().putString(KEY_MODEL, cleaned).apply()
        _defaultModel.value = cleaned
    }

    fun setDefaultThinking(value: String) {
        val cleaned = value.trim().take(40)
        if (_defaultThinking.value == cleaned) return
        prefs.edit().putString(KEY_THINKING, cleaned).apply()
        _defaultThinking.value = cleaned
    }

    fun setCacheEnabled(value: Boolean) {
        if (_cacheEnabled.value == value) return
        prefs.edit().putBoolean(KEY_CACHE_ENABLED, value).apply()
        _cacheEnabled.value = value
    }

    fun setDetailPrefetch(value: Boolean) {
        if (_detailPrefetch.value == value) return
        prefs.edit().putBoolean(KEY_DETAIL_PREFETCH, value).apply()
        _detailPrefetch.value = value
    }

    fun setDetailPrefetchOnMobileData(value: Boolean) {
        if (_detailPrefetchOnMobileData.value == value) return
        prefs.edit().putBoolean(KEY_DETAIL_PREFETCH_MOBILE_DATA, value).apply()
        _detailPrefetchOnMobileData.value = value
    }

    fun setCacheMaxSessions(value: Int) {
        val clamped = value.coerceIn(16, 4096)
        if (_cacheMaxSessions.value == clamped) return
        prefs.edit().putInt(KEY_CACHE_MAX_SESSIONS, clamped).apply()
        _cacheMaxSessions.value = clamped
        _cacheLimits.value = computeCacheLimits()
    }

    fun setCacheTotalMb(value: Int) {
        val clamped = value.coerceIn(32, 8192)
        if (_cacheTotalMb.value == clamped) return
        prefs.edit().putInt(KEY_CACHE_TOTAL_MB, clamped).apply()
        _cacheTotalMb.value = clamped
        _cacheLimits.value = computeCacheLimits()
    }

    fun setCacheSessionMb(value: Int) {
        val clamped = value.coerceIn(4, 1024)
        if (_cacheSessionMb.value == clamped) return
        prefs.edit().putInt(KEY_CACHE_SESSION_MB, clamped).apply()
        _cacheSessionMb.value = clamped
        _cacheLimits.value = computeCacheLimits()
    }

    fun setVoicePolish(value: Boolean) {
        if (_voicePolish.value == value) return
        prefs.edit().putBoolean(KEY_VOICE_POLISH, value).apply()
        _voicePolish.value = value
    }

    fun setVoicePolishContext(value: Boolean) {
        if (_voicePolishContext.value == value) return
        prefs.edit().putBoolean(KEY_VOICE_POLISH_CONTEXT, value).apply()
        _voicePolishContext.value = value
    }

    fun setVoiceAsrContext(value: Boolean) {
        if (_voiceAsrContext.value == value) return
        prefs.edit().putBoolean(KEY_VOICE_ASR_CONTEXT, value).apply()
        _voiceAsrContext.value = value
    }

    private companion object {
        const val KEY_CODE_SCALE = "code_scale"
        const val KEY_COLLAPSE_KEYBOARD = "collapse_keyboard"
        const val KEY_VOICE_HAND = "voice_hand"
        const val KEY_VOICE_FAB_POSITION = "voice_fab_pos"
        const val KEY_DELIVER = "default_deliver"
        const val KEY_MODEL = "default_model"
        const val KEY_THINKING = "default_thinking"
        const val KEY_CACHE_ENABLED = "cache_enabled"
        const val KEY_DETAIL_PREFETCH = "detail_prefetch"
        const val KEY_DETAIL_PREFETCH_MOBILE_DATA = "detail_prefetch_mobile_data"
        const val KEY_CACHE_MAX_SESSIONS = "cache_max_sessions"
        const val KEY_CACHE_TOTAL_MB = "cache_total_mb"
        const val KEY_CACHE_SESSION_MB = "cache_session_mb"
        // Stored user values always win; these defaults only apply to a fresh install.
        const val DEFAULT_CACHE_MAX_SESSIONS = LiveDetailCacheLimits.DEFAULT_MAX_ENTRIES
        const val DEFAULT_CACHE_TOTAL_MB = (LiveDetailCacheLimits.DEFAULT_MAX_TOTAL_BYTES / (1024 * 1024)).toInt()
        const val DEFAULT_CACHE_SESSION_MB = (LiveDetailCacheLimits.DEFAULT_MAX_ENTRY_BYTES / (1024 * 1024)).toInt()
        const val KEY_VOICE_POLISH = "voice_polish"
        const val KEY_VOICE_POLISH_CONTEXT = "voice_polish_context"
        const val KEY_VOICE_ASR_CONTEXT = "voice_asr_context"
    }
}