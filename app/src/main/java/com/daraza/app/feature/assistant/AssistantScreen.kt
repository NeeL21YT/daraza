package com.daraza.app.feature.assistant

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.daraza.app.R
import com.daraza.app.ai.action.ActionStatus
import com.daraza.app.ai.action.ProposedAction
import com.daraza.app.ai.conversation.ConversationSummary
import com.daraza.app.ai.conversation.MessageKind
import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.ProviderId
import com.daraza.app.ai.speech.RecognitionPreference
import com.daraza.app.ai.speech.SpeechError
import com.daraza.app.ai.speech.SpeechProvider
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.feature.ai.message
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.theme.DarazaTheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class AssistantNav(
    val onOpenLoan: (String) -> Unit,
    val onOpenBorrower: (String) -> Unit,
    val onOpenAiSettings: (ProviderId) -> Unit,
)

@Composable
fun AssistantRoute(nav: AssistantNav) {
    val ai = LocalAppContainer.current.ai
    val vm: AssistantViewModel = viewModel(factory = AssistantViewModel.factory(ai))
    val state by vm.state.collectAsStateWithLifecycle()
    val conversations by vm.conversations.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var dialog by remember { mutableStateOf<AssistantDialog?>(null) }
    var showHistory by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<UiMessage?>(null) }

    // The microphone is never open while the screen is not in front.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.onScreenStopped() }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.startVoice() else dialog = AssistantDialog.MicDenied
    }
    LaunchedEffect(vm) {
        vm.eventFlow.collect { e ->
            dialog = when (e) {
                AssistantEvent.NeedsSarvamKey -> AssistantDialog.SarvamKeyNeeded
                AssistantEvent.NeedsMicPermission -> AssistantDialog.MicRationale
                AssistantEvent.MicrophoneUnavailable -> AssistantDialog.MicUnavailable
                AssistantEvent.LooksLikeApiKey -> AssistantDialog.PastedKey
            }
        }
    }

    AssistantScreen(
        state = state,
        nav = nav,
        actions = AssistantActions(
            onInputChange = vm::onInputChange, onSend = vm::onSend, onPrompt = vm::onPromptSelected,
            onMic = {
                when {
                    state.phase == Phase.LISTENING -> vm.stopVoice()
                    ai.speechInput.hasMicrophonePermission() -> vm.startVoice()
                    else -> dialog = AssistantDialog.MicRationale
                }
            },
            onCancelRecording = vm::cancelVoice, onConfirm = vm::onConfirm, onCancelAction = vm::onCancelAction,
            onEdit = { editing = it }, onChoice = vm::onChoice, onRetry = vm::retry, onToggleSpeak = vm::toggleSpeak,
            onStopSpeaking = vm::stopSpeaking, onCancelThinking = vm::cancelThinking, onRetryTranscription = vm::retryVoice, onTryEngine = vm::startVoice, onUseHeard = vm::useHeardText, onDismissInfo = vm::dismissVoiceInfo,
            onDismissNotice = vm::dismissRecordingNotice, onDismissSpeechNote = vm::dismissSpeechNote, onDismissHint = vm::dismissTranscriptHint,
            onLoadOlder = vm::loadOlder, onNew = vm::newConversation, onHistory = { showHistory = true },
        ),
    )

    editing?.let { msg ->
        val action = msg.action
        if (action != null) EditProposalDialog(action, onApply = { change -> vm.onEdit(msg.id, change); editing = null }, onDismiss = { editing = null })
    }

    if (showHistory) HistorySheet(
        conversations = conversations,
        onOpen = { vm.openConversation(it); showHistory = false },
        onNew = { vm.newConversation(); showHistory = false },
        onDelete = { dialog = AssistantDialog.ConfirmDelete(it) },
        onDeleteAll = { dialog = AssistantDialog.ConfirmDeleteAll },
        onDismiss = { showHistory = false },
    )

    when (val d = dialog) {
        AssistantDialog.SarvamKeyNeeded -> InfoDialog(R.string.asst_need_sarvam_title, R.string.asst_need_sarvam_body, confirm = R.string.asst_open_settings, onConfirm = { dialog = null; nav.onOpenAiSettings(ProviderId.SARVAM) }, onDismiss = { dialog = null })
        AssistantDialog.MicRationale -> InfoDialog(R.string.asst_mic_why_title, R.string.asst_mic_why_body, confirm = R.string.asst_mic_allow, onConfirm = { dialog = null; permission.launch(Manifest.permission.RECORD_AUDIO) }, onDismiss = { dialog = null })
        AssistantDialog.MicDenied -> InfoDialog(R.string.asst_mic_denied_title, R.string.asst_mic_denied_body, confirm = R.string.asst_open_app_settings, onConfirm = {
            dialog = null
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }, onDismiss = { dialog = null })
        AssistantDialog.MicUnavailable -> InfoDialog(R.string.asst_mic_unavailable_title, R.string.asst_mic_unavailable_body, confirm = null, onConfirm = {}, onDismiss = { dialog = null })
        AssistantDialog.PastedKey -> InfoDialog(R.string.asst_pasted_key_title, R.string.asst_pasted_key_body, confirm = null, onConfirm = {}, onDismiss = { dialog = null })
        is AssistantDialog.ConfirmDelete -> InfoDialog(R.string.asst_delete_title, R.string.asst_delete_body, confirm = R.string.asst_delete_confirm, onConfirm = { vm.deleteConversation(d.id); dialog = null }, onDismiss = { dialog = null })
        AssistantDialog.ConfirmDeleteAll -> InfoDialog(R.string.asst_delete_all_title, R.string.asst_delete_all_body, confirm = R.string.asst_delete_confirm, onConfirm = { vm.deleteAllConversations(); dialog = null; showHistory = false }, onDismiss = { dialog = null })
        null -> Unit
    }
}

