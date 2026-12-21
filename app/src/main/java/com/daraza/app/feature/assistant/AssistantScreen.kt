package com.daraza.app.feature.assistant

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.annotation.StringRes
import com.daraza.app.R
import com.daraza.app.ai.AiStrings
import com.daraza.app.ai.action.ActionStatus
import com.daraza.app.ai.action.ProposedAction
import com.daraza.app.ai.conversation.ConversationSummary
import com.daraza.app.ai.conversation.MessageKind
import com.daraza.app.ai.local.LocalCapabilityIssue
import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.ChatProvider
import com.daraza.app.ai.provider.ProviderId
import com.daraza.app.ai.speech.RecognitionPreference
import com.daraza.app.ai.speech.SpeechError
import com.daraza.app.ai.speech.SpeechProvider
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.feature.ai.message
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.StatusBadgePill
import com.daraza.app.ui.components.TintedCircleIcon
import com.daraza.app.ui.theme.DarazaTheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class AssistantNav(
    val onOpenLoan: (String) -> Unit,
    val onOpenBorrower: (String) -> Unit,
    val onOpenAiSettings: (ProviderId) -> Unit,
    val onOpenSettings: () -> Unit = {},
    val onOpenAnalytics: () -> Unit = {},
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
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.onScreenResumed() }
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
            onUseGemini = vm::switchToGemini,
            onSelectSpeechScript = vm::selectSpeechScript,
            onCopyPrevious = vm::copyPreviousToInput,
        ),
    )

    editing?.let { msg ->
        val action = msg.action
        if (action != null) {
            EditProposalDialog(
                action,
                respondInHindi = msg.hindi ?: state.respondInHindi,
                onApply = { change -> vm.onEdit(msg.id, change); editing = null },
                onDismiss = { editing = null },
            )
        }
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
    val onUseGemini: () -> Unit = {},
    val onSelectSpeechScript: (String) -> Unit = {},
    val onCopyPrevious: () -> Unit = {},
)

@Composable
fun AssistantScreen(state: AssistantUiState, nav: AssistantNav, actions: AssistantActions) {
    val listState = rememberLazyListState()
    val lastId = state.messages.lastOrNull()?.id
    LaunchedEffect(lastId, state.phase) {
        val count = listState.layoutInfo.totalItemsCount
        if (count > 0) listState.animateScrollToItem(count - 1)
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Header(state, actions)
        HorizontalDivider(color = DarazaTheme.colors.hairlineBorder)
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("assistant_messages"),
            contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            if (state.hasOlder) item(key = "older") { TextButton(onClick = actions.onLoadOlder) { Text(stringResource(R.string.asst_load_older)) } }
            if (state.messages.isEmpty()) item(key = "welcome") { Welcome(state, nav, actions) }
            items(items = state.messages, key = { it.id }) { m ->
                MessageItem(m, state, nav, actions, isLast = m.id == lastId)
            }
        }
        StatusStrip(state, actions)
        InputArea(state, actions)
    }
}

@Composable
private fun Header(state: AssistantUiState, actions: AssistantActions) {
    val ext = DarazaTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Spacing.screenHorizontal, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        Image(
            painter = painterResource(R.drawable.daraza_dashboard_logo),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(30.dp),
        )
        Text(
            stringResource(R.string.assistant_name),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
        )
        StatusBadgePill(
            text = stringResource(if (state.chatProvider == ChatProvider.LOCAL) R.string.asst_provider_local else R.string.asst_provider_gemini),
            containerColor = ext.mintTile,
            contentColor = ext.onMintTile,
            modifier = Modifier.testTag("assistant_provider_badge"),
        )
        Box(Modifier.weight(1f))
        TextButton(
            onClick = actions.onHistory,
            contentPadding = PaddingValues(horizontal = Spacing.xs),
            modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget),
        ) {
            Text(stringResource(R.string.asst_history), maxLines = 1, softWrap = false)
        }
        TextButton(
            onClick = actions.onNew,
            enabled = state.hasConversation,
            contentPadding = PaddingValues(horizontal = Spacing.xs),
            modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget),
        ) {
            Text(stringResource(R.string.asst_new), maxLines = 1, softWrap = false)
        }
    }
}

