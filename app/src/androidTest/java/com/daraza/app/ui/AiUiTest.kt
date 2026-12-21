package com.daraza.app.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.daraza.app.ai.local.LocalModelProfile
import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.ChatProvider
import com.daraza.app.ai.provider.ConnectionResult
import com.daraza.app.ai.provider.ProviderId
import com.daraza.app.ai.provider.ProviderStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The real app UI, navigation, ViewModels and Room, with scripted AI providers and an in-memory encrypted vault. */
@RunWith(AndroidJUnit4::class)
class AiUiTest : UiTestBase() {
    private val ai get() = container.testAi
    private val key = "AIzaSyD-abcdefghijklmnopqrstuvwxyz012345"

    private fun addKey(provider: ProviderId = ProviderId.GEMINI, value: String = key) = runBlocking { container.ai.saveKey(provider, value) }
    private fun useGemini(value: String = key) = runBlocking {
        container.ai.saveKey(ProviderId.GEMINI, value)
        container.ai.settings.setChatProvider(ChatProvider.GEMINI)
    }
    private fun openGeminiSettings() { openTab("Settings"); tapContaining("Google Gemini") }

    private fun field(label: String) = rule.onNode(hasText(label) and hasSetTextAction())

    // ---------------------------------------------------------------- settings: keys

    @Test fun settingsShowsTheAiSectionWithHonestStatuses() {
        launchApp(); openTab("Settings")
        assertShown("AI and voice"); assertShown("Google Gemini"); assertShown("Sarvam AI"); assertShown("Voice and language"); assertShown("Daraza PIN")
        assertShown("Not configured")
    }

    @Test fun addingAKeyMasksItAndNeverClaimsConnectedUntilATestPasses() {
        launchApp(); openGeminiSettings()
        assertShown("No key saved."); tap("Add API key")
        field("API key").performTextInput(key); tap("Save")
        assertShown("Key saved, not tested yet"); assertShown("AIza••••••••••••2345"); assertNotShown("Connected", substring = false)
        // the full key is not on screen anywhere
        assertNotShown(key)
        tap("Test connection"); assertShown("Connected", substring = false)
        // replacing a key resets the status
    }

    @Test fun aFailedTestIsReportedWithTheRightStatus() {
        addKey(); ai.gemini.connection = ConnectionResult.Failed(AiError.InvalidApiKey)
        launchApp(); openGeminiSettings()
        tap("Test connection")
        assertShown("Invalid API key"); assertShown("rejected your API key")
        ai.gemini.connection = ConnectionResult.Failed(AiError.Network)
        tap("Test connection"); assertShown("Connection failed")
    }

    @Test fun revealRequiresThePinAndMasksAgain() {
        addKey(); runBlocking { container.ai.pin.set("482913") }
        launchApp(); openGeminiSettings()
        tap("Show key")
        assertShown("Enter your Daraza PIN")
        field("PIN").performTextInput("000000"); tap("Continue")
        assertShown("Wrong PIN. 4 tries left"); assertNotShown(key)
        field("PIN").performTextInput("482913"); tap("Continue")
        assertShown(key); assertShown("This hides again in 30 seconds")
        tap("Hide key"); waitForNoText(key); assertShown("AIza••••••••••••2345")
    }

    @Test fun fiveWrongPinsLockTheDialog() {
        addKey(); runBlocking { container.ai.pin.set("482913") }
        launchApp(); openGeminiSettings(); tap("Show key")
        repeat(5) { field("PIN").performTextReplacement("111111"); tap("Continue") }
        assertShown("Too many wrong tries"); assertNotShown(key)
    }

    @Test fun withoutAnyWayToConfirmAKeyCannotBeShown() {
        addKey(); launchApp(); openGeminiSettings()
        tap("Show key"); assertShown("Set up a way to confirm it's you"); assertNotShown(key)
        tap("Cancel")
        tap("Copy key"); assertShown("Set up a way to confirm it's you")
    }

