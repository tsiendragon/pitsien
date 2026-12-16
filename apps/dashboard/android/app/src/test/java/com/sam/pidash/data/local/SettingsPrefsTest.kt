package com.sam.pidash.data.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sam.pidash.ui.live.VoiceFabPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SettingsPrefsTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before fun reset() {
        context.getSharedPreferences("pidash.settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun defaultsAreConservativeAndReadable() {
        val prefs = SettingsPrefs(context)
        assertEquals(CodeFontScale.STANDARD, prefs.codeScale.value)
        assertFalse(prefs.collapseKeyboard.value)
        assertEquals("", prefs.defaultDeliver.value)
        assertEquals("", prefs.defaultModel.value)
        assertEquals("", prefs.defaultThinking.value)
        assertEquals(null, prefs.voiceFabPosition.value)
        assertTrue(prefs.cacheEnabled.value)
        assertTrue(prefs.voicePolish.value)
        assertTrue(prefs.voicePolishContext.value)
        assertTrue(prefs.voiceAsrContext.value)
    }

    @Test fun everyChoiceSurvivesANewInstance() {
        SettingsPrefs(context).apply {
            setCodeScale(CodeFontScale.XLARGE)
            setCollapseKeyboard(true)
            setDefaultDeliver("followUp")
            setDefaultModel(" anthropic/claude-sonnet-4 ")
            setDefaultThinking("high")
            setCacheEnabled(false)
            setVoicePolish(false)
            setVoicePolishContext(false)
            setVoiceAsrContext(false)
        }
        val reopened = SettingsPrefs(context)
        assertEquals(CodeFontScale.XLARGE, reopened.codeScale.value)
        assertTrue(reopened.collapseKeyboard.value)
        assertEquals("followUp", reopened.defaultDeliver.value)
        assertEquals("anthropic/claude-sonnet-4", reopened.defaultModel.value)
        assertEquals("high", reopened.defaultThinking.value)
        assertFalse(reopened.cacheEnabled.value)
        assertFalse(reopened.voicePolish.value)
        assertFalse(reopened.voicePolishContext.value)
        assertFalse(reopened.voiceAsrContext.value)
    }

    @Test fun unknownDeliveryModesAreRejectedInsteadOfStored() {
        val prefs = SettingsPrefs(context)
        try {
            prefs.setDefaultDeliver("interrupt-everything")
            throw AssertionError("should reject")
        } catch (_: IllegalArgumentException) {
            assertEquals("", prefs.defaultDeliver.value)
        }
    }

    @Test fun cacheLimitsDefaultsWhenKeysAreMissing() {
        val prefs = SettingsPrefs(context)
        // Shipped default: 64 sessions / 128 MiB total / 16 MiB per session.
        assertEquals(64, prefs.cacheMaxSessions.value)
        assertEquals(128, prefs.cacheTotalMb.value)
        assertEquals(16, prefs.cacheSessionMb.value)
        val limits = prefs.cacheLimits.value
        assertEquals(64, limits.maxEntries)
        assertEquals(128L * 1024 * 1024, limits.maxTotalBytes)
        assertEquals(16 * 1024 * 1024, limits.maxEntryBytes)
        assertEquals(LiveDetailCacheLimits(), limits)
    }

    @Test fun aStoredValueBeatsTheNewDefault() {
        context.getSharedPreferences("pidash.settings", Context.MODE_PRIVATE).edit()
            .putInt("cache_max_sessions", 512).putInt("cache_total_mb", 512).putInt("cache_session_mb", 64)
            .commit()
        val prefs = SettingsPrefs(context)
        assertEquals(512, prefs.cacheMaxSessions.value)
        assertEquals(512, prefs.cacheTotalMb.value)
        assertEquals(64, prefs.cacheSessionMb.value)
        assertEquals(512, prefs.cacheLimits.value.maxEntries)
        assertEquals(512L * 1024 * 1024, prefs.cacheLimits.value.maxTotalBytes)
        assertEquals(64 * 1024 * 1024, prefs.cacheLimits.value.maxEntryBytes)
    }

    @Test fun cacheLimitsSettersRoundTrip() {
        val prefs = SettingsPrefs(context)
        prefs.setCacheMaxSessions(256)
        prefs.setCacheTotalMb(128)
        prefs.setCacheSessionMb(32)
        assertEquals(256, prefs.cacheMaxSessions.value)
        assertEquals(128, prefs.cacheTotalMb.value)
        assertEquals(32, prefs.cacheSessionMb.value)
        val limits = prefs.cacheLimits.value
        assertEquals(256, limits.maxEntries)
        assertEquals(128L * 1024 * 1024, limits.maxTotalBytes)
        assertEquals(32 * 1024 * 1024, limits.maxEntryBytes)
    }

    @Test fun cacheLimitsOutOfRangeValuesAreClamped() {
        val prefs = SettingsPrefs(context)
        prefs.setCacheTotalMb(1)
        assertEquals(32, prefs.cacheTotalMb.value)
        prefs.setCacheTotalMb(999999)
        assertEquals(8192, prefs.cacheTotalMb.value)
        prefs.setCacheMaxSessions(0)
        assertEquals(16, prefs.cacheMaxSessions.value)
        prefs.setCacheMaxSessions(99999)
        assertEquals(4096, prefs.cacheMaxSessions.value)
        prefs.setCacheSessionMb(0)
        assertEquals(4, prefs.cacheSessionMb.value)
        prefs.setCacheSessionMb(99999)
        assertEquals(1024, prefs.cacheSessionMb.value)
    }

    @Test fun sessionCapIsClampedToTotalCap() {
        val prefs = SettingsPrefs(context)
        prefs.setCacheTotalMb(64)
        prefs.setCacheSessionMb(128)
        // sessionMb setter clamps to 4..1024, but cacheLimits clamps to totalMb
        assertEquals(128, prefs.cacheSessionMb.value)
        val limits = prefs.cacheLimits.value
        assertEquals(64 * 1024 * 1024, limits.maxEntryBytes)
    }

    @Test fun cacheLimitsPersistAcrossInstances() {
        SettingsPrefs(context).apply {
            setCacheMaxSessions(1024)
            setCacheTotalMb(256)
            setCacheSessionMb(16)
        }
        val reopened = SettingsPrefs(context)
        assertEquals(1024, reopened.cacheMaxSessions.value)
        assertEquals(256, reopened.cacheTotalMb.value)
        assertEquals(16, reopened.cacheSessionMb.value)
        val limits = reopened.cacheLimits.value
        assertEquals(1024, limits.maxEntries)
        assertEquals(256L * 1024 * 1024, limits.maxTotalBytes)
        assertEquals(16 * 1024 * 1024, limits.maxEntryBytes)
    }

    @Test fun voiceFabPositionPersistsClampedValuesAndClearsToDefault() {
        val prefs = SettingsPrefs(context)
        prefs.setVoiceFabPosition(VoiceFabPosition(1.5f, -0.25f))
        assertEquals(VoiceFabPosition(1f, 0f), prefs.voiceFabPosition.value)
        assertEquals(VoiceFabPosition(1f, 0f), SettingsPrefs(context).voiceFabPosition.value)

        prefs.setVoiceFabPosition(null)
        assertEquals(null, prefs.voiceFabPosition.value)
        assertEquals(null, SettingsPrefs(context).voiceFabPosition.value)
    }

    @Test fun corruptVoiceFabPositionFallsBackToNull() {
        context.getSharedPreferences("pidash.settings", Context.MODE_PRIVATE).edit()
            .putString("voice_fab_pos", "not-a-coordinate").commit()
        assertEquals(null, SettingsPrefs(context).voiceFabPosition.value)

        context.getSharedPreferences("pidash.settings", Context.MODE_PRIVATE).edit()
            .putString("voice_fab_pos", "NaN,0.5").commit()
        assertEquals(null, SettingsPrefs(context).voiceFabPosition.value)
    }

    @Test fun unknownStoredValuesFallBackToDefaults() {
        context.getSharedPreferences("pidash.settings", Context.MODE_PRIVATE).edit()
            .putString("code_scale", "huge").commit()
        val prefs = SettingsPrefs(context)
        assertEquals(CodeFontScale.STANDARD, prefs.codeScale.value)
    }
}