private sealed interface AssistantDialog {
    data object SarvamKeyNeeded : AssistantDialog
    data object MicRationale : AssistantDialog
    data object MicDenied : AssistantDialog
    data object MicUnavailable : AssistantDialog
    data object PastedKey : AssistantDialog
    data class ConfirmDelete(val id: String) : AssistantDialog
    data object ConfirmDeleteAll : AssistantDialog
}

@Composable
private fun InfoDialog(title: Int, body: Int, confirm: Int?, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(body)) },
        confirmButton = { if (confirm != null) TextButton(onClick = onConfirm) { Text(stringResource(confirm)) } else TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_ok)) } },
        dismissButton = { if (confirm != null) TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

data class AssistantActions(
    val onInputChange: (String) -> Unit = {}, val onSend: () -> Unit = {}, val onPrompt: (String) -> Unit = {}, val onMic: () -> Unit = {},
    val onCancelRecording: () -> Unit = {}, val onConfirm: (String) -> Unit = {}, val onCancelAction: (String) -> Unit = {},
    val onEdit: (UiMessage) -> Unit = {}, val onChoice: (String, Int) -> Unit = { _, _ -> }, val onRetry: (String) -> Unit = {},
    val onToggleSpeak: (String, String) -> Unit = { _, _ -> }, val onStopSpeaking: () -> Unit = {}, val onCancelThinking: () -> Unit = {},
    val onRetryTranscription: () -> Unit = {}, val onTryEngine: (RecognitionPreference) -> Unit = {}, val onUseHeard: () -> Unit = {}, val onDismissInfo: () -> Unit = {}, val onDismissNotice: () -> Unit = {}, val onDismissSpeechNote: () -> Unit = {},
    val onDismissHint: () -> Unit = {}, val onLoadOlder: () -> Unit = {}, val onNew: () -> Unit = {}, val onHistory: () -> Unit = {},
)

@Composable
fun AssistantScreen(state: AssistantUiState, nav: AssistantNav, actions: AssistantActions) {
    val listState = rememberLazyListState()
    val lastId = state.messages.lastOrNull()?.id
    LaunchedEffect(lastId, state.phase) {
        val count = listState.layoutInfo.totalItemsCount
        if (count > 0) listState.animateScrollToItem(count - 1)
    }

    // imePadding() keeps the input above the keyboard; the bottom bar's inset is consumed by the parent.
    Column(Modifier.fillMaxSize().imePadding()) {
        Header(state, actions)
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("assistant_messages"),
            contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            if (state.hasOlder) item(key = "older") { TextButton(onClick = actions.onLoadOlder) { Text(stringResource(R.string.asst_load_older)) } }
            if (state.messages.isEmpty()) item(key = "welcome") { Welcome(state, nav) }
            items(items = state.messages, key = { it.id }) { m ->
                MessageItem(m, state, nav, actions, isLast = m.id == lastId)
            }
        }
        StatusStrip(state, actions)
        if (state.messages.isEmpty() || state.phase == Phase.IDLE && state.input.isEmpty() && state.messages.size < 2) SuggestedPrompts(actions.onPrompt)
        InputArea(state, actions)
    }
}

