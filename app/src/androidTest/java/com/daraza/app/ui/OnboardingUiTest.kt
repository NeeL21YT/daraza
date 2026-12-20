package com.daraza.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import com.daraza.app.DarazaApp
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.ui.theme.DarazaTheme
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Test

/** The first-run gate: onboarding replaces the shell, then completion persists and reveals the app. */
class OnboardingUiTest : UiTestBase() {

    private fun launchFirstRun() {
        sync { container.settingsRepository.setOnboardingCompleted(false) }
        rule.setContent {
            CompositionLocalProvider(LocalAppContainer provides container) {
                DarazaTheme(darkTheme = false) { DarazaApp(initialOnboardingCompleted = false) }
            }
        }
    }

    @Test fun walksAllThreePagesAndPersistsCompletion() {
        launchFirstRun()

        assertShown("Welcome to Daraza")
        tap("Continue")
        assertShown("Every loan, clearly tracked")
        tap("Continue")
        assertShown("Private by default")
        tap("Get started")

        waitForNoText("Private by default")
        waitForText("Overview")
        assertEquals(true, sync { container.settingsRepository.onboardingCompleted.first() })
    }

    @Test fun skipFinishesOnboarding() {
        launchFirstRun()

        assertShown("Welcome to Daraza")
        tap("Skip")

        waitForText("Overview")
        assertEquals(true, sync { container.settingsRepository.onboardingCompleted.first() })
    }
}