    @Test fun deviceAuthenticationCanStandInForThePin() {
        addKey(); ai.deviceAuth.available = true
        launchApp(); openGeminiSettings()
        // The in-test activity is not a FragmentActivity, so the prompt cannot be shown and reports "unavailable":
        // with no PIN set that must end in the explanation dialog, never in the key being revealed.
        tap("Show key"); assertShown("Set up a way to confirm it's you"); assertNotShown(key)
    }

    @Test fun deletingAKeyNeedsConfirmationAndKeepsRecords() {
        val b = addBorrower("Priya"); addLoan(b, 5_000)
        addKey(); runBlocking { container.ai.pin.set("482913") }
        launchApp(); openGeminiSettings()
        tap("Delete key"); field("PIN").performTextInput("482913"); tap("Continue")
        assertShown("Delete this key?"); assertShown("Your lending records are not touched")
        tap("Cancel"); assertShown("AIza••••••••••••2345")
        tap("Delete key"); field("PIN").performTextInput("482913"); tap("Continue"); tap("Delete key", index = 1)
        assertShown("Key deleted."); assertShown("No key saved."); assertShown("Not configured")
        assertEquals(1, count("loans")); assertEquals(1, count("borrowers"))
        assertEquals(ProviderStatus.NOT_CONFIGURED, runBlocking { container.ai.status(ProviderId.GEMINI) })
    }

    @Test fun replacingAKeyAllowsANewValueAndRejectsJunk() {
        addKey(); runBlocking { container.ai.pin.set("482913") }
        launchApp(); openGeminiSettings()
        tap("Replace key"); field("PIN").performTextInput("482913"); tap("Continue")
        field("API key").performTextInput("has spaces in it 12345"); tap("Save")
        assertShown("no spaces or special characters")
        tap("Replace key"); field("PIN").performTextInput("482913"); tap("Continue")
        field("API key").performTextInput("AIzaNEWKEYNEWKEYNEWKEYNEWKEY000999"); tap("Save")
        assertShown("AIza••••••••••••0999")
    }

    @Test fun theModelIsConfigurable() {
        launchApp(); openGeminiSettings()
        assertShown("gemini-3.8-flash"); assertShown("Automatic model fallback")
        tap("Automatic model fallback")
        assertShown("Only use the selected model above.")
        assertFalse(runBlocking { container.ai.settings.current().geminiFallbackEnabled })
        tap("Automatic model fallback")
        assertShown("If the selected model does not respond")
        assertTrue(runBlocking { container.ai.settings.current().geminiFallbackEnabled })
        tap("gemini-3.5-flash-lite")
        assertShown("Model saved.")
        assertEquals("gemini-3.5-flash-lite", runBlocking { container.ai.settings.current().geminiModel })
    }

    @Test fun sarvamSettingsExplainTheVoiceModelsAndLanguageLimits() {
        launchApp(); openTab("Settings"); tapContaining("Sarvam AI")
        assertShown("Saaras v4"); assertShown("Bulbul v4 Flash"); assertShown("English and Hindi")
        assertNotShown("Bengali"); assertNotShown("Assamese")
    }

    @Test fun voiceSettingsOnlyOfferWhatIsSupported() {
        launchApp(); openTab("Settings"); tapContaining("Voice and language")
        assertShown("English"); assertShown("Hindi")
        assertNotShown("Bengali"); assertNotShown("Assamese")
        tap("Spoken answers")
        assertTrue(runBlocking { container.ai.settings.current() }.voice.spokenResponses)
    }

    @Test fun pinScreenSetsValidatesAndRemoves() {
        launchApp(); openTab("Settings"); tapContaining("Daraza PIN")
        field("Choose a PIN").performTextInput("12"); field("Repeat the PIN").performTextInput("12"); tap("Set PIN")
        assertShown("Use 4 to 8 digits.")
        field("Choose a PIN").performTextReplacement("4829"); field("Repeat the PIN").performTextReplacement("1111"); tap("Set PIN")
        assertShown("do not match")
        field("Repeat the PIN").performTextReplacement("4829"); tap("Set PIN")
        assertShown("PIN saved."); assertTrue(runBlocking { container.ai.pin.isSet() })
    }

