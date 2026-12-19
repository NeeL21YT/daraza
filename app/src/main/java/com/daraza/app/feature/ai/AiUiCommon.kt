package com.daraza.app.feature.ai

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.fragment.app.FragmentActivity
import com.daraza.app.R
import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.ProviderStatus
import com.daraza.app.ai.security.KeyProblem
import com.daraza.app.core.designsystem.Spacing

fun Context.findFragmentActivity(): FragmentActivity? {
    var c: Context? = this
    while (c is ContextWrapper) { if (c is FragmentActivity) return c; c = c.baseContext }
    return null
}

@Composable
fun ProviderStatus.label(): String = stringResource(
    when (this) {
        ProviderStatus.NOT_CONFIGURED -> R.string.ai_status_not_configured
        ProviderStatus.CONFIGURED -> R.string.ai_status_configured
        ProviderStatus.CONNECTED -> R.string.ai_status_connected
        ProviderStatus.CONNECTION_FAILED -> R.string.ai_status_failed
        ProviderStatus.INVALID_KEY -> R.string.ai_status_invalid_key
        ProviderStatus.TEMPORARILY_UNAVAILABLE -> R.string.ai_status_unavailable
        ProviderStatus.KEY_UNRECOVERABLE -> R.string.ai_status_unrecoverable
    },
)

/** A status as a coloured dot AND words: colour is never the only signal. */
@Composable
fun ProviderStatusBadge(status: ProviderStatus, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val dot = when (status) {
        ProviderStatus.CONNECTED -> scheme.primary
        ProviderStatus.CONFIGURED -> scheme.tertiary
        ProviderStatus.NOT_CONFIGURED -> scheme.outline
        else -> scheme.error
    }
    Row(modifier, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Box(Modifier.size(10.dp).background(dot, CircleShape))
        Text(status.label(), style = MaterialTheme.typography.labelLarge, color = scheme.onSurface)
    }
}

/** Kind, specific wording for each failure. Nothing here includes keys or the user's words. */
@Composable
fun AiError.message(): String = when (this) {
    AiError.NotConfigured -> stringResource(R.string.ai_err_not_configured)
    AiError.InvalidApiKey -> stringResource(R.string.ai_err_invalid_key)
    AiError.KeyUnrecoverable -> stringResource(R.string.ai_err_key_unrecoverable)
    AiError.QuotaExceeded -> stringResource(R.string.ai_err_quota)
    is AiError.RateLimited -> if (retryAfterSeconds != null) pluralStringResource(R.plurals.ai_err_rate_limited_seconds, retryAfterSeconds.toInt().coerceIn(1, 120), retryAfterSeconds.toInt().coerceIn(1, 120)) else stringResource(R.string.ai_err_rate_limited)
    AiError.ModelUnavailable -> stringResource(R.string.ai_err_model)
    AiError.Network -> stringResource(R.string.ai_err_network)
    AiError.Timeout -> stringResource(R.string.ai_err_timeout)
    is AiError.Server -> stringResource(R.string.ai_err_server)
    AiError.InvalidResponse -> stringResource(R.string.ai_err_invalid_response)
    AiError.ContentBlocked -> stringResource(R.string.ai_err_blocked)
    is AiError.UnsupportedRequest -> stringResource(R.string.ai_err_unsupported_request)
    AiError.UnsupportedLanguage -> stringResource(R.string.ai_err_language)
    AiError.UnsupportedAudio -> stringResource(R.string.ai_err_audio_format)
    AiError.AudioTooLong -> stringResource(R.string.ai_err_audio_long)
    AiError.EmptyAudio -> stringResource(R.string.ai_err_audio_empty)
    AiError.Cancelled -> stringResource(R.string.ai_err_cancelled)
}

@Composable
fun KeyProblem.message(): String = stringResource(
    when (this) {
        KeyProblem.EMPTY -> R.string.ai_key_empty
        KeyProblem.TOO_SHORT -> R.string.ai_key_short
        KeyProblem.TOO_LONG -> R.string.ai_key_long
        KeyProblem.INVALID_CHARACTERS -> R.string.ai_key_chars
    },
)

/** Asks for the Daraza PIN. Digits only, masked. Shows attempts left or how long the lock lasts. */
@Composable
fun PinEntryDialog(
    title: String,
    message: String,
    attemptsLeft: Int?,
    lockedSeconds: Long?,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit,
    confirmLabel: String = stringResource(R.string.ai_pin_unlock),
    extra: String? = null,
) {
    var pin by remember { mutableStateOf("") }
    val locked = lockedSeconds != null && lockedSeconds > 0
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(message, style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = pin,
                    onValueChange = { pin = it.filter(Char::isDigit).take(8) },
                    label = { Text(stringResource(R.string.ai_pin_label)) },
                    singleLine = true,
                    enabled = !locked,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (locked) Text(pluralStringResource(R.plurals.ai_pin_locked, lockedSeconds!!.toInt(), lockedSeconds.toInt()), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                else if (attemptsLeft != null) Text(pluralStringResource(R.plurals.ai_pin_wrong, attemptsLeft, attemptsLeft), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                if (extra != null) Text(extra, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { onSubmit(pin); pin = "" }, enabled = !locked && pin.length >= 4) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** A key shown in a monospace line; screen readers hear a description instead of a string of dots or a secret. */
@Composable
fun KeyLine(text: String, spokenDescription: String, modifier: Modifier = Modifier) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.medium, modifier = modifier.fillMaxWidth()) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
            modifier = Modifier.padding(Spacing.sm).semantics { contentDescription = spokenDescription },
        )
    }
}