@Composable
private fun Welcome(state: AssistantUiState, nav: AssistantNav, actions: AssistantActions) {
    val ext = DarazaTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(top = Spacing.xs),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            Image(
                painter = painterResource(R.drawable.daraza_dashboard_logo),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(60.dp),
            )
            Text(
                stringResource(R.string.assistant_opening),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurface,
            )
            val subtitleRes = when (state.chatProvider) {
                ChatProvider.GEMINI -> if (state.geminiReady) R.string.asst_subtitle_ready else R.string.asst_subtitle_setup
                ChatProvider.LOCAL -> if (state.localReady) R.string.asst_subtitle_local_ready else R.string.asst_subtitle_local_setup
            }
            Text(
                stringResource(subtitleRes),
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            CapabilityMiniCard(
                iconRes = R.drawable.ic_mic,
                title = stringResource(R.string.asst_cap_speak_title),
                subtitle = stringResource(R.string.asst_cap_speak_sub),
                bg = ext.mintTile,
                fg = ext.onMintTile,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            CapabilityMiniCard(
                iconRes = R.drawable.ic_sparkles,
                title = stringResource(R.string.asst_cap_actions_title),
                subtitle = stringResource(R.string.asst_cap_actions_sub),
                bg = ext.amberTile,
                fg = ext.onAmberTile,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            CapabilityMiniCard(
                iconRes = R.drawable.ic_nav_analytics,
                title = stringResource(R.string.asst_cap_insights_title),
                subtitle = stringResource(R.string.asst_cap_insights_sub),
                bg = ext.tealTile,
                fg = ext.onTealTile,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
        }

        if (!state.assistantReady) {
            if (state.chatProvider == ChatProvider.GEMINI) {
                DarazaCard(Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.asst_setup_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.asst_setup_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xxs))
                    Button(
                        onClick = { nav.onOpenAiSettings(ProviderId.GEMINI) },
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.padding(top = Spacing.sm).defaultMinSize(minHeight = Size.minTouchTarget),
                    ) { Text(stringResource(R.string.asst_setup_button)) }
                }
            } else if (state.localModelLoading) {
                DarazaCard(Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(
                            stringResource(R.string.ai_local_loading),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            } else {
                DarazaCard(Modifier.fillMaxWidth().testTag("local_setup_card")) {
                    val rec = state.recommendedLocalModel
                    if (state.localModelSupported && rec != null) {
                        Text(stringResource(R.string.asst_local_setup_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Surface(
                            modifier = Modifier.fillMaxWidth().padding(top = Spacing.xs),
                            shape = RoundedCornerShape(12.dp),
                            color = ext.mintTile,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)),
                        ) {
                            val recText = if (state.deviceRamGb > 0) {
                                stringResource(R.string.asst_local_recommended_ram, state.deviceRamGb, rec.title, rec.tier, rec.approximateSize)
                            } else {
                                stringResource(R.string.asst_local_recommended_generic, rec.title, rec.tier, rec.approximateSize)
                            }
                            Text(
                                recText,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = ext.onMintTile,
                                modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xs),
                            )
                        }
                        Text(stringResource(R.string.asst_local_setup_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xs))
                    } else {
                        Text(stringResource(R.string.asst_local_unsupported_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        localUnavailableDetail(state.localUnavailableIssue)?.let { reason ->
                            Text(reason, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = Spacing.xxs))
                        }
                        Text(stringResource(R.string.asst_local_unsupported_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xxs))
                    }
                    Row(
                        modifier = Modifier.padding(top = Spacing.sm),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    ) {
                        if (state.localModelSupported) {
                            Button(
                                onClick = nav.onOpenSettings,
                                shape = RoundedCornerShape(50),
                                modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget),
                            ) { Text(stringResource(R.string.asst_local_open_settings)) }
                            OutlinedButton(
                                onClick = actions.onUseGemini,
                                shape = RoundedCornerShape(50),
                                modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget),
                            ) { Text(stringResource(R.string.asst_local_use_gemini)) }
                        } else {
                            Button(
                                onClick = actions.onUseGemini,
                                shape = RoundedCornerShape(50),
                                modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget),
                            ) { Text(stringResource(R.string.asst_local_use_gemini)) }
                        }
                    }
                }
            }
        }

        SuggestedPrompts(actions.onPrompt)
    }
}

@Composable
private fun localUnavailableDetail(issue: LocalCapabilityIssue?): String? = when (issue) {
    LocalCapabilityIssue.UNSUPPORTED_ABI -> stringResource(R.string.ai_local_issue_abi)
    LocalCapabilityIssue.LOW_RAM_FLAG -> stringResource(R.string.ai_local_issue_low_ram)
    LocalCapabilityIssue.INSUFFICIENT_RAM -> stringResource(R.string.ai_local_issue_ram_min, 3)
    null -> null
}

@Composable
private fun CapabilityMiniCard(
    iconRes: Int,
    title: String,
    subtitle: String,
    bg: Color,
    fg: Color,
    modifier: Modifier = Modifier,
) {
    Surface(modifier = modifier, shape = RoundedCornerShape(16.dp), color = bg) {
        Column(
            modifier = Modifier.padding(Spacing.sm),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.xxs),
        ) {
            Icon(painterResource(iconRes), contentDescription = null, tint = fg, modifier = Modifier.size(20.dp))
            Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
    }
}

// ---------------------------------------------------------------------------------------------- messages

