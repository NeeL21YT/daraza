package com.daraza.app.data.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.daraza.app.BuildConfig
import com.daraza.app.data.local.DarazaDatabase
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.time.Instant
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Encrypted, portable database snapshots. The backup contains only SQLite data and
 * format metadata; credentials, caches and device-specific files are never copied.
 * The passphrase is required so a backup remains restorable after app reinstall.
 */
class BackupService(
    private val context: Context,
    private val database: DarazaDatabase,
) {
    private val mutex = Mutex()

    suspend fun createBackup(destination: OutputStream, passphrase: CharSequence): BackupResult =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                requirePassphrase(passphrase)
                val snapshot = File.createTempFile("daraza-backup-", ".sqlite", context.cacheDir)
                val payload = File.createTempFile("daraza-backup-", ".zip", context.cacheDir)
                try {
                    checkpointAndCopyDatabase(snapshot)
                    ZipOutputStream(BufferedOutputStream(FileOutputStream(payload))).use { zip ->
                        zip.putNextEntry(ZipEntry(METADATA_ENTRY))
                        Properties().apply {
                            setProperty("formatVersion", FORMAT_VERSION.toString())
                            setProperty("databaseVersion", DATABASE_VERSION.toString())
                            setProperty("createdAt", Instant.now().toString())
                            setProperty("appVersion", BuildConfig.VERSION_NAME)
                        }.store(zip, "Daraza encrypted backup metadata")
                        zip.closeEntry()
                        zip.putNextEntry(ZipEntry(DATABASE_ENTRY))
                        FileInputStream(snapshot).use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                    encryptFile(payload, destination, passphrase)
                    BackupResult.Success(payload.length())
                } catch (e: Exception) {
                    BackupResult.Failure(e.message ?: "Backup could not be created")
                } finally {
                    snapshot.delete()
                    payload.delete()
                }
            }
        }

    suspend fun restoreBackup(source: InputStream, passphrase: CharSequence): RestoreResult =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                requirePassphrase(passphrase)
                val encrypted = File.createTempFile("daraza-restore-", ".bin", context.cacheDir)
                val payload = File.createTempFile("daraza-restore-", ".zip", context.cacheDir)
                val staged = File.createTempFile("daraza-restore-", ".sqlite", context.cacheDir)
                try {
                    FileOutputStream(encrypted).use { destination -> source.use { it.copyTo(destination) } }
                    decryptFile(encrypted, payload, passphrase)
                    val metadata = extractAndValidate(payload, staged)
                    replaceDatabase(staged)
                    RestoreResult.Success(metadata)
                } catch (e: BackupFormatException) {
                    RestoreResult.Failure(e.message ?: "This is not a valid Daraza backup")
                } catch (e: Exception) {
                    RestoreResult.Failure(e.message ?: "Backup could not be restored")
                } finally {
                    encrypted.delete()
                    payload.delete()
                    staged.delete()
                }
            }
        }

    private fun checkpointAndCopyDatabase(destination: File) {
        database.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(FULL)").use { it.moveToFirst() }
        val source = context.getDatabasePath(DarazaDatabase.NAME)
        if (!source.exists()) throw BackupFormatException("The local database does not exist")
        Files.copy(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun replaceDatabase(staged: File) {
        val target = context.getDatabasePath(DarazaDatabase.NAME)
        database.close()
        val replacement = File(target.parentFile, "${target.name}.replacement")
        Files.copy(staged.toPath(), replacement.toPath(), StandardCopyOption.REPLACE_EXISTING)
        try {
            Files.move(replacement.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(replacement.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        File("${target.path}-wal").delete()
        File("${target.path}-shm").delete()
        database.openHelper.writableDatabase
    }

    private fun extractAndValidate(payload: File, staged: File): Properties {
        var metadata: Properties? = null
        var foundDatabase = false
        ZipInputStream(BufferedInputStream(FileInputStream(payload))).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                when (entry.name) {
                    METADATA_ENTRY -> metadata = Properties().also { it.load(zip) }
                    DATABASE_ENTRY -> {
                        if (entry.size > MAX_DATABASE_BYTES) throw BackupFormatException("Backup database is too large")
                        FileOutputStream(staged).use { zip.copyTo(it, BUFFER_SIZE) }
                        foundDatabase = true
                    }
                    else -> zip.closeEntry()
                }
                zip.closeEntry()
            }
        }
        val meta = metadata ?: throw BackupFormatException("Backup metadata is missing")
        if (meta.getProperty("formatVersion")?.toIntOrNull() != FORMAT_VERSION) throw BackupFormatException("This backup format is not supported")
        if (meta.getProperty("databaseVersion")?.toIntOrNull() != DATABASE_VERSION) throw BackupFormatException("This backup was made by an incompatible database version")
        if (!foundDatabase || !staged.exists() || staged.length() == 0L) throw BackupFormatException("Backup database is missing")
        val check = SQLiteDatabase.openDatabase(staged.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            check.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                if (!cursor.moveToFirst() || cursor.getString(0) != "ok") throw BackupFormatException("Backup database integrity check failed")
            }
            check.rawQuery("PRAGMA user_version", null).use { cursor ->
                if (!cursor.moveToFirst() || cursor.getInt(0) != DATABASE_VERSION) throw BackupFormatException("Backup database schema version is not supported")
            }
        } finally {
            check.close()
        }
        return meta
    }

    private fun encryptFile(input: File, output: OutputStream, passphrase: CharSequence) {
        val salt = ByteArray(SALT_BYTES).also(SecureRandom()::nextBytes)
        val nonce = ByteArray(NONCE_BYTES).also(SecureRandom()::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, deriveKey(passphrase, salt), GCMParameterSpec(TAG_BITS, nonce)) }
        DataOutputStream(BufferedOutputStream(output)).use { out ->
            out.write(MAGIC)
            out.writeInt(FORMAT_VERSION)
            out.write(salt)
            out.write(nonce)
            CipherOutputStreamCompat(out, cipher).use { encrypted -> FileInputStream(input).use { it.copyTo(encrypted) } }
        }
    }

    private fun decryptFile(input: File, output: File, passphrase: CharSequence) {
        DataInputStream(BufferedInputStream(FileInputStream(input))).use { source ->
            val magic = ByteArray(MAGIC.size); source.readFully(magic)
            if (!magic.contentEquals(MAGIC)) throw BackupFormatException("This is not a Daraza backup")
            if (source.readInt() != FORMAT_VERSION) throw BackupFormatException("This backup format is not supported")
            val salt = ByteArray(SALT_BYTES); source.readFully(salt)
            val nonce = ByteArray(NONCE_BYTES); source.readFully(nonce)
            val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, deriveKey(passphrase, salt), GCMParameterSpec(TAG_BITS, nonce)) }
            try {
                CipherInputStreamCompat(source, cipher).use { decrypted -> FileOutputStream(output).use { decrypted.copyTo(it) } }
            } catch (_: GeneralSecurityException) {
                throw BackupFormatException("The passphrase is incorrect or the backup is damaged")
            }
        }
    }

    private fun deriveKey(passphrase: CharSequence, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toString().toCharArray(), salt, PBKDF2_ITERATIONS, KEY_BITS)
        return try { SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES") } finally { spec.clearPassword() }
    }

    private fun requirePassphrase(passphrase: CharSequence) { if (passphrase.length < MIN_PASSPHRASE_LENGTH) throw BackupFormatException("Use a passphrase of at least $MIN_PASSPHRASE_LENGTH characters") }

    data class BackupMetadata(val createdAt: String, val appVersion: String, val formatVersion: Int)
    sealed interface BackupResult { data class Success(val bytes: Long) : BackupResult; data class Failure(val message: String) : BackupResult }
    sealed interface RestoreResult { data class Success(val metadata: Properties) : RestoreResult; data class Failure(val message: String) : RestoreResult }

    private class BackupFormatException(message: String) : Exception(message)

    private class CipherOutputStreamCompat(out: OutputStream, cipher: Cipher) : javax.crypto.CipherOutputStream(out, cipher)
    private class CipherInputStreamCompat(input: InputStream, cipher: Cipher) : javax.crypto.CipherInputStream(input, cipher)

    private companion object {
        const val FORMAT_VERSION = 1
        const val DATABASE_VERSION = 3
        const val MIN_PASSPHRASE_LENGTH = 8
        const val PBKDF2_ITERATIONS = 120_000
        const val KEY_BITS = 256
        const val TAG_BITS = 128
        const val SALT_BYTES = 16
        const val NONCE_BYTES = 12
        const val BUFFER_SIZE = 32 * 1024
        const val MAX_DATABASE_BYTES = 512L * 1024 * 1024
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        val MAGIC = "DARAZA_BACKUP".toByteArray(Charsets.US_ASCII)
        const val METADATA_ENTRY = "metadata.properties"
        const val DATABASE_ENTRY = "database.sqlite"
    }
}
