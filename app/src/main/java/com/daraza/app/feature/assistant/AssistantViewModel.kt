package com.daraza.app.feature.assistant

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import com.daraza.app.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class Author { User, Assistant }

/** Message body: either text the user typed, or a bundled string resource. */
sealed interface MessageText {
    data class Typed(val value: String) : MessageText
    data class Resource(@StringRes val id: Int) : MessageText
}

data class ChatMessage(
    val id: Long,
    val author: Author,
    val text: MessageText,
)

data class AssistantUiState(
    val messages: List<ChatMessage>,
    val input: String = "",
) {
    /** True once the user has done anything beyond reading the opening message. */
    val canClear: Boolean get() = messages.size > 1 || input.isNotEmpty()
}

/**
 * Stage 1 assistant: a conversation UI shell only.
 *
 * It does NOT interpret text, read lending data or call any model. Every request gets an
 * honest "preview" reply. In later stages this ViewModel will delegate to a replaceable
 * `AssistantEngine` interface; any financial change it proposes must go through validation and
 * explicit user confirmation, and AI output never touches balances directly.
 */
class AssistantViewModel : ViewModel() {

    private var nextId = 0L

    private val _uiState = MutableStateFlow(AssistantUiState(messages = listOf(openingMessage())))
    val uiState: StateFlow<AssistantUiState> = _uiState.asStateFlow()

    fun onInputChange(text: String) {
        _uiState.update { it.copy(input = text) }
    }

    /** Sends the current input field contents. */
    fun onSend() {
        send(_uiState.value.input)
    }

    /** Sends [text] as if typed (used by suggested prompts). */
    fun onPromptSelected(text: String) {
        send(text)
    }

    fun onMicClick() {
        _uiState.update { state ->
            state.copy(messages = state.messages + assistantReply(R.string.assistant_reply_voice_stage1))
        }
    }

    fun onClear() {
        nextId = 0L
        _uiState.value = AssistantUiState(messages = listOf(openingMessage()))
    }

    private fun send(raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) return
        _uiState.update { state ->
            state.copy(
                input = "",
                messages = state.messages +
                    ChatMessage(nextId++, Author.User, MessageText.Typed(text)) +
                    assistantReply(R.string.assistant_reply_text_stage1),
            )
        }
    }

    private fun openingMessage() = assistantReply(R.string.assistant_opening)

    private fun assistantReply(@StringRes res: Int) =
        ChatMessage(nextId++, Author.Assistant, MessageText.Resource(res))
}