@Composable
private fun msgText(hi: Boolean, @StringRes resId: Int, hindi: String): String =
    if (hi) hindi else stringResource(resId)

@Composable
private fun MessageItem(m: UiMessage, state: AssistantUiState, nav: AssistantNav, actions: AssistantActions, isLast: Boolean) {
    val time = remember(m.createdAt) { timeText(m.createdAt) }
    val ext = DarazaTheme.colors
    val msgHi = m.hindi ?: when (state.explicitSpeechScriptTag) {
        "hi-IN" -> true
        "en-IN" -> false
        else -> state.respondInHindi || AiStrings.containsDevanagari(m.text)
    }
    when (m.kind) {
        MessageKind.USER -> Column(horizontalAlignment = Alignment.End, modifier = Modifier.fillMaxWidth()) {
            Bubble(m.text, user = true, time = time, speakerLabel = msgText(msgHi, R.string.assistant_from_you, "आप"), showCopy = true, hi = msgHi)
            m.heard?.let {
                val heardHi = msgHi || (state.explicitSpeechScriptTag != "en-IN" && AiStrings.containsDevanagari(it))
                Text(
                    if (heardHi) "आपने कहा: $it" else stringResource(R.string.asst_you_said, it),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = Spacing.xs, end = 34.dp, top = 2.dp),
                )
            }
        }
        MessageKind.ASSISTANT -> Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            Bubble(m.text, user = false, time = time, speakerLabel = msgText(msgHi, R.string.assistant_from_daraza, "Daraza"), hi = msgHi)
            Row(verticalAlignment = Alignment.CenterVertically) {
                ListenButton(m, state, actions, msgHi)
                CopyMessageTextButton(m.text, msgHi)
            }
        }
        MessageKind.ANSWER -> {
            val answerHi = msgHi
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                TintedCircleIcon(
                    icon = painterResource(R.drawable.ic_sparkles),
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    size = 28.dp,
                    iconSize = 14.dp,
                    modifier = Modifier.padding(top = Spacing.xs),
                )
                DarazaCard(modifier = Modifier.weight(1f), contentPadding = Spacing.md) {
                    Text(m.text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                    if (m.lines.isNotEmpty()) {
                        Surface(
                            modifier = Modifier.fillMaxWidth().padding(top = Spacing.sm),
                            shape = RoundedCornerShape(14.dp),
                            color = ext.mintTile,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                        ) {
                            Column(modifier = Modifier.padding(Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                                    Icon(painterResource(R.drawable.ic_nav_analytics), contentDescription = null, tint = ext.onMintTile, modifier = Modifier.size(16.dp))
                                    Text(msgText(answerHi, R.string.asst_figures_title, "आपके बहीखाते से आँकड़े"), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = ext.onMintTile)
                                }
                                m.lines.forEachIndexed { idx, l ->
                                    if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                                        Text(l.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                                        Text(l.value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
                                    }
                                }
                                Text(msgText(answerHi, R.string.asst_figures_note, "इस फ़ोन पर Daraza द्वारा गणना की गई।"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                            }
                        }
                    }
                    FlowRow(
                        modifier = Modifier.padding(top = Spacing.xs),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        ListenButton(m, state, actions, answerHi)
                        CopyMessageTextButton(m.text, answerHi)
                        m.loanId?.let { id ->
                            OutlinedButton(
                                onClick = { nav.onOpenLoan(id) },
                                shape = RoundedCornerShape(50),
                                contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = 4.dp),
                                modifier = Modifier.defaultMinSize(minHeight = 36.dp),
                            ) { Text(msgText(answerHi, R.string.asst_open_loan, "कर्ज़ खोलें"), style = MaterialTheme.typography.labelMedium) }
                        }
                        if (m.lines.isNotEmpty()) {
                            OutlinedButton(
                                onClick = nav.onOpenAnalytics,
                                shape = RoundedCornerShape(50),
                                contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = 4.dp),
                                modifier = Modifier.defaultMinSize(minHeight = 36.dp),
                            ) { Text(msgText(answerHi, R.string.asst_view_analytics, "विश्लेषण देखें"), style = MaterialTheme.typography.labelMedium) }
                        }
                        Text(time, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        MessageKind.PROPOSAL -> m.action?.let { ProposalCard(m, it, state, actions) }
        MessageKind.CHOICES -> Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Bubble(m.text, user = false, time = time, speakerLabel = msgText(msgHi, R.string.assistant_from_daraza, "Daraza"), hi = msgHi)
            if (m.status == AssistantViewModel.STATUS_OPEN) {
                m.choices.forEachIndexed { i, label ->
                    OutlinedButton(
                        onClick = { actions.onChoice(m.id, i) },
                        enabled = !state.isBusy,
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = Spacing.md, vertical = Spacing.sm),
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = Size.minTouchTarget),
                    ) { Text(label, textAlign = TextAlign.Start, modifier = Modifier.fillMaxWidth()) }
                }
            } else m.status?.removePrefix(AssistantViewModel.STATUS_CHOSE)?.takeIf { it.isNotBlank() }?.let {
                Text(if (msgHi) "आपने चुना: $it" else stringResource(R.string.asst_you_chose, it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        MessageKind.RESULT -> Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            DarazaCard(Modifier.fillMaxWidth(), containerColor = ext.mintTile, border = null) {
                Text(msgText(msgHi, R.string.asst_saved_label, "सेव हुआ"), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = ext.onMintTile)
                Text(m.text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(top = Spacing.xxs))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
                ListenButton(m, state, actions, msgHi)
                m.loanId?.let { id -> TextButton(onClick = { nav.onOpenLoan(id) }, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(msgText(msgHi, R.string.asst_open_loan, "कर्ज़ खोलें")) } }
                m.borrowerId?.let { id -> TextButton(onClick = { nav.onOpenBorrower(id) }, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(msgText(msgHi, R.string.asst_open_borrower, "उधारकर्ता खोलें")) } }
            }
        }
        MessageKind.ERROR -> ErrorCard(m, isLast, state, nav, actions)
    }
}

@Composable
private fun ListenButton(m: UiMessage, state: AssistantUiState, actions: AssistantActions, hi: Boolean = false) {
    val speaking = state.speakingMessageId == m.id
    TextButton(
        onClick = { actions.onToggleSpeak(m.id, m.text) },
        enabled = !state.isBusy || speaking,
        modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget),
    ) { Text(msgText(hi, if (speaking) R.string.asst_stop_listening else R.string.asst_listen, if (speaking) "रोकें" else "सुनें")) }
}

@Composable
private fun CopyIcon(copied: Boolean, contentDescription: String?, tint: Color = Color.Unspecified, modifier: Modifier = Modifier) {
    if (copied) {
        Icon(Icons.Filled.Check, contentDescription = contentDescription, tint = tint, modifier = modifier)
    } else {
        Icon(painterResource(R.drawable.ic_copy), contentDescription = contentDescription, tint = tint, modifier = modifier)
    }
}

@Composable
private fun CopyMessageTextButton(text: String, hi: Boolean = false) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(text) { mutableStateOf(false) }
    TextButton(
        onClick = {
            clipboard.setText(AnnotatedString(text))
            copied = true
        },
        contentPadding = PaddingValues(horizontal = Spacing.xs),
        modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget),
    ) {
        CopyIcon(
            copied = copied,
            contentDescription = msgText(hi, R.string.asst_copy_message_cd, "संदेश कॉपी करें"),
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(14.dp),
        )
        Text(
            msgText(hi, if (copied) R.string.asst_copied else R.string.asst_copy_message, if (copied) "कॉपी हुआ" else "कॉपी"),
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

@Composable
private fun Bubble(text: String, user: Boolean, time: String?, speakerLabel: String, showCopy: Boolean = false, hi: Boolean = false) {
    val ext = DarazaTheme.colors
    val clipboard = LocalClipboardManager.current
    var copied by remember(text) { mutableStateOf(false) }
    val shape = RoundedCornerShape(
        topStart = 20.dp,
        topEnd = 20.dp,
        bottomStart = if (user) 20.dp else 6.dp,
        bottomEnd = if (user) 6.dp else 20.dp,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (user) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Bottom,
    ) {
        if (!user) {
            TintedCircleIcon(
                icon = painterResource(R.drawable.ic_sparkles),
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                size = 28.dp,
                iconSize = 14.dp,
                modifier = Modifier.padding(end = Spacing.xs, bottom = if (time != null) 20.dp else 2.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f, fill = false),
            horizontalAlignment = if (user) Alignment.End else Alignment.Start,
        ) {
            Surface(
                shape = shape,
                color = if (user) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                border = if (user) null else BorderStroke(1.dp, ext.hairlineBorder),
                modifier = Modifier.widthIn(max = 300.dp),
            ) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (user) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .padding(horizontal = Spacing.md, vertical = Spacing.sm)
                        .semantics { contentDescription = "$speakerLabel: $text" },
                )
            }
            if (time != null || showCopy) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                    modifier = Modifier.padding(horizontal = Spacing.xs, vertical = 2.dp),
                ) {
                    if (showCopy) {
                        TextButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(text))
                                copied = true
                            },
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                            modifier = Modifier.defaultMinSize(minHeight = 24.dp),
                        ) {
                            CopyIcon(
                                copied = copied,
                                contentDescription = msgText(hi, R.string.asst_copy_message_cd, "संदेश कॉपी करें"),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                msgText(hi, if (copied) R.string.asst_copied else R.string.asst_copy_message, if (copied) "कॉपी हुआ" else "कॉपी"),
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(start = 3.dp),
                            )
                        }
                    }
                    if (time != null) {
                        Text(time, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        if (user) {
            Box(
                modifier = Modifier
                    .padding(start = Spacing.xs, bottom = if (time != null) 20.dp else 2.dp)
                    .size(26.dp)
                    .background(ext.mintTile, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Person, contentDescription = null, tint = ext.onMintTile, modifier = Modifier.size(14.dp))
            }
        }
    }
}

@Composable
private fun ProposalCard(m: UiMessage, action: ProposedAction, state: AssistantUiState, actions: AssistantActions) {
    val pending = m.status == ActionStatus.PENDING.name
    val ext = DarazaTheme.colors
    val cardHi = m.hindi ?: (state.respondInHindi || AiStrings.containsDevanagari(action.card.title))
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Image(
            painter = painterResource(R.drawable.daraza_dashboard_logo),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.padding(top = Spacing.xs).size(30.dp),
        )
        DarazaCard(Modifier.weight(1f).testTag("proposal_card"), containerColor = MaterialTheme.colorScheme.surface) {
            Text(msgText(cardHi, R.string.asst_understood, "मैंने यह समझा"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text(action.card.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 2.dp))
            Surface(
                modifier = Modifier.fillMaxWidth().padding(top = Spacing.sm),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, ext.hairlineBorder),
            ) {
                Column(modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xs)) {
                    action.card.rows.forEachIndexed { i, r ->
                        if (i > 0) HorizontalDivider(color = ext.hairlineBorder)
                        Row(Modifier.fillMaxWidth().padding(vertical = Spacing.xs).semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                            Text(r.label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                            Text(r.value, style = if (r.emphasis) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium, fontWeight = if (r.emphasis) FontWeight.Bold else FontWeight.Medium, modifier = Modifier.weight(1.2f), textAlign = TextAlign.End)
                        }
                    }
                }
            }
            action.card.notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xs)) }
            if (pending) {
                Text(msgText(cardHi, R.string.asst_nothing_saved_yet, "पुष्टि करने तक कुछ भी सेव नहीं होता।"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.sm))
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = Spacing.xs).height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    OutlinedButton(
                        onClick = { actions.onEdit(m) },
                        enabled = !state.isBusy,
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs),
                        modifier = Modifier.weight(1f).fillMaxHeight().defaultMinSize(minHeight = Size.minTouchTarget).testTag("edit_action"),
                    ) {
                        Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(msgText(cardHi, R.string.action_edit, "बदलें"), textAlign = TextAlign.Center, modifier = Modifier.padding(start = Spacing.xxs))
                    }
                    val executing = state.phase == Phase.EXECUTING
                    Button(
                        onClick = { actions.onConfirm(m.id) },
                        enabled = !state.isBusy,
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs),
                        modifier = Modifier.weight(1f).fillMaxHeight().defaultMinSize(minHeight = Size.minTouchTarget).testTag("confirm_action"),
                    ) {
                        Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(msgText(cardHi, if (executing) R.string.asst_saving else R.string.asst_confirm, if (executing) "सेव हो रहा है…" else "पुष्टि करें"), textAlign = TextAlign.Center, modifier = Modifier.padding(start = Spacing.xxs))
                    }
                }
                TextButton(
                    onClick = { actions.onCancelAction(m.id) },
                    enabled = !state.isBusy,
                    modifier = Modifier.align(Alignment.CenterHorizontally).defaultMinSize(minHeight = Size.minTouchTarget).testTag("cancel_action"),
                ) { Text(msgText(cardHi, R.string.action_cancel, "रद्द करें")) }
            } else {
                Text(
                    when (m.status) {
                        ActionStatus.EXECUTED.name -> msgText(cardHi, R.string.asst_status_saved, "सेव हो गया। यह अब आपके बहीखाते में है।")
                        ActionStatus.CANCELLED.name -> msgText(cardHi, R.string.asst_status_cancelled, "रद्द किया गया। कुछ सेव नहीं हुआ।")
                        ActionStatus.SUPERSEDED.name -> msgText(cardHi, R.string.asst_status_replaced, "नीचे संपादित संस्करण से बदल दिया गया।")
                        else -> msgText(cardHi, R.string.asst_status_closed, "बंद।")
                    },
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.sm),
                )
            }
        }
    }
}