@Composable
private fun Header(state: AssistantUiState, actions: AssistantActions) {
    Row(
        Modifier.fillMaxWidth().padding(start = Spacing.screenHorizontal, end = Spacing.xs, top = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Box(Modifier.size(Size.minTouchTarget).background(MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_nav_assistant), contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(Size.icon))
        }
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.assistant_name), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground)
            Text(
                stringResource(if (state.geminiReady) R.string.asst_subtitle_ready else R.string.asst_subtitle_setup),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = actions.onHistory, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_history)) }
        TextButton(onClick = actions.onNew, enabled = state.hasConversation, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_new)) }
    }
}

@Composable
private fun Welcome(state: AssistantUiState, nav: AssistantNav) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Bubble(stringResource(R.string.assistant_opening), user = false, time = null, speakerLabel = stringResource(R.string.assistant_from_daraza))
        if (!state.geminiReady) {
            DarazaCard(Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.asst_setup_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.asst_setup_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xxs))
                Button(onClick = { nav.onOpenAiSettings(ProviderId.GEMINI) }, modifier = Modifier.padding(top = Spacing.sm).defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_setup_button)) }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------- messages

@Composable
private fun MessageItem(m: UiMessage, state: AssistantUiState, nav: AssistantNav, actions: AssistantActions, isLast: Boolean) {
    val time = remember(m.createdAt) { timeText(m.createdAt) }
    when (m.kind) {
        MessageKind.USER -> Column(horizontalAlignment = Alignment.End, modifier = Modifier.fillMaxWidth()) {
            Bubble(m.text, user = true, time = time, speakerLabel = stringResource(R.string.assistant_from_you))
            // The original transcription is kept even when the user fixed it before sending.
            m.heard?.let { Text(stringResource(R.string.asst_you_said, it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = Spacing.xs)) }
        }
        MessageKind.ASSISTANT -> Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            Bubble(m.text, user = false, time = time, speakerLabel = stringResource(R.string.assistant_from_daraza))
            ListenButton(m, state, actions)
        }
        MessageKind.ANSWER -> Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Bubble(m.text, user = false, time = time, speakerLabel = stringResource(R.string.assistant_from_daraza))
            if (m.lines.isNotEmpty()) FiguresCard(m)
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
                ListenButton(m, state, actions)
                m.loanId?.let { id -> TextButton(onClick = { nav.onOpenLoan(id) }, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_open_loan)) } }
            }
        }
        MessageKind.PROPOSAL -> m.action?.let { ProposalCard(m, it, state, actions) }
        MessageKind.CHOICES -> Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Bubble(m.text, user = false, time = time, speakerLabel = stringResource(R.string.assistant_from_daraza))
            if (m.status == AssistantViewModel.STATUS_OPEN) {
                m.choices.forEachIndexed { i, label ->
                    OutlinedButton(onClick = { actions.onChoice(m.id, i) }, enabled = !state.isBusy, modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = Size.minTouchTarget)) { Text(label, modifier = Modifier.fillMaxWidth()) }
                }
            } else m.status?.removePrefix(AssistantViewModel.STATUS_CHOSE)?.takeIf { it.isNotBlank() }?.let { Text(stringResource(R.string.asst_you_chose, it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        MessageKind.RESULT -> Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            DarazaCard(Modifier.fillMaxWidth(), containerColor = MaterialTheme.colorScheme.primaryContainer, border = null) {
                Text(stringResource(R.string.asst_saved_label), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                Text(m.text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(top = Spacing.xxs))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
                ListenButton(m, state, actions)
                m.loanId?.let { id -> TextButton(onClick = { nav.onOpenLoan(id) }, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_open_loan)) } }
                m.borrowerId?.let { id -> TextButton(onClick = { nav.onOpenBorrower(id) }, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_open_borrower)) } }
            }
        }
        MessageKind.ERROR -> ErrorCard(m, isLast, nav, actions)
    }
}

@Composable
private fun ListenButton(m: UiMessage, state: AssistantUiState, actions: AssistantActions) {
    val speaking = state.speakingMessageId == m.id
    TextButton(
        onClick = { actions.onToggleSpeak(m.id, m.text) },
        enabled = !state.isBusy || speaking,
        modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget),
    ) { Text(stringResource(if (speaking) R.string.asst_stop_listening else R.string.asst_listen)) }
}

