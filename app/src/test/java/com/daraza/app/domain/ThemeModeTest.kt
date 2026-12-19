package com.daraza.app.domain

import com.daraza.app.domain.model.ThemeMode
import com.daraza.app.ui.theme.resolveIsDark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeModeTest {

    @Test fun storageValuesAreStable() {
        // These strings are persisted on users' devices: changing them would reset preferences.
        assertEquals("system", ThemeMode.SYSTEM.storageValue)
        assertEquals("light", ThemeMode.LIGHT.storageValue)
        assertEquals("dark", ThemeMode.DARK.storageValue)
    }

    @Test fun everyModeRoundTripsThroughStorage() {
        ThemeMode.entries.forEach { mode ->
            assertEquals(mode, ThemeMode.fromStorageValue(mode.storageValue))
        }
    }

    @Test fun missingOrUnknownValuesFallBackToSystem() {
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromStorageValue(null))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromStorageValue(""))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromStorageValue("sepia"))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromStorageValue("DARK"))
    }

    @Test fun defaultIsSystem() = assertEquals(ThemeMode.SYSTEM, ThemeMode.Default)

    @Test fun systemModeFollowsTheDevice() {
        assertTrue(ThemeMode.SYSTEM.resolveIsDark(systemIsDark = true))
        assertFalse(ThemeMode.SYSTEM.resolveIsDark(systemIsDark = false))
    }

    @Test fun explicitModesIgnoreTheDevice() {
        assertFalse(ThemeMode.LIGHT.resolveIsDark(systemIsDark = true))
        assertFalse(ThemeMode.LIGHT.resolveIsDark(systemIsDark = false))
        assertTrue(ThemeMode.DARK.resolveIsDark(systemIsDark = true))
        assertTrue(ThemeMode.DARK.resolveIsDark(systemIsDark = false))
    }
}