@Composable
private fun ErrorCard(m: UiMessage, isLast: Boolean, state: AssistantUiState, nav: AssistantNav, actions: AssistantActions) {
    val err = m.error
    val isLocal = state.chatProvider == ChatProvider.LOCAL
    val needsSettings = if (isLocal) err == AiError.NotConfigured else err == AiError.NotConfigured || err == AiError.InvalidApiKey || err == AiError.KeyUnrecoverable
    val keyNowReady = needsSettings && state.assistantReady
    val text = when {
        keyNowReady && isLocal -> stringResource(R.string.asst_err_local_now_ready)
        keyNowReady -> stringResource(R.string.asst_err_key_now_ready)
        err == AiError.NotConfigured && isLocal -> {
            val rec = state.recommendedLocalModel
            if (state.localModelSupported && rec != null) {
                val base = stringResource(R.string.asst_err_local_not_configured)
                val hint = if (state.deviceRamGb > 0) {
                    stringResource(R.string.asst_local_recommended_ram, state.deviceRamGb, rec.title, rec.tier, rec.approximateSize)
                } else {
                    stringResource(R.string.asst_local_recommended_generic, rec.title, rec.tier, rec.approximateSize)
                }
                "$base $hint"
            } else {
                stringResource(R.string.asst_local_unsupported_body)
            }
        }
        err == AiError.NotConfigured -> stringResource(R.string.asst_err_not_configured)
        err != null -> err.message()
        else -> m.text
    }
    DarazaCard(
        Modifier.fillMaxWidth().testTag("error_card"),
        containerColor = if (keyNowReady) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.errorContainer,
        border = null,
    ) {
        val contentColor = if (keyNowReady) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onErrorContainer
        Text(text, style = MaterialTheme.typography.bodyLarge, color = contentColor)
        if (err != null && isLast && m.status == null) {
            Row(Modifier.padding(top = Spacing.xs), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                if (keyNowReady) {
                    OutlinedButton(onClick = { actions.onRetry(m.id) }, shape = RoundedCornerShape(50), modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget).testTag("retry")) { Text(stringResource(R.string.asst_retry)) }
                } else if (needsSettings && isLocal) {
                    if (state.localModelSupported) {
                        Button(onClick = nav.onOpenSettings, shape = RoundedCornerShape(50), modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_local_open_settings)) }
                        OutlinedButton(onClick = actions.onUseGemini, shape = RoundedCornerShape(50), modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_local_use_gemini)) }
                    } else {
                        Button(onClick = actions.onUseGemini, shape = RoundedCornerShape(50), modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_local_use_gemini)) }
                    }
                } else if (needsSettings) {
                    Button(onClick = { nav.onOpenAiSettings(ProviderId.GEMINI) }, shape = RoundedCornerShape(50), modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_open_settings)) }
                } else if (err.retryable || err is AiError.RateLimited || err == AiError.InvalidResponse || err == AiError.ModelUnavailable || err == AiError.QuotaExceeded) {
                    OutlinedButton(onClick = { actions.onRetry(m.id) }, shape = RoundedCornerShape(50), modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget).testTag("retry")) { Text(stringResource(R.string.asst_retry)) }
                }
                if (err == AiError.ModelUnavailable && !isLocal) TextButton(onClick = { nav.onOpenAiSettings(ProviderId.GEMINI) }, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_open_settings)) }
            }
        }
        if (err != null && err != AiError.NotConfigured && !keyNowReady) Text(stringResource(R.string.asst_manual_still_works), style = MaterialTheme.typography.bodySmall, color = contentColor, modifier = Modifier.padding(top = Spacing.xs))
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
    val pendingMsg = state.messages.lastOrNull { it.kind == MessageKind.PROPOSAL && it.status == ActionStatus.PENDING.name }
    val waitingHindi = state.phase == Phase.WAITING_CONFIRMATION && (pendingMsg?.hindi ?: state.respondInHindi)
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column {
            HorizontalDivider(color = DarazaTheme.colors.hairlineBorder)
            Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.screenHorizontal, vertical = Spacing.xs).semantics { liveRegion = LiveRegionMode.Polite }) {
                if (label != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    Text(msgText(waitingHindi, label, "आपकी पुष्टि की प्रतीक्षा"), style = MaterialTheme.typography.labelLarge, color = if (state.phase == Phase.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, modifier = Modifier.testTag("phase_label"))
                    if (state.phase == Phase.THINKING) TextButton(onClick = actions.onCancelThinking, contentPadding = PaddingValues(horizontal = Spacing.xs, vertical = 2.dp), modifier = Modifier.defaultMinSize(minHeight = 32.dp)) { Text(stringResource(R.string.action_cancel)) }
                    if (state.phase == Phase.SPEAKING) TextButton(onClick = actions.onStopSpeaking, contentPadding = PaddingValues(horizontal = Spacing.xs, vertical = 2.dp), modifier = Modifier.defaultMinSize(minHeight = 32.dp)) { Text(stringResource(R.string.asst_stop_listening)) }
                }
                state.voiceInfo?.let { info ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(voiceInfoText(info)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f).testTag("voice_info"))
                        TextButton(onClick = actions.onDismissInfo, contentPadding = PaddingValues(horizontal = Spacing.xs, vertical = 2.dp), modifier = Modifier.defaultMinSize(minHeight = 32.dp)) { Text(stringResource(R.string.asst_dismiss)) }
                    }
                }
                if (notice != null) {
                    Text(voiceErrorText(notice.error), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("voice_error"))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        if (notice.canRetry) OutlinedButton(onClick = actions.onRetryTranscription, shape = RoundedCornerShape(50), modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_retry_transcription)) }
                        if (notice.error is SpeechError.Network && notice.onDeviceAvailable && notice.provider != SpeechProvider.ANDROID_ON_DEVICE)
                            OutlinedButton(onClick = { actions.onTryEngine(RecognitionPreference.PREFER_ON_DEVICE) }, shape = RoundedCornerShape(50), modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_try_on_device)) }
                        if (notice.sarvamAvailable && notice.provider != SpeechProvider.SARVAM && notice.error !is SpeechError.NoMatch && notice.error !is SpeechError.SpeechTimeout)
                            OutlinedButton(onClick = { actions.onTryEngine(RecognitionPreference.SARVAM) }, shape = RoundedCornerShape(50), modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_try_sarvam)) }
                        TextButton(onClick = actions.onDismissNotice, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_type_instead)) }
                    }
                }
                if (note != null && note != SpeechNote.STOPPED) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(if (note == SpeechNote.NO_VOICE) R.string.asst_speech_no_voice else R.string.asst_speech_failed), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    TextButton(onClick = actions.onDismissSpeechNote, contentPadding = PaddingValues(horizontal = Spacing.xs, vertical = 2.dp), modifier = Modifier.defaultMinSize(minHeight = 32.dp)) { Text(stringResource(R.string.asst_dismiss)) }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SuggestedPrompts(onPrompt: (String) -> Unit) {
    val items = listOf(
        R.string.prompt_owed to R.drawable.ic_nav_analytics,
        R.string.prompt_new_loan to R.drawable.ic_coin_stack,
        R.string.prompt_not_repaid to R.drawable.ic_calendar,
        R.string.prompt_interest to R.drawable.ic_percent,
    )
    val description = stringResource(R.string.assistant_suggestions_cd)
    FlowRow(
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        items.forEach { (textRes, iconRes) ->
            val prompt = stringResource(textRes)
            SuggestionChip(
                onClick = { onPrompt(prompt) },
                icon = { Icon(painterResource(iconRes), contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary) },
                label = { Text(prompt) },
                shape = RoundedCornerShape(50),
                colors = SuggestionChipDefaults.suggestionChipColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, DarazaTheme.colors.hairlineBorder),
            )
        }
    }
}

