package com.daraza.app.ai.security

import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** IV and ciphertext (which includes the GCM authentication tag) of one encryption. A fresh IV is generated every time. */
class EncryptedBlob(val iv: ByteArray, val ciphertext: ByteArray)

/** The credential can never be read again (corrupted data, missing/invalidated key, failed authentication). The user must re-enter it. */
class CredentialUnrecoverableException(message: String, cause: Throwable? = null) : Exception(message, cause)

interface CredentialCipher {
    fun encrypt(plaintext: ByteArray, aad: ByteArray): EncryptedBlob

    /** @throws CredentialUnrecoverableException whenever the plaintext cannot be produced AND authenticated. */
    fun decrypt(blob: EncryptedBlob, aad: ByteArray): ByteArray

    /** Destroys the key (used when the last credential is deleted). */
    fun deleteKey()
}

/** Where the AES key lives. On Android this is the hardware-backed Keystore; tests use an in-memory key. */
interface KeySource {
    fun getOrCreate(): SecretKey
    fun getExisting(): SecretKey?
    fun delete()
}

/**
 * AES-256-GCM with the platform `Cipher` (no custom cryptography). The IV is produced by the provider's CSPRNG for every
 * encryption (never reused), and the provider name is bound in as additional authenticated data, so a ciphertext cannot be
 * moved from one provider's slot to another's. Any tampering fails the GCM tag check.
 */
class AesGcmCipher(private val keys: KeySource) : CredentialCipher {

    override fun encrypt(plaintext: ByteArray, aad: ByteArray): EncryptedBlob = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, keys.getOrCreate())
        cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(plaintext)
        val iv = cipher.iv
        check(iv != null && iv.size == IV_BYTES) { "Unexpected IV length" }
        EncryptedBlob(iv, ciphertext)
    } catch (e: GeneralSecurityException) {
        throw CredentialUnrecoverableException("Encryption failed", e)
    }

    override fun decrypt(blob: EncryptedBlob, aad: ByteArray): ByteArray {
        val key = try {
            keys.getExisting()
        } catch (e: GeneralSecurityException) {
            throw CredentialUnrecoverableException("Key unavailable", e)
        } ?: throw CredentialUnrecoverableException("Encryption key is missing")
        if (blob.iv.size != IV_BYTES || blob.ciphertext.size < TAG_BYTES) throw CredentialUnrecoverableException("Stored data is malformed")
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BYTES * 8, blob.iv))
            cipher.updateAAD(aad)
            cipher.doFinal(blob.ciphertext)
        } catch (e: GeneralSecurityException) {
            // Includes AEADBadTagException (corruption/tamper) and KeyPermanentlyInvalidatedException.
            throw CredentialUnrecoverableException("Stored data could not be decrypted", e)
        } catch (e: RuntimeException) {
            throw CredentialUnrecoverableException("Stored data could not be decrypted", e)
        }
    }

    override fun deleteKey() = keys.delete()

    companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BYTES = 16
        val random = SecureRandom()
    }
}
