package com.daraza.app.ai.security

import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What is stored for the Daraza PIN: a salted PBKDF2 hash only. The PIN itself and any key derived from it never persist. */
data class PinRecord(
    val salt: ByteArray,
    val hash: ByteArray,
    val iterations: Int,
    val failedAttempts: Int = 0,
    val lockoutLevel: Int = 0,
    val lockedUntilMillis: Long = 0L,
)

interface PinStore {
    suspend fun get(): PinRecord?
    suspend fun put(record: PinRecord)
    suspend fun clear()
}

class DataStorePinStore(private val dataStore: DataStore<Preferences>) : PinStore {
    private val salt = stringPreferencesKey("pin_salt")
    private val hash = stringPreferencesKey("pin_hash")
    private val iterations = longPreferencesKey("pin_iterations")
    private val failed = longPreferencesKey("pin_failed")
    private val level = longPreferencesKey("pin_level")
    private val until = longPreferencesKey("pin_locked_until")

    override suspend fun get(): PinRecord? {
        val p = dataStore.data.first()
        val s = p[salt] ?: return null
        val h = p[hash] ?: return null
        return try {
            PinRecord(
                Base64.decode(s, Base64.NO_WRAP), Base64.decode(h, Base64.NO_WRAP), (p[iterations] ?: return null).toInt(),
                (p[failed] ?: 0L).toInt(), (p[level] ?: 0L).toInt(), p[until] ?: 0L,
            )
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    override suspend fun put(record: PinRecord) {
        dataStore.edit {
            it[salt] = Base64.encodeToString(record.salt, Base64.NO_WRAP)
            it[hash] = Base64.encodeToString(record.hash, Base64.NO_WRAP)
            it[iterations] = record.iterations.toLong()
            it[failed] = record.failedAttempts.toLong()
            it[level] = record.lockoutLevel.toLong()
            it[until] = record.lockedUntilMillis
        }
    }

    override suspend fun clear() {
        dataStore.edit { it.remove(salt); it.remove(hash); it.remove(iterations); it.remove(failed); it.remove(level); it.remove(until) }
    }
}

class InMemoryPinStore : PinStore {
    private var record: PinRecord? = null
    override suspend fun get() = record
    override suspend fun put(record: PinRecord) { this.record = record }
    override suspend fun clear() { record = null }
}

/** Password hashing with the platform's PBKDF2WithHmacSHA256. */
open class PinHasher(private val targetMillis: Long = 150) {
    open fun hash(pin: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(pin, salt, iterations, 256)
        try {
            return SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    /** Measures THIS device and picks an iteration count that costs roughly [targetMillis], within safe bounds. */
    open fun calibrate(): Int {
        val probe = 20_000
        val salt = ByteArray(16)
        hash("000000".toCharArray(), salt, 1_000) // warm-up
        val start = System.nanoTime()
        hash("000000".toCharArray(), salt, probe)
        val elapsedMs = ((System.nanoTime() - start) / 1_000_000.0).coerceAtLeast(1.0)
        val scaled = (probe * (targetMillis / elapsedMs)).toLong()
        return scaled.coerceIn(MIN_ITERATIONS.toLong(), MAX_ITERATIONS.toLong()).toInt()
    }

    companion object {
        const val ALGORITHM = "PBKDF2WithHmacSHA256"
        const val MIN_ITERATIONS = 120_000
        const val MAX_ITERATIONS = 600_000
    }
}

sealed interface PinCheck {
    data object Correct : PinCheck
    data class Wrong(val attemptsLeft: Int) : PinCheck
    data class LockedOut(val remainingSeconds: Long) : PinCheck
    data object NotSet : PinCheck
}

sealed interface PinSetResult {
    data object Done : PinSetResult
    data object InvalidFormat : PinSetResult
    data object WrongCurrentPin : PinSetResult
    data class LockedOut(val remainingSeconds: Long) : PinSetResult
}

/**
 * The optional Daraza PIN: an alternative way to authorise revealing a key. 4-8 digits, salted PBKDF2-HMAC-SHA256 with
 * a device-calibrated iteration count, constant-time comparison, and escalating lockouts after repeated failures.
 * The PIN is never used as an encryption key.
 */
class PinManager(
    private val store: PinStore,
    private val hasher: PinHasher = PinHasher(),
    private val clock: Clock = Clock.systemUTC(),
    private val random: SecureRandom = SecureRandom(),
) {
    private val lock = Mutex()

    suspend fun isSet(): Boolean = store.get() != null

    suspend fun set(pin: String, currentPin: String? = null): PinSetResult = lock.withLock {
        if (!isValidFormat(pin)) return@withLock PinSetResult.InvalidFormat
        if (store.get() != null) {
            when (val check = checkLocked(currentPin ?: "")) {
                PinCheck.Correct, PinCheck.NotSet -> Unit
                is PinCheck.LockedOut -> return@withLock PinSetResult.LockedOut(check.remainingSeconds)
                is PinCheck.Wrong -> return@withLock PinSetResult.WrongCurrentPin
            }
        }
        val salt = ByteArray(16).also(random::nextBytes)
        val iterations = hasher.calibrate()
        store.put(PinRecord(salt, hasher.hash(pin.toCharArray(), salt, iterations), iterations))
        PinSetResult.Done
    }

    suspend fun remove(currentPin: String): PinSetResult = lock.withLock {
        when (val check = checkLocked(currentPin)) {
            PinCheck.Correct, PinCheck.NotSet -> { store.clear(); PinSetResult.Done }
            is PinCheck.LockedOut -> PinSetResult.LockedOut(check.remainingSeconds)
            is PinCheck.Wrong -> PinSetResult.WrongCurrentPin
        }
    }

    suspend fun verify(pin: String): PinCheck = lock.withLock { checkLocked(pin) }

    suspend fun lockoutRemainingSeconds(): Long = lock.withLock {
        val r = store.get() ?: return@withLock 0L
        remaining(r)
    }

    private fun remaining(r: PinRecord): Long = ((r.lockedUntilMillis - clock.millis()) / 1000.0).let { if (it <= 0) 0L else Math.ceil(it).toLong() }

    /** Must run under [lock]. */
    private suspend fun checkLocked(pin: String): PinCheck {
        val record = store.get() ?: return PinCheck.NotSet
        val left = remaining(record)
        if (left > 0) return PinCheck.LockedOut(left)
        val candidate = hasher.hash(pin.toCharArray(), record.salt, record.iterations)
        if (MessageDigest.isEqual(candidate, record.hash)) {
            if (record.failedAttempts != 0 || record.lockoutLevel != 0 || record.lockedUntilMillis != 0L) {
                store.put(record.copy(failedAttempts = 0, lockoutLevel = 0, lockedUntilMillis = 0))
            }
            return PinCheck.Correct
        }
        val failed = record.failedAttempts + 1
        if (failed >= MAX_ATTEMPTS) {
            val seconds = LOCKOUT_SECONDS[record.lockoutLevel.coerceAtMost(LOCKOUT_SECONDS.lastIndex)]
            store.put(record.copy(failedAttempts = 0, lockoutLevel = record.lockoutLevel + 1, lockedUntilMillis = clock.millis() + seconds * 1000))
            return PinCheck.LockedOut(seconds)
        }
        store.put(record.copy(failedAttempts = failed))
        return PinCheck.Wrong(MAX_ATTEMPTS - failed)
    }

    companion object {
        const val MAX_ATTEMPTS = 5
        val LOCKOUT_SECONDS = longArrayOf(30, 120, 600, 1800, 3600)
        fun isValidFormat(pin: String) = pin.length in 4..8 && pin.all { it in '0'..'9' }
    }
}
