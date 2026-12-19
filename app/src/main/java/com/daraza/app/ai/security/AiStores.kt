package com.daraza.app.ai.security

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore

// Separate files so ciphertext and PIN hashes are isolated from ordinary settings.
private val Context.credentialDataStore: DataStore<Preferences> by preferencesDataStore(name = "ai_credentials")
private val Context.pinDataStore: DataStore<Preferences> by preferencesDataStore(name = "ai_pin")

fun credentialBlobStore(context: Context): CredentialBlobStore = DataStoreCredentialBlobStore(context.applicationContext.credentialDataStore)
fun pinStore(context: Context): PinStore = DataStorePinStore(context.applicationContext.pinDataStore)
