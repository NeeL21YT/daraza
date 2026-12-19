package com.daraza.app.ai.security

import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.daraza.app.ai.provider.ProviderId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** Persists ONLY ciphertext + IV (as Base64), never a key in the clear. */
interface CredentialBlobStore {
    suspend fun get(provider: ProviderId): EncryptedBlob?
    suspend fun put(provider: ProviderId, blob: EncryptedBlob)
    suspend fun remove(provider: ProviderId)
    fun observePresent(): Flow<Set<ProviderId>>
}

class DataStoreCredentialBlobStore(private val dataStore: DataStore<Preferences>) : CredentialBlobStore {
    private fun ivKey(p: ProviderId) = stringPreferencesKey("${p.name.lowercase()}_iv")
    private fun ctKey(p: ProviderId) = stringPreferencesKey("${p.name.lowercase()}_ct")

    override suspend fun get(provider: ProviderId): EncryptedBlob? {
        val prefs = try { dataStore.data.first() } catch (_: Exception) { return null }
        return decode(prefs[ivKey(provider)], prefs[ctKey(provider)], provider)
    }

    override suspend fun put(provider: ProviderId, blob: EncryptedBlob) {
        dataStore.edit {
            it[ivKey(provider)] = Base64.encodeToString(blob.iv, Base64.NO_WRAP)
            it[ctKey(provider)] = Base64.encodeToString(blob.ciphertext, Base64.NO_WRAP)
        }
    }

    override suspend fun remove(provider: ProviderId) {
        dataStore.edit { it.remove(ivKey(provider)); it.remove(ctKey(provider)) }
    }

    override fun observePresent(): Flow<Set<ProviderId>> = dataStore.data.map { prefs ->
        ProviderId.entries.filter { prefs[ctKey(it)] != null || prefs[ivKey(it)] != null }.toSet()
    }

    private fun decode(iv: String?, ct: String?, provider: ProviderId): EncryptedBlob? {
        if (iv == null && ct == null) return null
        // Half-present or non-Base64 data is corruption: surface a blob that fails authentication rather than pretending "empty".
        return try {
            EncryptedBlob(Base64.decode(iv ?: "", Base64.NO_WRAP), Base64.decode(ct ?: "", Base64.NO_WRAP))
        } catch (_: IllegalArgumentException) {
            EncryptedBlob(ByteArray(0), ByteArray(0))
        }
    }

}

/** For tests. */
class InMemoryCredentialBlobStore : CredentialBlobStore {
    private val state = MutableStateFlow<Map<ProviderId, EncryptedBlob>>(emptyMap())
    override suspend fun get(provider: ProviderId) = state.value[provider]
    override suspend fun put(provider: ProviderId, blob: EncryptedBlob) { state.value = state.value + (provider to blob) }
    override suspend fun remove(provider: ProviderId) { state.value = state.value - provider }
    override fun observePresent(): Flow<Set<ProviderId>> = state.map { it.keys }
}