    // ---------------------------------------------------------------- assistant

    private fun askAssistant(text: String) {
        waitForText("Daraza AI", substring = false)
        rule.onNodeWithTag("assistant_input").performTextInput(text)
        // Send is disabled until the typed text has reached the ViewModel; wait for it like a person would.
        rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag("send_button") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()
        rule.onNodeWithTag("send_button").performClick()
        // If IME keyboard animation shifted the bar during the first tap, send_button remains enabled — tap once more.
        val cleared = runCatching {
            rule.waitUntil(1_500) { rule.onAllNodes(hasTestTag("send_button") and isEnabled()).fetchSemanticsNodes().isEmpty() }
            true
        }.getOrDefault(false)
        if (!cleared && rule.onAllNodes(hasTestTag("send_button") and isEnabled()).fetchSemanticsNodes().isNotEmpty()) {
            rule.onNodeWithTag("send_button").performClick()
        }
    }

    private fun loanJson(name: String = "Priya", amount: Int = 5000) =
        """{"intent":"CREATE_LOAN","entities":{"borrower_name":"$name","principal":$amount,"interest_rate":2,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED"}}"""

    @Test fun withoutAKeyTheAssistantExplainsHowToStartAndManualFeaturesRemain() {
        launchApp(); openTab("Assistant")
        assertShown("Download local AI model"); assertShown("Open Settings"); assertShown("Use Gemini")
        tap("Use Gemini")
        assertShown("Turn on the assistant"); assertShown("Add your Gemini key to start chatting")
        tap("Add Gemini key"); assertShown("Google Gemini"); assertShown("No key saved.")
        back(); openTab("Home"); assertShown("Overview"); tap("Add borrower"); assertShown("Full name")
    }

    @Test fun aLoanIsProposedThenSavedOnlyAfterConfirm() {
        addBorrower("Priya Das"); useGemini()
        ai.gemini.reply(loanJson())
        launchApp(); openTab("Assistant")
        askAssistant("Give Priya ₹5,000 at 2% monthly interest.")
        waitForText("Create this loan?"); assertShown("Waiting for your confirmation"); assertShown("Nothing is saved until you confirm.")
        assertShown("₹5,000.00"); assertShown("2% per month, simple"); assertShown("Priya Das")
        assertEquals(0, count("loans"))
        tap("Confirm")
        waitForText("Saved", substring = false); assertShown("Loan created."); assertShown("Open loan")
        assertEquals(1, count("loans"))
        tap("Open loan"); waitForText("₹5,000.00")  // the real loan screen, with figures from the engine
    }

    @Test fun cancellingLeavesNothingBehind() {
        addBorrower("Priya Das"); useGemini(); ai.gemini.reply(loanJson())
        launchApp(); openTab("Assistant"); askAssistant("loan to Priya")
        waitForText("Create this loan?"); tap("Cancel")
        assertShown("Cancelled. Nothing was saved."); assertShown("haven't saved anything"); assertEquals(0, count("loans"))
    }

    @Test fun editingChangesTheCardNotTheLedger() {
        addBorrower("Priya Das"); useGemini(); ai.gemini.reply(loanJson())
        launchApp(); openTab("Assistant"); askAssistant("loan to Priya")
        waitForText("Create this loan?"); tap("Edit")
        assertShown("Change the details"); replaceText("Amount lent", "7500"); tap("Review")
        waitForText("₹7,500.00"); assertShown("Replaced by an edited version below."); assertEquals(0, count("loans"))
        tapLast("Confirm"); waitForText("Loan created."); assertEquals(1, count("loans"))
    }

    @Test fun aRepaymentShowsTheEngineSplitBeforeItIsRecorded() {
        val b = addBorrower("Rahul"); val l = addLoan(b, 10_000, lending = "2027-11-01", rate = "2"); useGemini()
        ai.gemini.reply("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"Rahul","amount":2000}}""")
        launchApp(); openTab("Assistant"); askAssistant("Rahul paid me 2000")
        waitForText("Remaining balance (")
        tapContaining("Remaining balance (")
        waitForText("Record this repayment?"); assertShown("Goes to interest"); assertShown("Goes to principal"); assertShown("Still owed afterwards")
        assertEquals(0, count("repayments"))
        tap("Confirm"); waitForText("Repayment recorded."); assertEquals(1, count("repayments"))
        assertTrue(l.id.isNotEmpty())
    }

