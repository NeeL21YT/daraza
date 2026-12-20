package com.daraza.app.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.daraza.app.data.repository.DataStoreSettingsRepository
import com.daraza.app.domain.model.AppLanguage
import com.daraza.app.domain.model.NotificationPreferences
import com.daraza.app.domain.model.TextSize
import com.daraza.app.domain.model.ThemeMode
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class DataStoreSettingsRepositoryTest {

    private lateinit var dir: File

    @Before fun setUp() {
        dir = Files.createTempDirectory("daraza-settings").toFile()
    }

    @After fun tearDown() {
        dir.deleteRecursively()
    }

    private fun file() = File(dir, "settings.preferences_pb")

    @Test fun defaultsToSystemWhenNothingIsSaved() = runTest {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val store = PreferenceDataStoreFactory.create(scope = scope) { file() }
        assertEquals(ThemeMode.SYSTEM, DataStoreSettingsRepository(store).themeMode.first())
        scope.coroutineContext[Job]!!.cancel()
    }

    @Test fun savedThemeSurvivesRecreatingTheStore() = runTest {
        // First "process": write the preference.
        val scope1 = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val store1 = PreferenceDataStoreFactory.create(scope = scope1) { file() }
        DataStoreSettingsRepository(store1).setThemeMode(ThemeMode.DARK)
        scope1.coroutineContext[Job]!!.cancel()

        // Second "process": a brand-new store reading the same file.
        val scope2 = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val store2 = PreferenceDataStoreFactory.create(scope = scope2) { file() }
        assertEquals(ThemeMode.DARK, DataStoreSettingsRepository(store2).themeMode.first())
        scope2.coroutineContext[Job]!!.cancel()
    }

    @Test fun eachModeCanBeSavedAndReadBack() = runTest {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val repository = DataStoreSettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { file() })
        ThemeMode.entries.forEach { mode ->
            repository.setThemeMode(mode)
            assertEquals(mode, repository.themeMode.first())
        }
        scope.coroutineContext[Job]!!.cancel()
    }

    @Test fun textSizeDefaultsToStandardAndSurvivesRecreatingTheStore() = runTest {
        val scope1 = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val repo1 = DataStoreSettingsRepository(PreferenceDataStoreFactory.create(scope = scope1) { file() })
        assertEquals(TextSize.STANDARD, repo1.textSize.first())
        repo1.setTextSize(TextSize.EXTRA_LARGE)
        scope1.coroutineContext[Job]!!.cancel()

        val scope2 = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val repo2 = DataStoreSettingsRepository(PreferenceDataStoreFactory.create(scope = scope2) { file() })
        assertEquals(TextSize.EXTRA_LARGE, repo2.textSize.first())
        scope2.coroutineContext[Job]!!.cancel()
    }

    @Test fun themeAndTextSizeAreIndependent() = runTest {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val repo = DataStoreSettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { file() })
        repo.setThemeMode(ThemeMode.DARK)
        repo.setTextSize(TextSize.LARGE)
        assertEquals(ThemeMode.DARK, repo.themeMode.first())
        assertEquals(TextSize.LARGE, repo.textSize.first())
        scope.coroutineContext[Job]!!.cancel()
    }

    @Test fun corruptStoredValueFallsBackToSystem() = runTest {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val store = PreferenceDataStoreFactory.create(scope = scope) { file() }
        store.edit { it[stringPreferencesKey("theme_mode")] = "neon-pink" }
        assertEquals(ThemeMode.SYSTEM, DataStoreSettingsRepository(store).themeMode.first())
        scope.coroutineContext[Job]!!.cancel()
    }

    @Test fun appLanguageDefaultsToEnglishAndPersistsHindi() = runTest {
        val scope1 = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val store1 = PreferenceDataStoreFactory.create(scope = scope1) { file() }
        val repo1 = DataStoreSettingsRepository(store1)
        assertEquals(AppLanguage.ENGLISH, repo1.appLanguage.first())
        repo1.setAppLanguage(AppLanguage.HINDI)
        scope1.coroutineContext[Job]!!.cancel()

        val scope2 = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val store2 = PreferenceDataStoreFactory.create(scope = scope2) { file() }
        assertEquals(AppLanguage.HINDI, DataStoreSettingsRepository(store2).appLanguage.first())
        scope2.coroutineContext[Job]!!.cancel()

        val scope3 = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val store3 = PreferenceDataStoreFactory.create(scope = scope3) { file() }
        store3.edit { it[stringPreferencesKey("app_language")] = "unknown-lang" }
        assertEquals(AppLanguage.ENGLISH, DataStoreSettingsRepository(store3).appLanguage.first())
        scope3.coroutineContext[Job]!!.cancel()
    }

    @Test fun onboardingIsShownUntilCompletedIsPersisted() = runTest {
        val scope1 = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val repo1 = DataStoreSettingsRepository(PreferenceDataStoreFactory.create(scope = scope1) { file() })
        assertEquals(false, repo1.onboardingCompleted.first())
        repo1.setOnboardingCompleted(true)
        scope1.coroutineContext[Job]!!.cancel()

        val scope2 = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val repo2 = DataStoreSettingsRepository(PreferenceDataStoreFactory.create(scope = scope2) { file() })
        assertEquals(true, repo2.onboardingCompleted.first())
        scope2.coroutineContext[Job]!!.cancel()
    }

    @Test fun notificationPreferencesDefaultAndPersist() = runTest {
        val scope1 = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val store1 = PreferenceDataStoreFactory.create(scope = scope1) { file() }
        val repo1 = DataStoreSettingsRepository(store1)
        assertEquals(NotificationPreferences(), repo1.notificationPreferences.first())

        val updated = NotificationPreferences(
            enabled = true,
            collectDayEnabled = false,
            overdueEnabled = true,
            dueSoonDays = 7,
            reminderHour = 18,
        )
        repo1.setNotificationPreferences(updated)
        scope1.coroutineContext[Job]!!.cancel()

        val scope2 = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val store2 = PreferenceDataStoreFactory.create(scope = scope2) { file() }
        assertEquals(updated, DataStoreSettingsRepository(store2).notificationPreferences.first())
        scope2.coroutineContext[Job]!!.cancel()
    }
}
