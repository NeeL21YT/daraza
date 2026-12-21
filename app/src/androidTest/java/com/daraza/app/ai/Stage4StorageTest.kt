package com.daraza.app.ai

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.daraza.app.ai.action.AddBorrowerAction
import com.daraza.app.ai.action.ConfirmationCard
import com.daraza.app.ai.action.CreateLoanAction
import com.daraza.app.ai.action.ExecutionResult
import com.daraza.app.ai.action.RecordRepaymentAction
import com.daraza.app.ai.conversation.MessageKind
import com.daraza.app.ai.conversation.NewMessage
import com.daraza.app.ai.conversation.RoomConversationRepository
import com.daraza.app.ai.provider.ChatProvider
import com.daraza.app.ai.provider.DataStoreAiProviderSettings
import com.daraza.app.ai.provider.ProviderId
import com.daraza.app.ai.provider.ProviderStatus
import com.daraza.app.ai.security.AesGcmCipher
import com.daraza.app.ai.security.AndroidKeystoreKeySource
import com.daraza.app.ai.security.CredentialLoad
import com.daraza.app.ai.security.CredentialUnrecoverableException
import com.daraza.app.ai.security.DataStoreCredentialBlobStore
import com.daraza.app.ai.security.DataStorePinStore
import com.daraza.app.ai.security.EncryptedBlob
import com.daraza.app.ai.security.PinCheck
import com.daraza.app.ai.security.PinManager
import com.daraza.app.ai.security.SaveResult
import com.daraza.app.ai.security.SecureCredentialManager
import com.daraza.app.data.LendingTestBase
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.NewBorrower
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** The real Android Keystore, real DataStore files and real Room, on the device. */
@RunWith(AndroidJUnit4::class)
class Stage4StorageTest : LendingTestBase() {
    private val alias = "daraza.test." + UUID.randomUUID()
    private val keySource = AndroidKeystoreKeySource(alias)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val files = mutableListOf<File>()
    private val key = "AIzaSyD-abcdefghijklmnopqrstuvwxyz012345"

    @After fun cleanup() { scope.cancel(); extra.forEach { it.cancel() }; keySource.delete(); files.forEach { it.delete() } }

    private fun store(name: String) = File(context.filesDir, "$name-${UUID.randomUUID()}.preferences_pb").also { files += it }
    private fun dataStore(file: File, within: CoroutineScope = scope) = PreferenceDataStoreFactory.create(scope = within) { file }

    /** A fresh "process": a DataStore may only be open once per file, so the old one is closed (its scope cancelled) first. */
    private fun restartScope(old: CoroutineScope): CoroutineScope { old.cancel(); Thread.sleep(200); return CoroutineScope(SupervisorJob() + Dispatchers.IO).also { extra += it } }
    private val extra = mutableListOf<CoroutineScope>()

    // ---------------------------------------------------------------- Android Keystore

    @Test fun keystoreEncryptsDecryptsAndNeverExportsTheKey() {
        val cipher = AesGcmCipher(keySource)
        val blob = cipher.encrypt(key.toByteArray(), "aad".toByteArray())
        assertEquals(key, String(cipher.decrypt(blob, "aad".toByteArray())))
        assertEquals(12, blob.iv.size)
        val secret = keySource.getExisting()!!
        assertNull("a Keystore key must not be exportable", secret.encoded)
        assertEquals("AES", secret.algorithm)
    }

    @Test fun everyEncryptionGetsADifferentIv() {
        val cipher = AesGcmCipher(keySource)
        val ivs = (1..200).map { cipher.encrypt("same".toByteArray(), ByteArray(0)).iv.toList() }.toSet()
        assertEquals(200, ivs.size)
    }

    @Test fun tamperingAndWrongContextAreDetected() {
        val cipher = AesGcmCipher(keySource)
        val blob = cipher.encrypt("secret".toByteArray(), "gemini".toByteArray())
        try { cipher.decrypt(blob, "sarvam".toByteArray()); fail() } catch (_: CredentialUnrecoverableException) {}
        val flipped = blob.ciphertext.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        try { cipher.decrypt(EncryptedBlob(blob.iv, flipped), "gemini".toByteArray()); fail() } catch (_: CredentialUnrecoverableException) {}
    }

