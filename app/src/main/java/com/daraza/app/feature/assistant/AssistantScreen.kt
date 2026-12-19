package com.daraza.app.feature.assistant

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.daraza.app.R
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.ui.theme.DarazaTheme

@Composable
fun AssistantRoute() {
    val viewModel: AssistantViewModel = viewModel()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    AssistantScreen(
        state = state,
        onInputChange = viewModel::onInputChange,
        onSend = viewModel::onSend,
        onPromptSelected = viewModel::onPromptSelected,
        onMicClick = viewModel::onMicClick,
        onClear = viewModel::onClear,
    )
}

@Composable
fun AssistantScreen(
    state: AssistantUiState,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onPromptSelected: (String) -> Unit,
    onMicClick: () -> Unit,
    onClear: () -> Unit,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(state.messages.size) {
        listState.animateScrollToItem(state.messages.lastIndex)
    }

    // imePadding() keeps the input above the keyboard. The inset already consumed by the
    // bottom navigation bar is subtracted by the parent (consumeWindowInsets in DarazaApp).
    Column(modifier = Modifier.fillMaxSize().imePadding()) {
        AssistantHeader(canClear = state.canClear, onClear = onClear)

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            items(items = state.messages, key = { it.id }) { message -> MessageBubble(message) }
        }

        SuggestedPrompts(onPromptSelected = onPromptSelected)

        InputBar(
            input = state.input,
            onInputChange = onInputChange,
            onSend = onSend,
            onMicClick = onMicClick,
        )
    }
}

@Composable
private fun AssistantHeader(canClear: Boolean, onClear: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = Spacing.screenHorizontal, end = Spacing.xs, top = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Box(
            modifier = Modifier
                .size(Size.minTouchTarget)
                .background(MaterialTheme.colorScheme.primary, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_nav_assistant),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(Size.icon),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.assistant_name),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = stringResource(R.string.assistant_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onClear, enabled = canClear, modifier = Modifier.size(Size.minTouchTarget)) {
            Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.assistant_clear_cd))
        }
    }
}

@Composable
private fun MessageBubble(message: ChatMessage) {
    val isUser = message.author == Author.User
    val text = when (val t = message.text) {
        is MessageText.Typed -> t.value
        is MessageText.Resource -> stringResource(t.id)
    }
    val speaker = stringResource(if (isUser) R.string.assistant_from_you else R.string.assistant_from_daraza)
    val shape = RoundedCornerShape(
        topStart = 20.dp,
        topEnd = 20.dp,
        bottomStart = if (isUser) 20.dp else 6.dp,
        bottomEnd = if (isUser) 6.dp else 20.dp,
    )
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = if (isUser) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            color = if (isUser) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .widthIn(max = 320.dp)
                .background(
                    color = if (isUser) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = shape,
                )
                .padding(horizontal = Spacing.md, vertical = Spacing.sm)
                .semantics { contentDescription = "$speaker: $text" },
        )
    }
}

@Composable
private fun SuggestedPrompts(onPromptSelected: (String) -> Unit) {
    val prompts = listOf(
        stringResource(R.string.prompt_owed),
        stringResource(R.string.prompt_new_loan),
        stringResource(R.string.prompt_not_repaid),
        stringResource(R.string.prompt_interest),
    )
    val description = stringResource(R.string.assistant_suggestions_cd)
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = description },
        contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal),
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        items(items = prompts, key = { it }) { prompt ->
            SuggestionChip(
                onClick = { onPromptSelected(prompt) },
                label = { Text(prompt) },
            )
        }
    }
}

@Composable
private fun InputBar(
    input: String,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onMicClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.sm, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xxs),
    ) {
        OutlinedTextField(
            value = input,
            onValueChange = onInputChange,
            modifier = Modifier.weight(1f),
            placeholder = { Text(stringResource(R.string.assistant_input_placeholder)) },
            maxLines = 4,
            shape = MaterialTheme.shapes.extraLarge,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onSend() }),
        )
        IconButton(onClick = onMicClick, modifier = Modifier.size(Size.minTouchTarget)) {
            Icon(
                painter = painterResource(R.drawable.ic_mic),
                contentDescription = stringResource(R.string.assistant_mic_cd),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        FilledIconButton(
            onClick = onSend,
            enabled = input.isNotBlank(),
            modifier = Modifier.size(Size.minTouchTarget),
            colors = IconButtonDefaults.filledIconButtonColors(
                disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
        ) {
            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = stringResource(R.string.assistant_send_cd))
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun AssistantPreview() {
    DarazaTheme(darkTheme = false) {
        AssistantScreen(
            state = AssistantUiState(
                messages = listOf(
                    ChatMessage(0, Author.Assistant, MessageText.Resource(R.string.assistant_opening)),
                    ChatMessage(1, Author.User, MessageText.Typed("How much money is owed to me?")),
                    ChatMessage(2, Author.Assistant, MessageText.Resource(R.string.assistant_reply_text_stage1)),
                ),
            ),
            onInputChange = {},
            onSend = {},
            onPromptSelected = {},
            onMicClick = {},
            onClear = {},
        )
    }
}
