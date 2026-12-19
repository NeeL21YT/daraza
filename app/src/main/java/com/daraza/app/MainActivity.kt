package com.daraza.app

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
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.ui.theme.DarazaTheme
import com.daraza.app.ui.theme.resolveIsDark

// FragmentActivity (a ComponentActivity) is required by BiometricPrompt, which reveals saved API keys.
class MainActivity : androidx.fragment.app.FragmentActivity() {

    private val viewModel: MainViewModel by viewModels {
        MainViewModel.factory((application as DarazaApplication).container.settingsRepository)
    }

    override fun onResume() {
        super.onResume()
        // A new day may have started while the app was in the background: re-value every loan.
        (application as DarazaApplication).container.todayTicker.refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)

        // Hold the splash until the saved theme is known, so the first frame is never the wrong theme.
        splash.setKeepOnScreenCondition { viewModel.appearance.value == null }

        val container = (application as DarazaApplication).container
        setContent {
            val appearanceState by viewModel.appearance.collectAsStateWithLifecycle()
            val appearance = appearanceState ?: return@setContent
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
                    DarazaApp(initialLanguage = appearance.appLanguage)
                }
            }
        }
    }
}