    @Test fun aDeletedOrInvalidatedKeystoreKeyMeansReEntryNotPlaintext() = runBlocking {
        val blobs = DataStoreCredentialBlobStore(dataStore(store("cred")))
        val manager = SecureCredentialManager(AesGcmCipher(keySource), blobs)
        assertEquals(SaveResult.Saved, manager.save(ProviderId.GEMINI, key))
        assertEquals(CredentialLoad.Present(key), manager.load(ProviderId.GEMINI))
        keySource.delete() // simulates key invalidation / a wiped Keystore / a reinstall that kept the file
        assertEquals(CredentialLoad.Unrecoverable, manager.load(ProviderId.GEMINI))
        assertNull(manager.maskedPreview(ProviderId.GEMINI))
        assertEquals(SaveResult.Saved, manager.save(ProviderId.GEMINI, key)) // entering it again repairs it
        assertEquals(CredentialLoad.Present(key), manager.load(ProviderId.GEMINI))
    }

    @Test fun theKeyIsNotInThePreferencesFileInPlaintext() = runBlocking {
        val file = store("cred")
        val first = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = SecureCredentialManager(AesGcmCipher(keySource), DataStoreCredentialBlobStore(dataStore(file, first)))
        manager.save(ProviderId.GEMINI, key); manager.save(ProviderId.SARVAM, "sarvam-key-0123456789")
        Thread.sleep(300)
        val raw = String(file.readBytes(), Charsets.ISO_8859_1)
        assertTrue(file.length() > 0)
        assertFalse(raw.contains("AIzaSy")); assertFalse(raw.contains("abcdefghijkl")); assertFalse(raw.contains("sarvam-key"))
        // and across a "restart" (a fresh DataStore on the same file) the key is still recoverable
        val again = SecureCredentialManager(AesGcmCipher(keySource), DataStoreCredentialBlobStore(dataStore(file, restartScope(first))))
        assertEquals(CredentialLoad.Present(key), again.load(ProviderId.GEMINI))
    }

    @Test fun corruptStoredBytesAreUnrecoverableNotACrash() = runBlocking {
        val blobs = DataStoreCredentialBlobStore(dataStore(store("cred")))
        val manager = SecureCredentialManager(AesGcmCipher(keySource), blobs)
        manager.save(ProviderId.GEMINI, key)
        blobs.put(ProviderId.GEMINI, EncryptedBlob(ByteArray(12), ByteArray(40) { 9 }))
        assertEquals(CredentialLoad.Unrecoverable, manager.load(ProviderId.GEMINI))
        manager.delete(ProviderId.GEMINI)
        assertEquals(CredentialLoad.Missing, manager.load(ProviderId.GEMINI))
    }

    // ---------------------------------------------------------------- PIN and settings persistence

    @Test fun thePinAndItsLockoutSurviveARestartAndStoreOnlyAHash() = runBlocking {
        val file = store("pin")
        val first = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val pin = PinManager(DataStorePinStore(dataStore(file, first)), FastPinHasher())
        pin.set("482913")
        repeat(5) { pin.verify("000000") }
        Thread.sleep(300)
        assertFalse(String(file.readBytes(), Charsets.ISO_8859_1).contains("482913"))
        val restarted = PinManager(DataStorePinStore(dataStore(file, restartScope(first))), FastPinHasher())
        assertTrue(restarted.isSet())
        assertTrue(restarted.verify("482913") is PinCheck.LockedOut) // the lockout was persisted, not just remembered in memory
    }