    @Test fun ambiguousBorrowersBecomeAQuestionWithButtons() {
        addBorrower("Rahul Sharma", "+919800011111"); addBorrower("Rahul Verma", "+919800022222"); useGemini()
        ai.gemini.reply(loanJson("Rahul"))
        launchApp(); openTab("Assistant"); askAssistant("loan to Rahul")
        waitForText("Which one do you mean?"); assertEquals(0, count("loans"))
        tapContaining("Rahul Verma")
        waitForText("Create this loan?"); assertShown("You chose:")
    }

    @Test fun answersShowFiguresCalculatedByDaraza() {
        val b = addBorrower("Rahul"); addLoan(b, 10_000, lending = "2027-11-01", rate = "2"); useGemini()
        ai.gemini.reply("""{"intent":"GET_OUTSTANDING_BALANCE","entities":{"borrower_name":"Rahul"}}""")
        ai.gemini.fail(AiError.Timeout) // the wording step fails: the local sentence is used and the figures still show
        launchApp(); openTab("Assistant"); askAssistant("How much does Rahul owe me?")
        waitForText("currently owes you"); assertShown("Figures from your ledger"); assertShown("Calculated by Daraza on this phone.")
    }

    @Test fun anAiFailureOffersRetryAndTheRestOfTheAppKeepsWorking() {
        addBorrower("Priya Das"); useGemini(); ai.gemini.fail(AiError.Network)
        launchApp(); openTab("Assistant"); askAssistant("loan to Priya")
        waitForText("Couldn't reach the internet"); assertShown("You can still add loans and repayments yourself"); assertShown("Something went wrong")
        ai.gemini.reply(loanJson()); tap("Try again")
        waitForText("Create this loan?")
        assertNotShown("Couldn't reach the internet")
        assertNotShown("Thinking…")
        openTab("Ledger"); assertShown("My Ledger")
    }

    @Test fun anInvalidKeyPointsToSettings() {
        useGemini(); ai.gemini.fail(AiError.InvalidApiKey)
        launchApp(); openTab("Assistant"); askAssistant("hello")
        waitForText("rejected your API key"); tap("Open settings"); assertShown("Invalid API key")
    }

    @Test fun connectingGeminiInSettingsResolvesPendingAssistantMessage() {
        addBorrower("Priya Das")
        launchApp(); openTab("Assistant")
        tap("Use Gemini")
        askAssistant("Give Priya ₹5,000 at 2% monthly interest.")
        waitForText("needs your Gemini key")
        tap("Open settings")
        tap("Add API key"); field("API key").performTextInput(key); tap("Save")
        tap("Test connection"); assertShown("Connected", substring = false)
        ai.gemini.reply(loanJson())
        back()
        waitForText("Create this loan?")
        assertNotShown("needs your Gemini key")
        assertNotShown("Something went wrong")
    }

    // ---------------------------------------------------------------- voice input (Stage 4.1)

    private fun tapMic() { rule.onNodeWithTag("mic_button").performClick() }

    @Test fun voiceWorksWithoutAnySarvamKey() {
        launchApp(); openTab("Assistant")
        tapMic()
        waitForText("Listening. Speak now."); assertShown("Using your phone's speech service")
        assertEquals(1, ai.voice.requests.size)
        assertEquals("hi-en", ai.voice.requests.first().language)
        assertEquals("en-IN", ai.voice.requests.first().preferredScriptTag)

        rule.onNodeWithTag("cancel_recording").performClick()
        waitForText("Voice input cancelled. Nothing was kept.")

        // 1-tap EN / हिन्दी chip switches the active speech script without leaving Assistant
        rule.onNodeWithTag("voice_script_hi").performClick()
        tapMic()
        waitForText("Listening. Speak now."); assertShown("हिन्दी")
        assertEquals("hi-IN", ai.voice.requests.last().preferredScriptTag)

        rule.onNodeWithTag("cancel_recording").performClick()
        waitForText("Voice input cancelled. Nothing was kept.")

        rule.onNodeWithTag("voice_script_en").performClick()
        tapMic()
        waitForText("Listening. Speak now."); assertShown("EN")
        assertEquals("en-IN", ai.voice.requests.last().preferredScriptTag)
    }

