package com.daraza.app.ai.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * A non-exportable AES-256 key in the Android Keystore. It does NOT require user authentication per use, because the app
 * must decrypt a key internally for every request; the reveal gate (biometric/PIN) is enforced separately by the app.
 */
class AndroidKeystoreKeySource(private val alias: String = DEFAULT_ALIAS) : KeySource {

    private fun store(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    override fun getExisting(): SecretKey? = try {
        store().getKey(alias, null) as? SecretKey
    } catch (e: GeneralSecurityException) {
        throw e
    } catch (e: RuntimeException) {
        throw java.security.KeyStoreException("Keystore unavailable", e)
    }

    override fun getOrCreate(): SecretKey {
        getExisting()?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    override fun delete() {
        try {
            val ks = store()
            if (ks.containsAlias(alias)) ks.deleteEntry(alias)
        } catch (_: Exception) {
            // Nothing more to do: the ciphertext is already gone or unreadable.
        }
    }

    companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val DEFAULT_ALIAS = "daraza.ai.credentials.v1"
    }
}