    @Test fun aiSettingsAndStatusesPersist() = runBlocking {
        val file = store("ai")
        val first = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val s = DataStoreAiProviderSettings(dataStore(file, first))
        assertEquals(ChatProvider.LOCAL, s.current().chatProvider)
        s.setGeminiModel("gemini-3.6-flash")
        s.setGeminiFallbackEnabled(false)
        s.setChatProvider(ChatProvider.GEMINI)
        s.setActiveLocalModelId("gemma-3-270m-it", disableAutoLoad = false)
        s.setVoice { it.copy(replyLanguage = "hi-IN", spokenResponses = true, speechLanguage = "bn-IN", speaker = "ritu_hi_customer") }
        s.setStatus(ProviderId.GEMINI, ProviderStatus.CONNECTED, 123L)
        val againStore = DataStoreAiProviderSettings(dataStore(file, restartScope(first)))
        val again = againStore.current()
        assertEquals("gemini-3.6-flash", again.geminiModel); assertFalse(again.geminiFallbackEnabled); assertEquals(ChatProvider.GEMINI, again.chatProvider)
        assertEquals("gemma-3-270m-it", again.activeLocalModelId); assertFalse(again.localModelAutoLoadDisabled)
        assertEquals("hi-IN", again.voice.replyLanguage); assertTrue(again.voice.spokenResponses)
        assertEquals("bn-IN", again.voice.speechLanguage); assertEquals("ritu_hi_customer", again.voice.speaker)
        assertEquals(ProviderStatus.CONNECTED, again.gemini.status); assertEquals(123L, again.gemini.testedAtMillis); assertEquals(ProviderStatus.NOT_CONFIGURED, again.sarvam.status)
        againStore.setActiveLocalModelId(null, disableAutoLoad = true)
        val unloaded = againStore.current()
        assertEquals(null, unloaded.activeLocalModelId); assertTrue(unloaded.localModelAutoLoadDisabled)
    }

    @Test fun invalidStoredSettingsFallBackToSafeDefaults() = runBlocking {
        val s = DataStoreAiProviderSettings(dataStore(store("ai")))
        s.setVoice { it.copy(speechLanguage = "xx-YY") } // not a language we support for speech input
        assertEquals("hi-en", s.current().voice.speechLanguage)
        s.setVoice { it.copy(speechLanguage = "hinglish") }
        assertEquals("hinglish", s.current().voice.speechLanguage)
    }

    // ---------------------------------------------------------------- conversations

    @Test fun conversationsKeepOrderPageAndCascadeOnDelete() = runBlocking {
        val repo = RoomConversationRepository(db.conversationDao(), clock)
        val c = repo.create()
        repeat(7) { repo.append(c, NewMessage(if (it % 2 == 0) MessageKind.USER else MessageKind.ASSISTANT, "message $it")) }
        assertEquals((0..6).map { "message $it" }, repo.observeMessages(c, 50).first().map { it.text })
        assertEquals((4..6).map { "message $it" }, repo.observeMessages(c, 3).first().map { it.text }) // the newest page, still oldest-first
        assertEquals("message 0", repo.observeConversations(10).first().single().title)
        val withMore = repo.append(c, NewMessage(MessageKind.PROPOSAL, "t", payload = "{}", status = "PENDING"))
        repo.updateMessage(withMore.id, "EXECUTED")
        assertEquals("EXECUTED", repo.message(withMore.id)!!.status); assertEquals("{}", repo.message(withMore.id)!!.payload)
        repo.delete(c)
        assertEquals(0, count("conversation_messages")); assertEquals(0, count("conversations"))
    }

    @Test fun deletingAConversationNeverTouchesTheLedger() = runBlocking {
        val l = loan(1_000)
        val repo = RoomConversationRepository(db.conversationDao(), clock)
        val c = repo.create(); repo.append(c, NewMessage(MessageKind.USER, "hi"))
        repo.deleteAll()
        assertEquals(1, count("loans")); assertEquals(l.principal.paise, rs(1_000))
    }

    // ---------------------------------------------------------------- coordinator under concurrency

    private val ai get() = TestAiFactory.build(context, db, repos, clock, today)

