package com.sam.pidash.ui.nav

import android.net.Uri
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.sam.pidash.PiDashApp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.sam.pidash.data.repo.PiDashRepository
import com.sam.pidash.domain.model.SessionKey
import kotlinx.coroutines.flow.first
import com.sam.pidash.ui.backends.BackendsScreen
import com.sam.pidash.ui.chat.ChatScreen
import com.sam.pidash.ui.live.LiveSessionScreen
import com.sam.pidash.ui.sessions.SessionsScreen
import com.sam.pidash.ui.sessions.MachinesScreen
import com.sam.pidash.ui.theme.Motion

object Routes {
    const val SESSIONS = "sessions"
    const val BACKENDS = "backends"
    const val DASHBOARD = "dashboard/{backendId}"
    fun dashboard(backendId: String): String = "dashboard/${Uri.encode(backendId)}"
    const val CHAT = "chat/{backendId}/{slotKey}"
    const val LIVE = "live/{backendId}/{processId}"

    fun live(key: SessionKey): String =
        "live/${Uri.encode(key.backendId)}/${Uri.encode(key.slotKey)}"

    fun chat(key: SessionKey): String =
        "chat/${Uri.encode(key.backendId)}/${Uri.encode(key.slotKey)}"
}

@Composable
fun AppNav(repo: PiDashRepository) {
    val nav = rememberNavController()
    val app = LocalContext.current.applicationContext as PiDashApp
    val pending by app.pendingSession.collectAsState()
    var restoredLastSession by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (restoredLastSession) return@LaunchedEffect
        restoredLastSession = true
        if (app.pendingSession.value != null) return@LaunchedEffect
        if (!app.settingsPrefs.cacheEnabled.value) return@LaunchedEffect
        val last = repo.lastSession.first { it != null } ?: return@LaunchedEffect
        val configured = repo.backends.first { it.isNotEmpty() }
        if (app.pendingSession.value != null) return@LaunchedEffect
        if (configured.none { it.id == last.backendId }) return@LaunchedEffect
        nav.navigate(Routes.live(SessionKey(last.backendId, last.processInstanceId))) { launchSingleTop = true }
    }

    // A notification tap may arrive before or after the first frame; either way the nav host
    // is ready by the time this effect runs, and the request is cleared after use.
    LaunchedEffect(pending) {
        val key = pending ?: return@LaunchedEffect
        app.pendingSession.value = null
        nav.navigate(Routes.live(key)) { launchSingleTop = true }
    }

    // Drilling into a session slides in from the right; going back reveals the list from the left.
    // Both are short enough to feel instant and long enough to explain where the content came from.
    val pushEnter: EnterTransition = slideInHorizontally(Motion.screen()) { it / 5 } + fadeIn(Motion.fast())
    val pushExit: ExitTransition = slideOutHorizontally(Motion.screen()) { -it / 10 } + fadeOut(Motion.fast())
    val popEnter: EnterTransition = slideInHorizontally(Motion.screen()) { -it / 10 } + fadeIn(Motion.fast())
    val popExit: ExitTransition = slideOutHorizontally(Motion.screen()) { it / 5 } + fadeOut(Motion.fast())

    NavHost(navController = nav, startDestination = Routes.SESSIONS) {
        composable(Routes.SESSIONS) {
            MachinesScreen(repo, onOpen = { nav.navigate(Routes.dashboard(it)) }, onSettings = { nav.navigate(Routes.BACKENDS) })
        }
        composable(Routes.DASHBOARD, arguments = listOf(navArgument("backendId") { type = NavType.StringType })) { entry ->
            SessionsScreen(
                repo = repo,
                backendId = entry.arguments?.getString("backendId").orEmpty(),
                onBack = { nav.popBackStack() },
                onOpenSlot = { key -> nav.navigate(Routes.chat(key)) },
                onOpenLive = { key -> nav.navigate(Routes.live(key)) },
                onOpenBackends = { nav.navigate(Routes.BACKENDS) },
            )
        }

        composable(Routes.BACKENDS) {
            BackendsScreen(repo = repo, onBack = { nav.popBackStack() })
        }

        composable(
            route = Routes.LIVE,
            arguments = listOf(
                navArgument("backendId") { type = NavType.StringType },
                navArgument("processId") { type = NavType.StringType },
            ),
            enterTransition = { pushEnter },
            exitTransition = { pushExit },
            popEnterTransition = { popEnter },
            popExitTransition = { popExit },
        ) { entry ->
            LiveSessionScreen(
                repo = repo,
                sessionKey = SessionKey(
                    entry.arguments?.getString("backendId").orEmpty(),
                    entry.arguments?.getString("processId").orEmpty(),
                ),
                onBack = { nav.popBackStack() },
                onOpenLive = { key ->
                    nav.navigate(Routes.live(key)) {
                        popUpTo(Routes.DASHBOARD)
                        launchSingleTop = true
                    }
                },
            )
        }

        composable(
            route = Routes.CHAT,
            arguments = listOf(
                navArgument("backendId") { type = NavType.StringType },
                navArgument("slotKey") { type = NavType.StringType },
            ),
            enterTransition = { pushEnter },
            exitTransition = { pushExit },
            popEnterTransition = { popEnter },
            popExitTransition = { popExit },
        ) { entry ->
            val backendId = entry.arguments?.getString("backendId").orEmpty()
            val slotKey = entry.arguments?.getString("slotKey").orEmpty()
            ChatScreen(
                repo = repo,
                sessionKey = SessionKey(backendId, slotKey),
                onBack = { nav.popBackStack() },
            )
        }
    }
}
