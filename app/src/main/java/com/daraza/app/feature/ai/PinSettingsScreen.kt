package com.daraza.app.feature.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.daraza.app.R
import com.daraza.app.ai.security.PinManager
import com.daraza.app.ai.security.PinSetResult
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.common.LocalSnackbar
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.ScreenTopBar
import kotlinx.coroutines.launch

/** Set, change or remove the optional Daraza PIN that can stand in for the fingerprint when revealing an API key. */
@Composable
fun PinSettingsRoute(onBack: () -> Unit) {
    val ai = LocalAppContainer.current.ai
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    var isSet by remember { mutableStateOf<Boolean?>(null) }
    var current by remember { mutableStateOf("") }
    var next by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { isSet = ai.pin.isSet() }

    val savedMsg = stringResource(R.string.ai_pin_saved)
    val removedMsg = stringResource(R.string.ai_pin_removed)
    fun digits(s: String) = s.filter(Char::isDigit).take(8)

    Column(Modifier.fillMaxSize()) {
        ScreenTopBar(stringResource(R.string.ai_pin_screen_title), onBack)
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            item { Text(stringResource(R.string.ai_pin_explain), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            item {
                DarazaCard(Modifier.fillMaxWidth()) {
                    val set = isSet ?: return@DarazaCard
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        if (set) PinField(current, { current = digits(it) }, stringResource(R.string.ai_pin_current))
                        PinField(next, { next = digits(it) }, stringResource(if (set) R.string.ai_pin_new else R.string.ai_pin_choose))
                        PinField(again, { again = digits(it) }, stringResource(R.string.ai_pin_repeat))
                        error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                        Button(
                            onClick = {
                                error = null
                                when {
                                    !PinManager.isValidFormat(next) -> error = R.string.ai_pin_format
                                    next != again -> error = R.string.ai_pin_mismatch
                                    else -> scope.launch {
                                        busy = true
                                        when (ai.pin.set(next, if (set) current else null)) {
                                            PinSetResult.Done -> { snackbar(savedMsg); onBack() }
                                            PinSetResult.InvalidFormat -> error = R.string.ai_pin_format
                                            PinSetResult.WrongCurrentPin -> error = R.string.ai_pin_current_wrong
                                            is PinSetResult.LockedOut -> error = R.string.ai_pin_locked_generic
                                        }
                                        busy = false
                                    }
                                }
                            },
                            enabled = !busy && next.isNotEmpty() && (!set || current.isNotEmpty()),
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = Size.minTouchTarget),
                        ) { Text(stringResource(if (set) R.string.ai_pin_change else R.string.ai_pin_set)) }
                        if (set) OutlinedButton(
                            onClick = {
                                error = null
                                scope.launch {
                                    busy = true
                                    when (ai.pin.remove(current)) {
                                        PinSetResult.Done -> { snackbar(removedMsg); onBack() }
                                        PinSetResult.WrongCurrentPin -> error = R.string.ai_pin_current_wrong
                                        is PinSetResult.LockedOut -> error = R.string.ai_pin_locked_generic
                                        else -> Unit
                                    }
                                    busy = false
                                }
                            },
                            enabled = !busy && current.isNotEmpty(),
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = Size.minTouchTarget),
                        ) { Text(stringResource(R.string.ai_pin_remove), color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PinField(value: String, onChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
    )
}