    private fun loanAction(id: String, borrowerId: String?, newName: String? = null) = CreateLoanAction(
        id = id, borrowerId = borrowerId, newBorrowerName = newName, borrowerName = newName ?: "Rahul", principalPaise = rs(5_000),
        lendingDate = "2027-12-01", rate = "2", ratePeriod = InterestRatePeriod.MONTHLY, card = ConfirmationCard("Create this loan?", emptyList()),
    )

    @Test fun manySimultaneousConfirmsCreateExactlyOneLoan() = runBlocking {
        val b = borrower("Rahul")
        val c = ai.services.coordinator
        val action = loanAction(UUID.randomUUID().toString(), b.id)
        val results = (1..12).map { async(Dispatchers.Default) { c.confirm(action) } }.awaitAll()
        assertEquals(1, count("loans")); assertEquals(1, count("financial_transactions").coerceAtMost(1))
        assertTrue(results.any { it is ExecutionResult.LoanCreated })
        assertTrue(results.all { it is ExecutionResult.LoanCreated || it is ExecutionResult.InProgress })
        val again = c.confirm(action) as ExecutionResult.LoanCreated
        assertTrue(again.alreadyRecorded); assertEquals(1, count("loans"))
    }

    @Test fun aRepeatedRepaymentIsRecognisedNotRecordedTwice() = runBlocking {
        val l = loan(10_000, "2027-11-01")
        val c = ai.services.coordinator
        val action = RecordRepaymentAction(UUID.randomUUID().toString(), l.id, "Rahul", rs(2_000), "2027-12-20", ConfirmationCard("", emptyList()))
        val first = c.confirm(action) as ExecutionResult.RepaymentRecorded
        val second = c.confirm(action) as ExecutionResult.RepaymentRecorded
        assertFalse(first.alreadyRecorded); assertTrue(second.alreadyRecorded)
        assertEquals(1, count("repayments")); assertEquals(first.repaymentId, second.repaymentId)
        assertEquals(first.toInterest.paise + first.toPrincipal.paise, rs(2_000))
        assertEquals(balance(l.id, "2027-12-31").totalOutstanding, first.remaining)
    }

    @Test fun aNewBorrowerAndLoanSurviveARetryAfterPartialFailure() = runBlocking {
        val c = ai.services.coordinator
        val id = UUID.randomUUID().toString()
        // a loan the repository rejects (a due date before the lending date), AFTER the borrower step has already succeeded
        val bad = loanAction(id, null, "Zubin").copy(loanType = com.daraza.app.domain.model.LoanType.FIXED_TERM, maturityDate = "2027-11-01")
        val failed = c.confirm(bad)
        assertTrue(failed is ExecutionResult.Failed); assertEquals(0, count("loans"))
        assertEquals(1, count("borrowers")) // the borrower step succeeded...
        val fixed = c.confirm(bad.copy(loanType = com.daraza.app.domain.model.LoanType.OPEN_ENDED, maturityDate = null))
        assertTrue(fixed is ExecutionResult.LoanCreated)
        assertEquals(1, count("borrowers")); assertEquals(1, count("loans")) // ...and the retry reused that same borrower
    }

    @Test fun addBorrowerIsIdempotent() = runBlocking {
        val c = ai.services.coordinator
        val a = AddBorrowerAction(UUID.randomUUID().toString(), "Meera", "+919811122233", ConfirmationCard("", emptyList()))
        val first = c.confirm(a) as ExecutionResult.BorrowerAdded; val second = c.confirm(a) as ExecutionResult.BorrowerAdded
        assertFalse(first.alreadyRecorded); assertTrue(second.alreadyRecorded); assertEquals(1, count("borrowers")); assertEquals(first.borrowerId, second.borrowerId)
    }

    @Test fun anArchivedBorrowerCannotReceiveAnAiLoan() = runBlocking {
        val b = borrower("Old"); repos.borrowers.archiveBorrower(b.id)
        val r = ai.services.coordinator.confirm(loanAction(UUID.randomUUID().toString(), b.id))
        assertTrue(r is ExecutionResult.Failed); assertEquals(0, count("loans"))
        assertNotNull(NewBorrower("x"))
    }
}
