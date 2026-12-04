package com.sam.pidash

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.sam.pidash.data.local.BackendStore
import com.sam.pidash.data.local.DisplayPrefs
import com.sam.pidash.data.local.DiagnosticsStore
import com.sam.pidash.data.local.DataStoreLastSessionStore
import com.sam.pidash.data.local.EncryptedLiveCookieStore
import com.sam.pidash.data.local.EncryptedSessionListCache
import com.sam.pidash.data.local.AesGcmLiveDetailCipher
import com.sam.pidash.data.local.EncryptedLiveDetailCache
import com.sam.pidash.data.local.androidLiveDetailKey
import com.sam.pidash.data.local.LiveDetailCacheStats
import com.sam.pidash.data.local.SettingsPrefs
import com.sam.pidash.data.repo.PiDashRepository
import com.sam.pidash.data.repo.PrefetchPolicy
import com.sam.pidash.domain.model.SessionKey
import com.sam.pidash.notify.LiveAlertWatcher
import com.sam.pidash.notify.LiveNotifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow

/** Holds app-scoped singletons (manual DI — no framework needed). */
class PiDashApp : Application() {

    lateinit var repository: PiDashRepository
        private set

    lateinit var displayPrefs: DisplayPrefs
        private set

    lateinit var notifier: LiveNotifier
        private set

    lateinit var settingsPrefs: SettingsPrefs
        private set

    lateinit var diagnostics: DiagnosticsStore
        private set

    lateinit var sessionListCache: EncryptedSessionListCache
        private set

    /** Exposed so Settings can show size/clear it without rebuilding the repository. */
    lateinit var liveDetailCache: EncryptedLiveDetailCache
        private set

    /** Set from a notification tap; [AppNav] consumes it once the nav host is ready. */
    val pendingSession = MutableStateFlow<SessionKey?>(null)
    private lateinit var alerts: LiveAlertWatcher

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        diagnostics = DiagnosticsStore(this)
        diagnostics.installUncaughtExceptionHandler()
        settingsPrefs = SettingsPrefs(this)
        liveDetailCache = EncryptedLiveDetailCache(
            root = java.io.File(noBackupFilesDir, "live-detail-cache-v1"),
            cipher = AesGcmLiveDetailCipher(::androidLiveDetailKey),
            limitsProvider = { settingsPrefs.cacheLimits.value },
        )
        sessionListCache = EncryptedSessionListCache(this)
        repository = PiDashRepository(
            BackendStore(this), appScope, EncryptedLiveCookieStore(this), liveDetailCache,
            sessionListCache, DataStoreLastSessionStore(this),
            cacheEnabled = { settingsPrefs.cacheEnabled.value },
            prefetchPolicy = {
                val mobileDataAllowed = settingsPrefs.detailPrefetchOnMobileData.value
                PrefetchPolicy(
                    enabled = settingsPrefs.cacheEnabled.value && settingsPrefs.detailPrefetch.value,
                    mobileDataAllowed = mobileDataAllowed,
                    // Mobile data is unrestricted by default, so no permission or network query is needed then.
                    onWifi = !mobileDataAllowed && isOnWifi(),
                )
            },
        )
        displayPrefs = DisplayPrefs(this)
        notifier = LiveNotifier(this)
        alerts = LiveAlertWatcher(repository.live, notifier, appScope).also { it.start() }
    }

    private fun isOnWifi(): Boolean = runCatching {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return false
        manager.getNetworkCapabilities(manager.activeNetwork)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }.getOrDefault(false)
}