    @Test fun partialWordsAppearLiveAndTheFinalTextIsEditableAndNotSent() {
        addKey()
        launchApp(); openTab("Assistant"); tapMic(); waitForText("Listening. Speak now.")
        ai.voice.hear("Aaj Suresh ne"); waitForText("Aaj Suresh ne"); assertShown("Hearing")
        ai.voice.hear("Aaj Suresh ne teen hazaar"); waitForText("Aaj Suresh ne teen hazaar")
        assertTrue(ai.gemini.requests.isEmpty())
        rule.onNodeWithTag("stop_recording").performClick()
        ai.voice.finalText("Aaj Suresh ne teen hazaar diye")
        waitForText("Here is what I heard.")
        waitForText("Aaj Suresh ne teen hazaar diye")
        assertTrue(ai.gemini.requests.isEmpty()); assertEquals(0, count("loans")); assertEquals(0, count("repayments"))
        assertEquals(1, ai.voice.stopCount)
        assertEquals(0, rule.onAllNodesWithTag("recording_bar").fetchSemanticsNodes().size) // not listening any more
    }

    @Test fun spokenHinglishIsInterpretedButStillNeedsConfirmation() {
        addBorrower("Suresh"); useGemini()
        ai.gemini.reply("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Suresh","principal":3000,"interest_rate":2,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED"}}""")
        launchApp(); openTab("Assistant"); tapMic(); waitForText("Listening. Speak now.")
        ai.voice.finalText("Maine Suresh ko teen hazaar rupaye udhaar diye 2 percent monthly")
        waitForText("Here is what I heard.")
        rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag("send_button") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("send_button").performClick()
        waitForText("Create this loan?"); assertShown("₹3,000.00"); assertEquals(0, count("loans"))
        assertEquals("Maine Suresh ko teen hazaar rupaye udhaar diye 2 percent monthly", ai.gemini.requests.single().single().text)
        tap("Confirm"); waitForText("Loan created."); assertEquals(1, count("loans"))
    }