@Composable
private fun InputArea(state: AssistantUiState, actions: AssistantActions) {
    val ext = DarazaTheme.colors
    Column {
        HorizontalDivider(color = ext.hairlineBorder)
        if (state.checkingTranscript && state.phase != Phase.LISTENING && state.phase != Phase.INITIALIZING && state.phase != Phase.PROCESSING_AUDIO) {
            Surface(color = ext.mintTile.copy(alpha = 0.35f)) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = Spacing.screenHorizontal, vertical = Spacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    Text(
                        stringResource(R.string.asst_check_heard),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f).testTag("check_heard"),
                    )
                    if (state.canEditHeard) {
                        TextButton(
                            onClick = actions.onUseHeard,
                            contentPadding = PaddingValues(horizontal = Spacing.xs, vertical = 2.dp),
                            modifier = Modifier.defaultMinSize(minHeight = 36.dp).testTag("use_heard"),
                        ) { Text(stringResource(R.string.asst_use_heard), maxLines = 1, softWrap = false) }
                    }
                    TextButton(
                        onClick = actions.onDismissHint,
                        contentPadding = PaddingValues(horizontal = Spacing.xs, vertical = 2.dp),
                        modifier = Modifier.defaultMinSize(minHeight = 36.dp),
                    ) { Text(stringResource(R.string.asst_dismiss), maxLines = 1, softWrap = false) }
                }
            }
            HorizontalDivider(color = ext.hairlineBorder)
        }
        when (state.phase) {
            Phase.INITIALIZING, Phase.LISTENING, Phase.PROCESSING_AUDIO -> ListeningBar(state, actions)
            else -> Column {
                QuickComposerBar(state, actions)
                TypingBar(state, actions)
            }
        }
    }
}