@Composable
private fun Bubble(text: String, user: Boolean, time: String?, speakerLabel: String) {
    val shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = if (user) 20.dp else 6.dp, bottomEnd = if (user) 6.dp else 20.dp)
    Box(Modifier.fillMaxWidth(), contentAlignment = if (user) Alignment.CenterEnd else Alignment.CenterStart) {
        Column(horizontalAlignment = if (user) Alignment.End else Alignment.Start) {
            Text(
                text = text, style = MaterialTheme.typography.bodyLarge,
                color = if (user) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .widthIn(max = 320.dp)
                    .background(if (user) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh, shape)
                    .padding(horizontal = Spacing.md, vertical = Spacing.sm)
                    .semantics { contentDescription = "$speakerLabel: $text" },
            )
            if (time != null) Text(time, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = Spacing.xs, vertical = 2.dp))
        }
    }
}

@Composable
private fun FiguresCard(m: UiMessage) {
    DarazaCard(Modifier.fillMaxWidth(), contentPadding = Spacing.sm) {
        Text(stringResource(R.string.asst_figures_title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        m.lines.forEach { l ->
            Row(Modifier.fillMaxWidth().padding(top = Spacing.xs).semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(l.label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                Text(l.value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End)
            }
        }
        Text(stringResource(R.string.asst_figures_note), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xs))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProposalCard(m: UiMessage, action: ProposedAction, state: AssistantUiState, actions: AssistantActions) {
    val pending = m.status == ActionStatus.PENDING.name
    DarazaCard(Modifier.fillMaxWidth().testTag("proposal_card"), containerColor = MaterialTheme.colorScheme.surface) {
        Text(stringResource(R.string.asst_understood), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text(action.card.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = Spacing.xxs))
        action.card.rows.forEach { r ->
            Row(Modifier.fillMaxWidth().padding(top = Spacing.xs).semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(r.label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                Text(r.value, style = if (r.emphasis) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium, fontWeight = if (r.emphasis) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.weight(1.2f), textAlign = androidx.compose.ui.text.style.TextAlign.End)
            }
        }
        action.card.notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xs)) }
        HorizontalDivider(Modifier.padding(vertical = Spacing.sm), color = MaterialTheme.colorScheme.outlineVariant)
        if (pending) {
            Text(stringResource(R.string.asst_nothing_saved_yet), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(Modifier.padding(top = Spacing.xs), horizontalArrangement = Arrangement.spacedBy(Spacing.xs), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                val executing = state.phase == Phase.EXECUTING
                Button(onClick = { actions.onConfirm(m.id) }, enabled = !state.isBusy, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget).testTag("confirm_action")) {
                    Text(stringResource(if (executing) R.string.asst_saving else R.string.asst_confirm))
                }
                OutlinedButton(onClick = { actions.onEdit(m) }, enabled = !state.isBusy, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget).testTag("edit_action")) { Text(stringResource(R.string.action_edit)) }
                TextButton(onClick = { actions.onCancelAction(m.id) }, enabled = !state.isBusy, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget).testTag("cancel_action")) { Text(stringResource(R.string.action_cancel)) }
            }
        } else {
            Text(
                stringResource(when (m.status) { ActionStatus.EXECUTED.name -> R.string.asst_status_saved; ActionStatus.CANCELLED.name -> R.string.asst_status_cancelled; ActionStatus.SUPERSEDED.name -> R.string.asst_status_replaced; else -> R.string.asst_status_closed }),
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ErrorCard(m: UiMessage, isLast: Boolean, nav: AssistantNav, actions: AssistantActions) {
    val err = m.error
    val text = when {
        err == AiError.NotConfigured -> stringResource(R.string.asst_err_not_configured)
        err != null -> err.message()
        else -> m.text
    }
    val needsSettings = err == AiError.NotConfigured || err == AiError.InvalidApiKey || err == AiError.KeyUnrecoverable
    DarazaCard(Modifier.fillMaxWidth().testTag("error_card"), containerColor = MaterialTheme.colorScheme.errorContainer, border = null) {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onErrorContainer)
        if (err != null && isLast && m.status == null) {
            Row(Modifier.padding(top = Spacing.xs), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                if (needsSettings) Button(onClick = { nav.onOpenAiSettings(ProviderId.GEMINI) }, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_open_settings)) }
                else if (err.retryable || err is AiError.RateLimited || err == AiError.InvalidResponse || err == AiError.ModelUnavailable || err == AiError.QuotaExceeded) OutlinedButton(onClick = { actions.onRetry(m.id) }, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget).testTag("retry")) { Text(stringResource(R.string.asst_retry)) }
                if (err == AiError.ModelUnavailable) TextButton(onClick = { nav.onOpenAiSettings(ProviderId.GEMINI) }, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_open_settings)) }
            }
        }
        if (needsSettings && isLast && m.status != null) Unit
        if (err != null && err != AiError.NotConfigured) Text(stringResource(R.string.asst_manual_still_works), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.padding(top = Spacing.xs))
    }
}

