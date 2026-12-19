package com.daraza.app.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore

/** Process-wide singleton DataStore for user preferences. */
val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "daraza_settings")
