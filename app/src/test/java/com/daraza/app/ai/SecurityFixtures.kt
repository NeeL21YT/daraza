package com.daraza.app.ai

import com.daraza.app.ai.security.AesGcmCipher
import com.daraza.app.ai.security.KeySource
import com.daraza.app.ai.security.PinHasher
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** An in-memory AES-256 key standing in for the Keystore (the Keystore itself is exercised by the instrumented tests). */
class MemoryKeySource : KeySource {
    var key: SecretKey? = null
    var deleted = 0
    override fun getOrCreate(): SecretKey = key ?: KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { key = it }
    override fun getExisting(): SecretKey? = key
    override fun delete() { key = null; deleted++ }
}

fun testCipher(keys: MemoryKeySource = MemoryKeySource()) = AesGcmCipher(keys)

/** Cheap hashing so lockout tests run fast; the real calibration is covered separately. */
class FastHasher : PinHasher() {
    override fun calibrate() = 2_000
}

class MutableClock(var millis: Long = 1_700_000_000_000L) : Clock() {
    override fun getZone() = ZoneOffset.UTC
    override fun withZone(zone: java.time.ZoneId?) = this
    override fun instant(): Instant = Instant.ofEpochMilli(millis)
    override fun millis() = millis
}