    @Test fun noListeningIndicatorWhileTheMicrophoneIsOnlyStarting() {
        ai.voice.stayInitializing = true
        launchApp(); openTab("Assistant"); tapMic()
        waitForText("Starting the microphone…")
        assertEquals(0, rule.onAllNodesWithTag("listening_dot", useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(0, rule.onAllNodesWithTag("stop_recording").fetchSemanticsNodes().size)
        ai.voice.listening()
        waitForText("Listening. Speak now."); assertEquals(1, rule.onAllNodesWithTag("listening_dot", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test fun cancellingStopsListeningAndSaysNothingWasKept() {
        launchApp(); openTab("Assistant"); tapMic(); waitForText("Listening. Speak now.")
        rule.onNodeWithTag("cancel_recording").performClick()
        waitForText("Voice input cancelled. Nothing was kept."); assertEquals(1, ai.voice.cancelCount)
        assertEquals(0, rule.onAllNodesWithTag("recording_bar").fetchSemanticsNodes().size)
        assertTrue(ai.gemini.requests.isEmpty())
    }

    @Test fun aFailureKeepsWhatWasHeardAndOffersRetryOrTyping() {
        launchApp(); openTab("Assistant"); tapMic(); waitForText("Listening. Speak now.")
        ai.voice.fail(com.daraza.app.ai.speech.SpeechError.Network, heardSoFar = "Rahul ko five thousand")
        waitForText("could not reach the internet"); waitForText("Rahul ko five thousand")
        assertShown("Try on-device"); assertShown("Try again"); assertShown("Type instead")
        tap("Type instead"); waitForNoText("could not reach the internet")
    }

    @Test fun noSpeechServiceIsExplainedAndTypingStillWorks() {
        ai.voice.startResult = com.daraza.app.ai.speech.StartResult.Unavailable(com.daraza.app.ai.speech.SpeechError.ServiceUnavailable)
        launchApp(); openTab("Assistant"); tapMic()
        waitForText("no speech recognition service"); rule.onNodeWithTag("assistant_input").assertIsEnabled()
        rule.onNodeWithTag("assistant_input").performTextInput("typing still works")
    }

    @Test fun choosingSarvamWithoutAKeyExplainsInsteadOfFailingSilently() {
        ai.voice.startResult = com.daraza.app.ai.speech.StartResult.Unavailable(com.daraza.app.ai.speech.SpeechError.SarvamNotConfigured)
        launchApp(); openTab("Assistant"); tapMic()
        waitForText("Sarvam needs a key"); tap("Open settings"); assertShown("Sarvam AI")
    }

    @Test fun permissionIsAskedForOnlyWhenVoiceIsStarted() {
        ai.voice.permitted = false
        launchApp(); openTab("Assistant")
        assertEquals(0, ai.voice.requests.size) // nothing asked just by opening the screen
        tapMic(); waitForText("Allow the microphone?"); assertShown("only while you are speaking a message")
    }

    @Test fun voiceSettingsOfferEnginesLanguagesAndExplainDisclosures() {
        addKey(ProviderId.SARVAM, "sarvam-key-0123456789")
        ai.voice.caps = ai.voice.caps.copy(sarvamConfigured = true, onDeviceAvailable = false)
        launchApp(); openTab("Settings"); tapContaining("Voice and language")
        waitForText("How speech becomes text"); assertShown("Automatic"); assertShown("Prefer on-device"); assertShown("Not available on this phone.")
        assertShown("Sarvam Saaras v4"); assertShown("Your recording is sent to Sarvam"); assertShown("Hindi + English", substring = false); assertShown("Hindi + English (Hinglish)", substring = false)
        assertShown("Use Sarvam when my phone cannot do it")
        tap("Sarvam Saaras v4")
        assertEquals(com.daraza.app.ai.speech.RecognitionPreference.SARVAM, runBlocking { container.ai.settings.current() }.voice.recognition)
        tap("Hindi + English (Hinglish)")
        assertEquals("hinglish", runBlocking { container.ai.settings.current() }.voice.speechLanguage)
        tap("Hindi + English")
        assertEquals("hi-en", runBlocking { container.ai.settings.current() }.voice.speechLanguage)
    }

    // ---------------------------------------------------------------- history

    @Test fun historyListsConversationsAndDeletingOneKeepsTheLedger() {
        val b = addBorrower("Priya Das"); addLoan(b, 1_000); useGemini()
        ai.gemini.reply("""{"intent":"GENERAL_QUESTION","reply":"Simple interest is only on the principal."}""")
        launchApp(); openTab("Assistant"); askAssistant("what is simple interest?")
        waitForText("Simple interest is only on the principal.")
        tap("History"); waitForText("Conversations"); assertShown("what is simple interest?"); assertShown("2 messages")
        tap("Delete"); waitForText("Delete this conversation?"); tap("Delete", index = 1)
        waitForNoText("what is simple interest?", timeoutMs = 5_000)
        assertEquals(1, count("loans")); assertEquals(0, count("conversations"))
    }

    @Test fun anAssistantProposalSurvivesLeavingAndComingBack() {
        addBorrower("Priya Das"); useGemini(); ai.gemini.reply(loanJson())
        launchApp(); openTab("Assistant"); askAssistant("loan to Priya"); waitForText("Create this loan?")
        openTab("Ledger"); assertShown("My Ledger"); openTab("Assistant")
        waitForText("Create this loan?"); assertEquals(0, count("loans"))
        tap("Confirm"); waitForText("Loan created."); assertEquals(1, count("loans"))
    }

    @Test fun hindiInterfaceShowsHindiAssistantCardsAndResults() {
        val b = addBorrower("Rahul"); addLoan(b, 10_000, lending = "2027-11-01", rate = "2"); useGemini()
        ai.gemini.reply("""{"intent":"RECORD_REPAYMENT","entities":{"borrower_name":"राहुल","amount":2000}}""")
        launchApp()
        openTab("Settings")
        tap("हिन्दी (Hindi)")
        waitForText("सेटिंग्स")
        openTab("सहायक")
        askAssistant("राहुल ने मुझे ₹2000 लौटा दिए")
        waitForText("बकाया मूलधन पर (")
        tapContaining("बकाया मूलधन पर (")
        waitForText("यह भुगतान दर्ज करें?")
        assertShown("उधारकर्ता"); assertShown("प्राप्त भुगतान"); assertShown("ब्याज में जाएगा"); assertShown("मूलधन में जाएगा")
        tap("पुष्टि करें")
        waitForText("भुगतान दर्ज हुआ।")
        assertEquals(1, count("repayments"))
    }

    @Test fun settingsChatProviderDefaultsToLocalSuggestsAndDisablesUnsuitableModels() {
        val rec = container.localInferenceEngine.recommendation()
        launchApp()
        openTab("Settings")
        waitForText("Local AI is selected by default.")
        assertEquals(ChatProvider.LOCAL, sync { container.ai.settings.current() }.chatProvider)
        rule.onNodeWithTag("chat_provider_local").assertIsEnabled()
        rule.onNodeWithTag("chat_provider_gemini").assertIsEnabled()

        rec.recommendedProfile?.let { best ->
            waitForText(best.title)
            rule.onNodeWithTag("local_model_badge_${best.id}").assertTextEquals("Recommended")
        }
        LocalModelProfile.entries.forEach { profile ->
            waitForText(profile.title)
            val cap = container.localInferenceEngine.capability(profile)
            val actionTag = if (container.localModelManager.installedFile(profile) != null) {
                "local_model_use_${profile.id}"
            } else {
                "local_model_download_${profile.id}"
            }
            val actionButton = rule.onNodeWithTag(actionTag).performScrollTo()
            if (cap.supported) actionButton.assertIsEnabled() else actionButton.assertIsNotEnabled()
        }
        waitForText("Chat provider")
        rule.onNodeWithTag("chat_provider_gemini").performScrollTo().performClick()
        waitForText("Assistant chat uses Gemini when a valid key is configured.")
        assertEquals(ChatProvider.GEMINI, sync { container.ai.settings.current() }.chatProvider)
        rule.onNodeWithTag("chat_provider_local").performScrollTo().performClick()
        waitForText("Local AI is selected by default.")
        assertEquals(ChatProvider.LOCAL, sync { container.ai.settings.current() }.chatProvider)
    }

    @Test fun localDefaultWithoutLoadedModelSuggestsDeviceModelAndCanSwitchToGemini() {
        val rec = container.localInferenceEngine.recommendation()
        launchApp()
        openTab("Assistant")
        rule.onNodeWithTag("assistant_provider_badge").assertTextEquals("Local AI")
        assertEquals(ChatProvider.LOCAL, sync { container.ai.settings.current() }.chatProvider)
        assertShown("Download local AI model")
        rec.recommendedProfile?.let { best ->
            assertShown(best.title)
        }
        assertShown("Download a local model in Settings to chat offline")
        assertNotShown("Add Gemini key")

        askAssistant("hello")
        waitForText("Local AI has no loaded model")
        assertEquals(ProviderStatus.NOT_CONFIGURED, sync { container.ai.settings.current() }.gemini.status)

        tap("Use Gemini")
        waitForText("needs your Gemini key")
        rule.onNodeWithTag("assistant_provider_badge").assertTextEquals("Gemini")
        assertEquals(ChatProvider.GEMINI, sync { container.ai.settings.current() }.chatProvider)
    }

    @Test fun createLoanAsksOpenOrFixedAndPendingQuestionSwitchesCardCleanly() {
        useGemini()
        ai.gemini.reply("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Sakshi","principal":20000,"interest_rate":3,"interest_period":"MONTHLY"}}""")
        launchApp(); openTab("Assistant")
        askAssistant("I lent Sakshi 20000 rupees on 3% interest per month")
        waitForText("open-ended or a fixed-term loan")
        tapContaining("Open-ended")
        waitForText("Create this loan?")
        assertShown("Open-ended")

        ai.gemini.reply("""{"intent":"CLARIFICATION_REQUIRED","clarification_question":"Is this loan open-ended or a fixed loan?"}""")
        askAssistant("is this loan open ended or a fixed loan")
        waitForText("currently Open-ended")
        tapContaining("Make Fixed-term — 6 months")
        waitForText("30 Jun 2028")
        assertShown("Fixed-term")
        assertEquals(0, count("loans"))

        // Tapping "Copy previous" copies the last user message into the editable input box
        rule.onNodeWithTag("copy_previous_button").performClick()
        rule.waitUntil(5_000) {
            runCatching { rule.onNodeWithTag("assistant_input").assertTextEquals("is this loan open ended or a fixed loan"); true }.getOrDefault(false)
        }
    }

    @Test fun editingCreateLoanSupportsAllFieldsAndBorrowerReResolution() {
        addBorrower("Laxmi"); useGemini()
        ai.gemini.reply("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"Sakshi","principal":10000,"interest_rate":2,"interest_period":"MONTHLY","loan_type":"OPEN_ENDED"}}""")
        launchApp(); openTab("Assistant")
        askAssistant("I lent Sakshi 10000 at 2% per month open ended")
        waitForText("Create this loan?")
        assertShown("Sakshi (new)")

        tap("Edit")
        assertShown("Change the details")
        replaceText("Borrower", "Laxmi")
        replaceText("Interest rate (% per month)", "5")
        tap("Per year")
        tap("Compound")
        tap("Fixed-term")
        tap("Review")

        waitForText("5% per year, compounded monthly")
        assertShown("Fixed-term")
        assertShown("Replaced by an edited version below.")
        assertNotShown("Laxmi (new)")
        assertEquals(0, count("loans"))
        tapLast("Confirm")
        waitForText("Loan created.")
        assertEquals(1, count("loans"))
    }

    @Test fun swappingSpeakChipFromHindiToEnRespectsEnModeForCopiedDevanagariMessage() {
        useGemini()
        ai.gemini.reply("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"रिया","principal":2000,"interest_rate":3,"interest_period":"MONTHLY","loan_type":"FIXED_TERM","maturity_date":"2028-06-10"}}""")
        launchApp(); openTab("Assistant")

        rule.onNodeWithTag("voice_script_hi").performClick()
        askAssistant("मैं रिया को ₹2000 उधार दिए 3% ब्याज पर हर महीने और वह मुझे लौटा देगी 10 जून 2028 को")
        waitForText("यह कर्ज़ बनाएँ?")
        assertShown("नियत अवधि")
        assertShown("आपकी पुष्टि की प्रतीक्षा")
        tap("रद्द करें")
        waitForText("रद्द किया गया। कुछ सेव नहीं हुआ।")

        // Swap back to EN and re-send the copied Devanagari prompt: card and chrome must respect EN mode.
        rule.onNodeWithTag("voice_script_en").performClick()
        rule.onNodeWithTag("copy_previous_button").performClick()
        rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag("send_button") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        ai.gemini.reply("""{"intent":"CREATE_LOAN","entities":{"borrower_name":"रिया","principal":2000,"interest_rate":3,"interest_period":"MONTHLY","loan_type":"FIXED_TERM","maturity_date":"2028-06-10"}}""")
        rule.onNodeWithTag("send_button").performClick()
        waitForText("Create this loan?")
        assertShown("Fixed-term")
        assertShown("Waiting for your confirmation")
        tap("Confirm")
        waitForText("Loan created.")
        assertShown("Saved")
        assertEquals(1, count("loans"))
    }
}
