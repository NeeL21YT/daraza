package com.daraza.app.ai

import com.daraza.app.ai.provider.ProviderId
import com.daraza.app.ai.security.BiometricOutcome
import com.daraza.app.ai.security.CredentialRevealService
import com.daraza.app.ai.security.InMemoryCredentialBlobStore
import com.daraza.app.ai.security.InMemoryPinStore
import com.daraza.app.ai.security.PinCheck
import com.daraza.app.ai.security.PinHasher
import com.daraza.app.ai.security.PinManager
import com.daraza.app.ai.security.PinSetResult
import com.daraza.app.ai.security.RevealResult
import com.daraza.app.ai.security.SecureCredentialManager
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DarazaPinTest {
    private val clock = MutableClock()
    private val store = InMemoryPinStore()
    private val pin = PinManager(store, FastHasher(), clock)

    @Test fun `no PIN until set`() = runTest {
        assertFalse(pin.isSet())
        assertEquals(PinCheck.NotSet, pin.verify("1234"))
    }

    @Test fun `correct PIN verifies and wrong PIN does not`() = runTest {
        assertEquals(PinSetResult.Done, pin.set("482913"))
        assertEquals(PinCheck.Correct, pin.verify("482913"))
        assertEquals(PinCheck.Wrong(4), pin.verify("000000"))
    }

    @Test fun `format is 4 to 8 digits`() = runTest {
        for (bad in listOf("", "123", "123456789", "12a456", "12 34", "١٢٣٤")) assertEquals(bad, PinSetResult.InvalidFormat, pin.set(bad))
        assertFalse(pin.isSet())
        assertEquals(PinSetResult.Done, pin.set("1234"))
        assertEquals(PinSetResult.Done, pin.set("12345678", currentPin = "1234"))
    }

    @Test fun `the PIN is stored only as a salted hash`() = runTest {
        pin.set("482913")
        val r = store.get()!!
        assertEquals(32, r.hash.size)
        assertEquals(16, r.salt.size)
        assertFalse(String(r.hash, Charsets.ISO_8859_1).contains("482913"))
        assertEquals(2_000, r.iterations)
    }

    @Test fun `each PIN gets a unique salt and therefore a different hash`() = runTest {
        pin.set("482913"); val a = store.get()!!
        pin.set("482913", "482913"); val b = store.get()!!
        assertTrue(a.salt.toList() != b.salt.toList())
        assertTrue(a.hash.toList() != b.hash.toList())
    }

    @Test fun `five wrong attempts lock out and even the right PIN is refused`() = runTest {
        pin.set("482913")
        repeat(4) { assertTrue(pin.verify("111111") is PinCheck.Wrong) }
        assertEquals(PinCheck.LockedOut(30), pin.verify("111111"))
        assertEquals(PinCheck.LockedOut(30), pin.verify("482913"))
        clock.millis += 29_000
        assertTrue(pin.verify("482913") is PinCheck.LockedOut)
        clock.millis += 2_000
        assertEquals(PinCheck.Correct, pin.verify("482913"))
    }

    @Test fun `lockouts escalate and a correct entry resets them`() = runTest {
        pin.set("482913")
        suspend fun lock(): Long { var last: PinCheck = PinCheck.NotSet; repeat(5) { last = pin.verify("999999") }; return (last as PinCheck.LockedOut).remainingSeconds }
        assertEquals(30, lock()); clock.millis += 31_000
        assertEquals(120, lock()); clock.millis += 121_000
        assertEquals(PinCheck.Correct, pin.verify("482913"))
        assertEquals(30, lock()) // reset by the successful entry
    }

    @Test fun `lockout survives a restart because it is persisted`() = runTest {
        pin.set("482913")
        repeat(5) { pin.verify("999999") }
        val restarted = PinManager(store, FastHasher(), clock)
        assertTrue(restarted.verify("482913") is PinCheck.LockedOut)
    }

    @Test fun `changing or removing a PIN needs the current one`() = runTest {
        pin.set("482913")
        assertEquals(PinSetResult.WrongCurrentPin, pin.set("111111", currentPin = "000000"))
        assertEquals(PinSetResult.WrongCurrentPin, pin.remove("000000"))
        assertEquals(PinSetResult.Done, pin.set("111111", currentPin = "482913"))
        assertEquals(PinCheck.Correct, pin.verify("111111"))
        assertEquals(PinSetResult.Done, pin.remove("111111"))
        assertFalse(pin.isSet())
    }

    @Test fun `real hasher is deterministic and calibration stays within bounds`() {
        val hasher = PinHasher(targetMillis = 20)
        val salt = ByteArray(16) { it.toByte() }
        assertEquals(hasher.hash("1234".toCharArray(), salt, 1000).toList(), hasher.hash("1234".toCharArray(), salt, 1000).toList())
        val n = hasher.calibrate()
        assertTrue(n in PinHasher.MIN_ITERATIONS..PinHasher.MAX_ITERATIONS)
    }

    // ---------------------------------------------------------------- reveal gate

    private val credentials = SecureCredentialManager(testCipher(), InMemoryCredentialBlobStore())
    private val reveal = CredentialRevealService(credentials, pin)
    private val key = "AIzaSyD-abcdefghijklmnopqrstuvwxyz012345"

    @Test fun `reveal needs a successful device authentication`() = runTest {
        credentials.save(ProviderId.GEMINI, key)
        assertEquals(RevealResult.Revealed(key), reveal.revealWithDeviceAuth(ProviderId.GEMINI, BiometricOutcome.Success))
        for (o in listOf(BiometricOutcome.Cancelled, BiometricOutcome.UsePin, BiometricOutcome.Unavailable, BiometricOutcome.LockedOut(false), BiometricOutcome.Failed(5))) {
            assertEquals(o.toString(), RevealResult.NotAuthenticated, reveal.revealWithDeviceAuth(ProviderId.GEMINI, o))
        }
    }

    @Test fun `reveal with the PIN`() = runTest {
        credentials.save(ProviderId.SARVAM, "sarvam-key-1234567890")
        assertEquals(RevealResult.NoPinSet, reveal.revealWithPin(ProviderId.SARVAM, "1234"))
        pin.set("482913")
        assertEquals(RevealResult.WrongPin(4), reveal.revealWithPin(ProviderId.SARVAM, "000000"))
        assertEquals(RevealResult.Revealed("sarvam-key-1234567890"), reveal.revealWithPin(ProviderId.SARVAM, "482913"))
    }

    @Test fun `PIN lockout blocks reveal`() = runTest {
        credentials.save(ProviderId.GEMINI, key)
        pin.set("482913")
        repeat(5) { reveal.revealWithPin(ProviderId.GEMINI, "000000") }
        assertTrue(reveal.revealWithPin(ProviderId.GEMINI, "482913") is RevealResult.PinLockedOut)
    }

    @Test fun `reveal reports missing and unrecoverable credentials`() = runTest {
        assertEquals(RevealResult.NothingStored, reveal.revealWithDeviceAuth(ProviderId.GEMINI, BiometricOutcome.Success))
        val keys = MemoryKeySource()
        val c = SecureCredentialManager(testCipher(keys), InMemoryCredentialBlobStore())
        c.save(ProviderId.GEMINI, key); keys.key = null
        assertEquals(RevealResult.Unrecoverable, CredentialRevealService(c, pin).revealWithDeviceAuth(ProviderId.GEMINI, BiometricOutcome.Success))
    }

    @Test fun `Revealed never prints the key`() {
        assertFalse(RevealResult.Revealed(key).toString().contains("AIza"))
    }
}