// ---------------------------------------------------------------------------------------------- status, input

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatusStrip(state: AssistantUiState, actions: AssistantActions) {
    val label = when (state.phase) {
        Phase.IDLE -> null
        Phase.INITIALIZING -> R.string.asst_phase_initializing
        Phase.LISTENING -> R.string.asst_phase_recording
        Phase.PROCESSING_AUDIO -> R.string.asst_phase_processing
        Phase.THINKING -> R.string.asst_phase_thinking
        Phase.WAITING_CONFIRMATION -> R.string.asst_phase_waiting
        Phase.EXECUTING -> R.string.asst_phase_executing
        Phase.SPEAKING -> R.string.asst_phase_speaking
        Phase.ERROR -> R.string.asst_phase_error
    }
    val notice = state.recordingNotice
    val note = state.speechNote
    if (label == null && notice == null && note == null && state.voiceInfo == null) return
    Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.screenHorizontal, vertical = Spacing.xxs).semantics { liveRegion = LiveRegionMode.Polite }) {
        if (label != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text(stringResource(label), style = MaterialTheme.typography.labelLarge, color = if (state.phase == Phase.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, modifier = Modifier.testTag("phase_label"))
            if (state.phase == Phase.THINKING) TextButton(onClick = actions.onCancelThinking) { Text(stringResource(R.string.action_cancel)) }
            if (state.phase == Phase.SPEAKING) TextButton(onClick = actions.onStopSpeaking) { Text(stringResource(R.string.asst_stop_listening)) }
        }
        state.voiceInfo?.let { info ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(voiceInfoText(info)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f).testTag("voice_info"))
                TextButton(onClick = actions.onDismissInfo) { Text(stringResource(R.string.asst_dismiss)) }
            }
        }
        if (notice != null) {
            Text(voiceErrorText(notice.error), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("voice_error"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                if (notice.canRetry) OutlinedButton(onClick = actions.onRetryTranscription, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_retry_transcription)) }
                // Only offered when it could help, and always the user's own explicit choice.
                if (notice.error is SpeechError.Network && notice.onDeviceAvailable && notice.provider != SpeechProvider.ANDROID_ON_DEVICE)
                    OutlinedButton(onClick = { actions.onTryEngine(RecognitionPreference.PREFER_ON_DEVICE) }, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_try_on_device)) }
                if (notice.sarvamAvailable && notice.provider != SpeechProvider.SARVAM && notice.error !is SpeechError.NoMatch && notice.error !is SpeechError.SpeechTimeout)
                    OutlinedButton(onClick = { actions.onTryEngine(RecognitionPreference.SARVAM) }, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_try_sarvam)) }
                TextButton(onClick = actions.onDismissNotice, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_type_instead)) }
            }
        }
        if (note != null && note != SpeechNote.STOPPED) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(if (note == SpeechNote.NO_VOICE) R.string.asst_speech_no_voice else R.string.asst_speech_failed), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            TextButton(onClick = actions.onDismissSpeechNote) { Text(stringResource(R.string.asst_dismiss)) }
        }
    }
}

@Composable
private fun SuggestedPrompts(onPrompt: (String) -> Unit) {
    val prompts = listOf(stringResource(R.string.prompt_owed), stringResource(R.string.prompt_new_loan), stringResource(R.string.prompt_not_repaid), stringResource(R.string.prompt_interest))
    val description = stringResource(R.string.assistant_suggestions_cd)
    LazyRow(Modifier.fillMaxWidth().semantics { contentDescription = description }, contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        items(items = prompts, key = { it }) { p -> SuggestionChip(onClick = { onPrompt(p) }, label = { Text(p) }) }
    }
}

