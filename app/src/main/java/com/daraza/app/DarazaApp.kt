package com.daraza.app

import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.daraza.app.core.common.LocalSnackbar
import com.daraza.app.core.navigation.DarazaBottomBar
import com.daraza.app.core.navigation.DarazaDestination
import com.daraza.app.core.navigation.DarazaNavHost
import com.daraza.app.core.navigation.Routes
import com.daraza.app.core.navigation.navigateToTopLevel
import kotlinx.coroutines.launch

/** App shell: bottom navigation, snackbars and the navigation graph. */
@Composable
fun DarazaApp() {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val route = backStackEntry?.destination?.route
    val current = DarazaDestination.fromRoute(route)

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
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
