package com.sam.pidash

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.runtime.CompositionLocalProvider
import com.sam.pidash.domain.model.AppTheme
import androidx.core.view.WindowCompat
import androidx.compose.runtime.SideEffect
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.sam.pidash.domain.model.SessionKey
import com.sam.pidash.ui.markdown.CachingMathRenderer
import com.sam.pidash.ui.markdown.LocalMathRenderer
import com.sam.pidash.ui.markdown.LocalMermaidRenderer
import com.sam.pidash.ui.markdown.WebViewMathRenderer
import com.sam.pidash.ui.markdown.WebViewMermaidRenderer
import com.sam.pidash.ui.nav.AppNav
import com.sam.pidash.ui.theme.PiDashTheme

/** Single-activity Compose host. */
class MainActivity : ComponentActivity() {
    internal lateinit var mathRenderer: WebViewMathRenderer
        private set
    private lateinit var mermaidRenderer: WebViewMermaidRenderer

    override fun onDestroy() {
        mermaidRenderer.dispose()
        mathRenderer.dispose()
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        (application as PiDashApp).repository.live.setForeground(true)
    }

    override fun onStop() {
        (application as PiDashApp).repository.live.setForeground(false)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        (application as PiDashApp).notifier.foreground = true
    }

    override fun onPause() {
        (application as PiDashApp).notifier.foreground = false
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openFrom(intent)
    }

    private fun openFrom(intent: Intent?) {
        val backendId = intent?.getStringExtra(EXTRA_BACKEND_ID) ?: return
        val slotKey = intent.getStringExtra(EXTRA_SLOT_KEY) ?: return
        (application as PiDashApp).pendingSession.value = SessionKey(backendId, slotKey)
        // Consume the extras so a rotation or process restore does not re-navigate.
        intent.removeExtra(EXTRA_BACKEND_ID)
        intent.removeExtra(EXTRA_SLOT_KEY)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        openFrom(intent)
        val repo = (application as PiDashApp).repository
        val displayPrefs = (application as PiDashApp).displayPrefs
        val settingsPrefs = (application as PiDashApp).settingsPrefs
        mathRenderer = WebViewMathRenderer(this)
        val cachedMath = CachingMathRenderer(mathRenderer)
        mermaidRenderer = WebViewMermaidRenderer(this)
        setContent {
            val fontScale by displayPrefs.fontScale.collectAsState()
            val theme by displayPrefs.theme.collectAsState()
            val codeScale by settingsPrefs.codeScale.collectAsState()
            val dark = when (theme) {
                AppTheme.LIGHT -> false
                AppTheme.DARK -> true
                AppTheme.SYSTEM -> isSystemInDarkTheme()
            }
            // System bars follow the in-app choice, not just the OS setting.
            SideEffect {
                val bars = WindowCompat.getInsetsController(window, window.decorView)
                bars.isAppearanceLightStatusBars = !dark
                bars.isAppearanceLightNavigationBars = !dark
            }
            val density = LocalDensity.current
            // Keep dp sizing untouched and scale only sp text on top of the system font scale.
            val adjustedDensity = if (fontScale.multiplier == 1f) density else Density(
                density = density.density,
                fontScale = density.fontScale * fontScale.multiplier,
            )
            CompositionLocalProvider(
                LocalDensity provides adjustedDensity,
                LocalMathRenderer provides cachedMath,
                LocalMermaidRenderer provides mermaidRenderer.renderer,
                com.sam.pidash.ui.theme.LocalCodeScale provides codeScale.multiplier,
            ) {
                PiDashTheme(darkTheme = dark) {
                    Box {
                        AndroidView(factory = { mathRenderer.host }, modifier = Modifier.size(1.dp))
                        AndroidView(factory = { mermaidRenderer.host }, modifier = Modifier.size(1.dp))
                        AppNav(repo)
                    }
                }
            }
        }
    }

    companion object {
        const val EXTRA_BACKEND_ID = "com.sam.pidash.extra.BACKEND_ID"
        const val EXTRA_SLOT_KEY = "com.sam.pidash.extra.SLOT_KEY"
    }
}