@Composable
private fun QuickComposerBar(state: AssistantUiState, actions: AssistantActions) {
    val prevText = state.lastUserMessage?.trim()?.takeIf { it.isNotEmpty() }
    if (!state.showSpeechLanguageToggle && prevText == null) return
    val ext = DarazaTheme.colors
    val clipboard = LocalClipboardManager.current
    val compactLabelStyle = MaterialTheme.typography.labelLarge.copy(
        platformStyle = PlatformTextStyle(includeFontPadding = false),
    )
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.sm)
            .padding(top = Spacing.xs, bottom = Spacing.xxs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        if (state.showSpeechLanguageToggle) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                Text(
                    stringResource(R.string.asst_voice_lang_label),
                    style = MaterialTheme.typography.labelMedium.copy(
                        platformStyle = PlatformTextStyle(includeFontPadding = false),
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, ext.hairlineBorder),
                    modifier = Modifier.height(36.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxHeight()
                            .padding(3.dp)
                            .selectableGroup(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        SpeechScriptSegment(
                            label = stringResource(R.string.asst_voice_lang_en),
                            cd = stringResource(R.string.asst_voice_lang_en_cd),
                            selected = state.activeSpeechScriptTag == "en-IN",
                            enabled = !state.isBusy,
                            textStyle = compactLabelStyle,
                            tag = "voice_script_en",
                            onClick = { actions.onSelectSpeechScript("en-IN") },
                        )
                        SpeechScriptSegment(
                            label = stringResource(R.string.asst_voice_lang_hi),
                            cd = stringResource(R.string.asst_voice_lang_hi_cd),
                            selected = state.activeSpeechScriptTag == "hi-IN",
                            enabled = !state.isBusy,
                            textStyle = compactLabelStyle,
                            tag = "voice_script_hi",
                            onClick = { actions.onSelectSpeechScript("hi-IN") },
                        )
                    }
                }
            }
        }
        Spacer(Modifier.weight(1f))
        if (prevText != null) {
            val cd = stringResource(R.string.asst_copy_previous_cd)
            Surface(
                onClick = {
                    clipboard.setText(AnnotatedString(prevText))
                    actions.onCopyPrevious()
                },
                enabled = !state.isBusy,
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, ext.hairlineBorder),
                modifier = Modifier
                    .height(36.dp)
                    .semantics { contentDescription = cd }
                    .testTag("copy_previous_button"),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxHeight()
                        .padding(horizontal = Spacing.sm),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_copy),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            stringResource(R.string.asst_copy_previous),
                            style = compactLabelStyle,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SpeechScriptSegment(
    label: String,
    cd: String,
    selected: Boolean,
    enabled: Boolean,
    textStyle: TextStyle,
    tag: String,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
        modifier = Modifier
            .fillMaxHeight()
            .defaultMinSize(minWidth = 48.dp)
            .clip(RoundedCornerShape(50))
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = cd }
            .testTag(tag),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxHeight()
                .padding(horizontal = Spacing.sm),
        ) {
            Text(
                text = label,
                style = textStyle,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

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
                state.voiceProvider?.let { p ->
                    val base = stringResource(providerLabel(p))
                    val label = if (state.showSpeechLanguageToggle && p != SpeechProvider.SARVAM) {
                        val langLabel = stringResource(if (state.activeSpeechScriptTag == "hi-IN") R.string.asst_voice_lang_hi else R.string.asst_voice_lang_en)
                        "$base · $langLabel"
                    } else {
                        base
                    }
                    Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("voice_provider"))
                }
                state.detectedLanguage?.let { Text(stringResource(R.string.asst_detected_language, it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            TextButton(onClick = actions.onCancelRecording, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget).testTag("cancel_recording")) { Text(stringResource(R.string.action_cancel)) }
            if (listening) Button(onClick = actions.onMic, shape = RoundedCornerShape(50), modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget).testTag("stop_recording")) { Text(stringResource(R.string.asst_stop)) }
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
    val ext = DarazaTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Spacing.sm, vertical = Spacing.xs).padding(bottom = Spacing.xxs),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        if (state.voiceInputEnabled) {
            OutlinedIconButton(
                onClick = actions.onMic,
                enabled = !state.isBusy,
                border = BorderStroke(1.dp, ext.hairlineBorder),
                modifier = Modifier.padding(bottom = 4.dp).size(Size.minTouchTarget).testTag("mic_button"),
            ) {
                Icon(
                    painterResource(R.drawable.ic_mic),
                    contentDescription = stringResource(R.string.asst_mic_cd),
                    tint = if (state.isBusy) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                )
            }
        }
        OutlinedTextField(
            value = state.input,
            onValueChange = actions.onInputChange,
            modifier = Modifier.weight(1f).testTag("assistant_input"),
            placeholder = { Text(stringResource(R.string.assistant_input_placeholder)) },
            maxLines = 4,
            shape = RoundedCornerShape(24.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surface,
                unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                unfocusedBorderColor = ext.hairlineBorder,
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { if (state.canSend) actions.onSend() }),
        )
        FilledIconButton(
            onClick = actions.onSend,
            enabled = state.canSend,
            modifier = Modifier.padding(bottom = 4.dp).size(Size.minTouchTarget).testTag("send_button"),
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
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
            Button(onClick = onNew, shape = RoundedCornerShape(50), modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.asst_new_conversation)) }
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
