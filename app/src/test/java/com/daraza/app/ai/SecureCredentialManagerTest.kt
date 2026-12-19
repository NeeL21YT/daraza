package com.daraza.app.ai

import com.daraza.app.ai.provider.ProviderId
import com.daraza.app.ai.security.AesGcmCipher
import com.daraza.app.ai.security.CredentialLoad
import com.daraza.app.ai.security.CredentialUnrecoverableException
import com.daraza.app.ai.security.EncryptedBlob
import com.daraza.app.ai.security.InMemoryCredentialBlobStore
import com.daraza.app.ai.security.KeyProblem
import com.daraza.app.ai.security.SaveResult
import com.daraza.app.ai.security.SecureCredentialManager
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SecureCredentialManagerTest {
    private val keys = MemoryKeySource()
    private val cipher = testCipher(keys)
    private val store = InMemoryCredentialBlobStore()
    private val manager = SecureCredentialManager(cipher, store)
    private val geminiKey = "AIzaSyD-abcdefghijklmnopqrstuvwxyz012345"

    @Test fun `save then load round trips`() = runTest {
        assertEquals(SaveResult.Saved, manager.save(ProviderId.GEMINI, geminiKey))
        assertEquals(CredentialLoad.Present(geminiKey), manager.load(ProviderId.GEMINI))
    }

    @Test fun `nothing stored means Missing`() = runTest {
        assertEquals(CredentialLoad.Missing, manager.load(ProviderId.SARVAM))
    }

    @Test fun `stored bytes never contain the plaintext key`() = runTest {
        manager.save(ProviderId.GEMINI, geminiKey)
        val blob = store.get(ProviderId.GEMINI)!!
        assertFalse(String(blob.ciphertext, Charsets.ISO_8859_1).contains("AIza"))
        assertFalse(String(blob.ciphertext, Charsets.ISO_8859_1).contains(geminiKey.takeLast(8)))
        assertEquals(12, blob.iv.size)
    }

    @Test fun `every encryption uses a fresh IV`() {
        val ivs = (1..300).map { cipher.encrypt("same".toByteArray(), "aad".toByteArray()).iv.toList() }.toSet()
        assertEquals(300, ivs.size)
        val cts = (1..20).map { cipher.encrypt("same".toByteArray(), "aad".toByteArray()).ciphertext.toList() }.toSet()
        assertEquals(20, cts.size)
    }

    @Test fun `replacing a key stores a different ciphertext and the new value wins`() = runTest {
        manager.save(ProviderId.GEMINI, geminiKey)
        val first = store.get(ProviderId.GEMINI)!!.ciphertext.toList()
        manager.save(ProviderId.GEMINI, "AIzaSyNEWNEWNEWNEWNEWNEWNEWNEWNEW0000")
        assertNotEquals(first, store.get(ProviderId.GEMINI)!!.ciphertext.toList())
        assertEquals(CredentialLoad.Present("AIzaSyNEWNEWNEWNEWNEWNEWNEWNEWNEW0000"), manager.load(ProviderId.GEMINI))
    }

    @Test fun `providers are independent`() = runTest {
        manager.save(ProviderId.GEMINI, geminiKey)
        manager.save(ProviderId.SARVAM, "sk_sarvam_1234567890abcdef")
        manager.delete(ProviderId.GEMINI)
        assertEquals(CredentialLoad.Missing, manager.load(ProviderId.GEMINI))
        assertTrue(manager.load(ProviderId.SARVAM) is CredentialLoad.Present)
        assertEquals(0, keys.deleted) // the shared key survives while another credential needs it
    }

    @Test fun `deleting the last credential destroys the encryption key`() = runTest {
        manager.save(ProviderId.GEMINI, geminiKey)
        manager.delete(ProviderId.GEMINI)
        assertNull(keys.key)
        assertEquals(CredentialLoad.Missing, manager.load(ProviderId.GEMINI))
    }

    @Test fun `ciphertext moved to another provider slot fails authentication`() = runTest {
        manager.save(ProviderId.GEMINI, geminiKey)
        store.put(ProviderId.SARVAM, store.get(ProviderId.GEMINI)!!)
        assertEquals(CredentialLoad.Unrecoverable, manager.load(ProviderId.SARVAM))
    }

    @Test fun `tampered ciphertext is unrecoverable and never plaintext`() = runTest {
        manager.save(ProviderId.GEMINI, geminiKey)
        val blob = store.get(ProviderId.GEMINI)!!
        val bad = blob.ciphertext.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        store.put(ProviderId.GEMINI, EncryptedBlob(blob.iv, bad))
        assertEquals(CredentialLoad.Unrecoverable, manager.load(ProviderId.GEMINI))
        assertNull(manager.maskedPreview(ProviderId.GEMINI))
    }

    @Test fun `truncated or empty stored data is unrecoverable`() = runTest {
        store.put(ProviderId.GEMINI, EncryptedBlob(ByteArray(0), ByteArray(0)))
        assertEquals(CredentialLoad.Unrecoverable, manager.load(ProviderId.GEMINI))
        store.put(ProviderId.GEMINI, EncryptedBlob(ByteArray(12), ByteArray(5)))
        assertEquals(CredentialLoad.Unrecoverable, manager.load(ProviderId.GEMINI))
    }

    @Test fun `missing or invalidated keystore key is unrecoverable and re-entry works`() = runTest {
        manager.save(ProviderId.GEMINI, geminiKey)
        keys.key = null // key lost: reinstall, device security change, Keystore wipe
        assertEquals(CredentialLoad.Unrecoverable, manager.load(ProviderId.GEMINI))
        assertEquals(SaveResult.Saved, manager.save(ProviderId.GEMINI, geminiKey))
        assertEquals(CredentialLoad.Present(geminiKey), manager.load(ProviderId.GEMINI))
    }

    @Test fun `a different key cannot decrypt`() {
        val blob = cipher.encrypt("secret".toByteArray(), "a".toByteArray())
        val other = AesGcmCipher(MemoryKeySource())
        other.encrypt("x".toByteArray(), "a".toByteArray()) // creates the other key
        try { other.decrypt(blob, "a".toByteArray()); fail() } catch (_: CredentialUnrecoverableException) {}
    }

    @Test fun `masking shows only first four and last four`() {
        assertEquals("AIza••••••••••••2345", SecureCredentialManager.mask(geminiKey))
        assertEquals("••••••••", SecureCredentialManager.mask("short"))
    }

    @Test fun `masked preview is computed from the decrypted key`() = runTest {
        manager.save(ProviderId.GEMINI, geminiKey)
        assertEquals("AIza••••••••••••2345", manager.maskedPreview(ProviderId.GEMINI))
    }

    @Test fun `pasted whitespace and quotes are trimmed`() = runTest {
        manager.save(ProviderId.GEMINI, "  \"$geminiKey\"\n")
        assertEquals(CredentialLoad.Present(geminiKey), manager.load(ProviderId.GEMINI))
    }

    @Test fun `invalid keys are rejected and nothing is stored`() = runTest {
        assertEquals(SaveResult.Rejected(KeyProblem.EMPTY), manager.save(ProviderId.GEMINI, "   "))
        assertEquals(SaveResult.Rejected(KeyProblem.TOO_SHORT), manager.save(ProviderId.GEMINI, "abc"))
        assertEquals(SaveResult.Rejected(KeyProblem.INVALID_CHARACTERS), manager.save(ProviderId.GEMINI, "AIza with spaces inside 12345"))
        assertEquals(SaveResult.Rejected(KeyProblem.TOO_LONG), manager.save(ProviderId.GEMINI, "a".repeat(600)))
        assertEquals(CredentialLoad.Missing, manager.load(ProviderId.GEMINI))
    }

    @Test fun `a failing cipher never falls back to plaintext`() = runTest {
        val broken = object : com.daraza.app.ai.security.CredentialCipher {
            override fun encrypt(plaintext: ByteArray, aad: ByteArray): EncryptedBlob = throw CredentialUnrecoverableException("no keystore")
            override fun decrypt(blob: EncryptedBlob, aad: ByteArray): ByteArray = throw CredentialUnrecoverableException("no keystore")
            override fun deleteKey() {}
        }
        val m = SecureCredentialManager(broken, store)
        assertEquals(SaveResult.StorageFailed, m.save(ProviderId.GEMINI, geminiKey))
        assertNull(store.get(ProviderId.GEMINI))
    }

    @Test fun `Present never prints the key`() {
        assertFalse(CredentialLoad.Present(geminiKey).toString().contains("AIza"))
    }
}
