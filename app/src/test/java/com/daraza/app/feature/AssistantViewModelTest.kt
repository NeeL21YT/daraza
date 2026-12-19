package com.daraza.app.feature

import com.daraza.app.R
import com.daraza.app.feature.assistant.Author
import com.daraza.app.feature.assistant.AssistantViewModel
import com.daraza.app.feature.assistant.MessageText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Stage 1 assistant must stay honest: it never pretends to understand or act on data. */
class AssistantViewModelTest {

    @Test fun startsWithOnlyTheOpeningMessage() {
        val state = AssistantViewModel().uiState.value
        assertEquals(1, state.messages.size)
        assertEquals(Author.Assistant, state.messages[0].author)
        assertEquals(MessageText.Resource(R.string.assistant_opening), state.messages[0].text)
        assertFalse(state.canClear)
    }

    @Test fun blankInputIsIgnored() {
        val vm = AssistantViewModel()
        vm.onInputChange("   ")
        vm.onSend()
        assertEquals(1, vm.uiState.value.messages.size)
    }

    @Test fun sendingTextAddsUserMessageAndAStagePlaceholderReply() {
        val vm = AssistantViewModel()
        vm.onInputChange("  How much is owed to me?  ")
        vm.onSend()

        val state = vm.uiState.value
        assertEquals("", state.input)
        assertEquals(3, state.messages.size)
        assertEquals(Author.User, state.messages[1].author)
        assertEquals(MessageText.Typed("How much is owed to me?"), state.messages[1].text)
        assertEquals(Author.Assistant, state.messages[2].author)
        assertEquals(MessageText.Resource(R.string.assistant_reply_text_stage1), state.messages[2].text)
    }

    @Test fun suggestedPromptBehavesLikeTypedText() {
        val vm = AssistantViewModel()
        vm.onPromptSelected("Who hasn't repaid yet?")
        val messages = vm.uiState.value.messages
        assertEquals(MessageText.Typed("Who hasn't repaid yet?"), messages[1].text)
        assertEquals(MessageText.Resource(R.string.assistant_reply_text_stage1), messages[2].text)
    }

    @Test fun micShowsTheVoicePlaceholderWithoutFakingUserSpeech() {
        val vm = AssistantViewModel()
        vm.onMicClick()
        val messages = vm.uiState.value.messages
        assertEquals(2, messages.size)
        assertEquals(Author.Assistant, messages[1].author)
        assertEquals(MessageText.Resource(R.string.assistant_reply_voice_stage1), messages[1].text)
    }

    @Test fun messageIdsAreUniqueForStableListKeys() {
        val vm = AssistantViewModel()
        vm.onPromptSelected("a")
        vm.onMicClick()
        vm.onPromptSelected("b")
        val ids = vm.uiState.value.messages.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test fun clearingRestoresTheOpeningMessage() {
        val vm = AssistantViewModel()
        vm.onPromptSelected("hello")
        assertTrue(vm.uiState.value.canClear)
        vm.onClear()
        val state = vm.uiState.value
        assertEquals(1, state.messages.size)
        assertEquals(MessageText.Resource(R.string.assistant_opening), state.messages[0].text)
        assertFalse(state.canClear)
    }
}