@Composable
private fun InputArea(state: AssistantUiState, actions: AssistantActions) {
    Column {
        if (state.checkingTranscript && state.phase != Phase.LISTENING && state.phase != Phase.INITIALIZING && state.phase != Phase.PROCESSING_AUDIO) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.screenHorizontal), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.asst_check_heard), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f).testTag("check_heard"))
                if (state.canEditHeard) TextButton(onClick = actions.onUseHeard, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget).testTag("use_heard")) { Text(stringResource(R.string.asst_use_heard)) }
                TextButton(onClick = actions.onDismissHint) { Text(stringResource(R.string.asst_dismiss)) }
            }
        }
        when (state.phase) {
            Phase.INITIALIZING, Phase.LISTENING, Phase.PROCESSING_AUDIO -> ListeningBar(state, actions)
            else -> TypingBar(state, actions)
        }
    }
}

/**
 * The red dot and timer appear ONLY while the microphone is really open (LISTENING). While the recogniser is still starting, or
 * after speech has ended, the bar says exactly that instead.
 */
@Composable
private fun ListeningBar(state: AssistantUiState, actions: AssistantActions) {
    val seconds = (state.recordingMillis / 1000).toInt()
    val clock = "%d:%02d".format(seconds / 60, seconds % 60)
    val listening = state.phase == Phase.LISTENING
    val spoken = if (listening) pluralStringResource(R.plurals.asst_recording_cd, seconds, seconds) else stringResource(R.string.asst_not_listening_cd)
    Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.sm, vertical = Spacing.sm).testTag("recording_bar")) {
        if (state.partialText.isNotBlank()) {
            DarazaCard(Modifier.fillMaxWidth().padding(bottom = Spacing.xs), contentPadding = Spacing.sm) {
                Text(stringResource(R.string.asst_hearing), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(state.partialText, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("partial_text"))
            }
        }
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = spoken }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            if (listening) Box(Modifier.size(14.dp).background(Color(0xFFD32F2F), CircleShape).testTag("listening_dot"))
            Column(Modifier.weight(1f)) {
                when (state.phase) {
                    Phase.LISTENING -> {
                        Text(stringResource(R.string.asst_listening_time, clock), style = MaterialTheme.typography.titleMedium)
                        LinearProgressIndicator(progress = { state.recordingLevel }, modifier = Modifier.fillMaxWidth().padding(top = Spacing.xxs))
                    }
                    Phase.INITIALIZING -> Text(stringResource(R.string.asst_phase_initializing), style = MaterialTheme.typography.titleMedium)
                    else -> Text(stringResource(R.string.asst_phase_processing), style = MaterialTheme.typography.titleMedium)
                }
                state.voiceProvider?.let { Text(stringResource(providerLabel(it)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("voice_provider")) }
                state.detectedLanguage?.let { Text(stringResource(R.string.asst_detected_language, it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            TextButton(onClick = actions.onCancelRecording, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget).testTag("cancel_recording")) { Text(stringResource(R.string.action_cancel)) }
            if (listening) Button(onClick = actions.onMic, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget).testTag("stop_recording")) { Text(stringResource(R.string.asst_stop)) }
        }
    }
}

@Composable private fun providerLabel(p: SpeechProvider): Int = when (p) {
    SpeechProvider.ANDROID_DEFAULT -> R.string.asst_provider_default
    SpeechProvider.ANDROID_ON_DEVICE -> R.string.asst_provider_on_device
    SpeechProvider.SARVAM -> R.string.asst_provider_sarvam
}

private fun voiceInfoText(i: VoiceInfo): Int = when (i) {
    VoiceInfo.USING_DEVICE_SERVICE_NOT_ON_DEVICE -> R.string.asst_info_not_on_device
    VoiceInfo.USING_ON_DEVICE_FALLBACK -> R.string.asst_info_on_device_fallback
    VoiceInfo.USING_SARVAM_LANGUAGE -> R.string.asst_info_sarvam_language
    VoiceInfo.CANCELLED -> R.string.asst_info_cancelled
}

@Composable
private fun voiceErrorText(e: SpeechError): String = when (e) {
    SpeechError.ServiceUnavailable -> stringResource(R.string.speech_err_service)
    SpeechError.OnDeviceUnavailable -> stringResource(R.string.speech_err_on_device)
    SpeechError.PermissionDenied -> stringResource(R.string.asst_mic_denied_body)
    SpeechError.Network -> stringResource(R.string.speech_err_network)
    SpeechError.NoMatch -> stringResource(R.string.speech_err_no_match)
    SpeechError.SpeechTimeout -> stringResource(R.string.speech_err_timeout)
    SpeechError.Busy -> stringResource(R.string.speech_err_busy)
    SpeechError.LanguageNotSupported -> stringResource(R.string.speech_err_language)
    SpeechError.LanguageUnavailable -> stringResource(R.string.speech_err_language_pack)
    SpeechError.ServiceDisconnected -> stringResource(R.string.speech_err_disconnected)
    SpeechError.TooManyRequests -> stringResource(R.string.speech_err_busy)
    SpeechError.Audio, SpeechError.MicrophoneUnavailable -> stringResource(R.string.asst_mic_unavailable_body)
    SpeechError.Client, SpeechError.Server, is SpeechError.Unknown -> stringResource(R.string.speech_err_generic)
    SpeechError.SarvamNotConfigured -> stringResource(R.string.asst_need_sarvam_body)
    is SpeechError.Sarvam -> e.error.message()
}

@Composable
private fun TypingBar(state: AssistantUiState, actions: AssistantActions) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Spacing.sm, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xxs),
    ) {
        OutlinedTextField(
            value = state.input, onValueChange = actions.onInputChange,
            modifier = Modifier.weight(1f).testTag("assistant_input"),
            placeholder = { Text(stringResource(R.string.assistant_input_placeholder)) },
            maxLines = 4, shape = MaterialTheme.shapes.extraLarge,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { if (state.canSend) actions.onSend() }),
        )
        if (state.voiceInputEnabled) IconButton(onClick = actions.onMic, enabled = !state.isBusy, modifier = Modifier.size(Size.minTouchTarget).testTag("mic_button")) {
            Icon(painterResource(R.drawable.ic_mic), contentDescription = stringResource(R.string.asst_mic_cd), tint = if (state.isBusy) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
        }
        FilledIconButton(
            onClick = actions.onSend, enabled = state.canSend, modifier = Modifier.size(Size.minTouchTarget).testTag("send_button"),
            colors = IconButtonDefaults.filledIconButtonColors(disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest, disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant),
        ) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = stringResource(R.string.assistant_send_cd)) }
    }
}

