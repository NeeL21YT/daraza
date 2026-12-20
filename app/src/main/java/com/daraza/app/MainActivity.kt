package com.daraza.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.data.notifications.DarazaNotificationContract
import com.daraza.app.ui.theme.DarazaTheme
import com.daraza.app.ui.theme.resolveIsDark
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

// FragmentActivity (a ComponentActivity) is required by BiometricPrompt, which reveals saved API keys.
class MainActivity : androidx.fragment.app.FragmentActivity() {

    private var pendingRoute by mutableStateOf<String?>(null)
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val viewModel: MainViewModel by viewModels {
        MainViewModel.factory((application as DarazaApplication).container.settingsRepository)
    }

    override fun onResume() {
        super.onResume()
        val container = (application as DarazaApplication).container
        // A new day may have started while the app was in the background: re-value every loan and check daily alerts.
        container.todayTicker.refresh()
        backgroundScope.launch {
            runCatching {
                val prefs = container.settingsRepository.notificationPreferences.first()
                container.reminderNotifier.syncSchedule(prefs)
                if (prefs.enabled) container.reminderNotifier.checkAndNotify(force = false)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractNotificationRoute(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        extractNotificationRoute(intent)

        // Hold the splash until the saved theme and first-run flag are known: the first frame is never the wrong
        // theme, and the app shell never flashes before onboarding (or vice versa).
        splash.setKeepOnScreenCondition {
            viewModel.appearance.value == null || viewModel.onboardingCompleted.value == null
        }

        val container = (application as DarazaApplication).container
        setContent {
            val appearanceState by viewModel.appearance.collectAsStateWithLifecycle()
            val onboardingState by viewModel.onboardingCompleted.collectAsStateWithLifecycle()
            val appearance = appearanceState ?: return@setContent
            val onboardingCompleted = onboardingState ?: return@setContent
            val darkTheme = appearance.themeMode.resolveIsDark(systemIsDark = isSystemInDarkTheme())

            // Keep status/navigation bar icon colours in step with the *app* theme,
            // which may differ from the system theme.
            DisposableEffect(darkTheme) {
                val style = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                onDispose {}
            }

            CompositionLocalProvider(LocalAppContainer provides container) {
                DarazaTheme(darkTheme = darkTheme, textSize = appearance.textSize) {
                    DarazaApp(
                        initialLanguage = appearance.appLanguage,
                        initialOnboardingCompleted = onboardingCompleted,
                        pendingRoute = pendingRoute,
                        onPendingRouteConsumed = { pendingRoute = null },
                    )
                }
            }
        }
    }

    private fun extractNotificationRoute(intent: Intent?) {
        val target = intent?.getStringExtra(DarazaNotificationContract.EXTRA_NAV_ROUTE)
        if (!target.isNullOrBlank()) {
            pendingRoute = target
            intent.removeExtra(DarazaNotificationContract.EXTRA_NAV_ROUTE)
        }
    }
}
