package com.daraza.app

import android.content.ContextWrapper
import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.common.LocalSnackbar
import com.daraza.app.core.navigation.DarazaBottomBar
import com.daraza.app.core.navigation.DarazaDestination
import com.daraza.app.core.navigation.DarazaNavHost
import com.daraza.app.core.navigation.Routes
import com.daraza.app.core.navigation.navigateToTopLevel
import com.daraza.app.domain.model.AppLanguage
import com.daraza.app.feature.onboarding.OnboardingRoute
import kotlinx.coroutines.launch

/** App shell: first-run onboarding, bottom navigation, snackbars and the navigation graph. */
@Composable
fun DarazaApp(
    initialLanguage: AppLanguage = AppLanguage.Default,
    // Defaults to true so previews and UI tests start inside the app; MainActivity supplies the saved first-run flag.
    initialOnboardingCompleted: Boolean = true,
    pendingRoute: String? = null,
    onPendingRouteConsumed: () -> Unit = {},
) {
    val container = LocalAppContainer.current
    val appLanguage by container.settingsRepository.appLanguage.collectAsStateWithLifecycle(initialValue = initialLanguage)
    val onboardingCompleted by container.settingsRepository.onboardingCompleted
        .collectAsStateWithLifecycle(initialValue = initialOnboardingCompleted)
    val scope = rememberCoroutineScope()

    ProvideAppLanguage(appLanguage) {
        if (!onboardingCompleted) {
            OnboardingRoute(
                onFinished = {
                    scope.launch { container.settingsRepository.setOnboardingCompleted(true) }
                },
            )
        } else {
            val navController = rememberNavController()
            LaunchedEffect(pendingRoute) {
                if (!pendingRoute.isNullOrBlank()) {
                    navController.navigate(pendingRoute) { launchSingleTop = true }
                    onPendingRouteConsumed()
                }
            }
            val backStackEntry by navController.currentBackStackEntryAsState()
            val route = backStackEntry?.destination?.route
            val current = DarazaDestination.fromRoute(route)

            val snackbarHostState = remember { SnackbarHostState() }
            val resources = LocalResources.current
            val showText: (String) -> Unit = { text ->
                scope.launch {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(text)
                }
            }
            val showMessage: (Int) -> Unit = { res -> showText(resources.getString(res)) }

            CompositionLocalProvider(LocalSnackbar provides showText) {
                Scaffold(
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    // The tab bar is only for the four main tabs; detail and form screens get the full height.
                    bottomBar = {
                        if (Routes.isTopLevel(route)) {
                            DarazaBottomBar(
                                current = current,
                                onNavigate = { destination ->
                                    if (destination != current) navController.navigateToTopLevel(destination)
                                },
                            )
                        }
                    },
                ) { innerPadding ->
                    DarazaNavHost(
                        navController = navController,
                        onShowMessage = showMessage,
                        modifier = Modifier
                            .padding(innerPadding)
                            .consumeWindowInsets(innerPadding),
                    )
                }
            }
        }
    }
}

/**
 * Overrides Compose's configuration, resources and context with [language] while keeping a [ContextWrapper] chain
 * intact so [findFragmentActivity] continues to resolve the host [FragmentActivity].
 */
@Composable
private fun ProvideAppLanguage(language: AppLanguage, content: @Composable () -> Unit) {
    val baseContext = LocalContext.current
    val baseConfig = LocalConfiguration.current
    val locale = remember(language) { language.toLocale() }
    val localizedConfig = remember(baseConfig, locale) {
        Configuration(baseConfig).apply {
            setLocale(locale)
            setLocales(LocaleList(locale))
        }
    }
    val localizedResources = remember(baseContext, localizedConfig) {
        baseContext.createConfigurationContext(localizedConfig).resources
    }
    val wrappedContext = remember(baseContext, localizedResources) {
        object : ContextWrapper(baseContext) {
            override fun getResources(): Resources = localizedResources
            override fun getAssets(): AssetManager = localizedResources.assets
        }
    }
    CompositionLocalProvider(
        LocalConfiguration provides localizedConfig,
        LocalResources provides localizedResources,
        LocalContext provides wrappedContext,
        content = content,
    )
}