// ---------------------------------------------------------------------------------------------- history

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HistorySheet(
    conversations: List<ConversationSummary>, onOpen: (String) -> Unit, onNew: () -> Unit, onDelete: (String) -> Unit, onDeleteAll: () -> Unit, onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = Spacing.screenHorizontal).padding(bottom = Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text(stringResource(R.string.asst_history_title), style = MaterialTheme.typography.titleLarge)
            Button(onClick = onNew, modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_new_conversation)) }
            if (conversations.isEmpty()) Text(stringResource(R.string.asst_history_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = Spacing.sm))
            LazyColumn(Modifier.weight(1f, fill = false)) {
                items(conversations, key = { it.id }) { c ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { onOpen(c.id) }, modifier = Modifier.weight(1f).defaultMinSize(minHeight = Size.minTouchTarget)) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(c.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2)
                                Text(stringResource(R.string.asst_history_row, pluralStringResource(R.plurals.asst_messages, c.messageCount, c.messageCount), com.daraza.app.util.DateFormatter.format(Instant.ofEpochMilli(c.updatedAt))), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        TextButton(onClick = { onDelete(c.id) }, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_delete), color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
            if (conversations.isNotEmpty()) TextButton(onClick = onDeleteAll, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_delete_all), color = MaterialTheme.colorScheme.error) }
            Text(stringResource(R.string.asst_history_privacy), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private val timeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm a")
private fun timeText(millis: Long): String = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(timeFormat)

@androidx.compose.ui.tooling.preview.Preview(showBackground = true)
@Composable
private fun AssistantPreview() {
    DarazaTheme(darkTheme = false) {
        AssistantScreen(
            AssistantUiState(messages = listOf(UiMessage("1", MessageKind.USER, "How much does Rahul owe me?", 0), UiMessage("2", MessageKind.ASSISTANT, "Rahul currently owes you ₹5,100.00.", 0)), geminiReady = true),
            AssistantNav({}, {}, {}), AssistantActions(),
        )
    }
}
