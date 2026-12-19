package com.daraza.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.daraza.app.R
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.model.Money
import com.daraza.app.ui.theme.AmountTextStyle
import com.daraza.app.util.AmountInput
import com.daraza.app.util.DateFormatter
import com.daraza.app.util.formatInr
import java.time.LocalDate

/** Standard text input: generous height, label above the value, an error line that reads clearly and is announced. */
@Composable
fun DarazaTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    error: String? = null,
    supportingText: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    singleLine: Boolean = true,
    minLines: Int = 1,
    enabled: Boolean = true,
    prefix: String? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = Size.minTouchTarget),
        label = { Text(label) },
        isError = error != null,
        enabled = enabled,
        singleLine = singleLine,
        minLines = minLines,
        prefix = prefix?.let { { Text(it) } },
        supportingText = (error ?: supportingText)?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        shape = MaterialTheme.shapes.large,
    )
}

/**
 * Large rupee field with a numeric keypad. Typing is sanitised on every keystroke (digits, one dot, two decimals) and a
 * formatted preview in Indian grouping ("₹12,34,567.89") is shown underneath so a mistyped zero is obvious.
 */
@Composable
fun AmountField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    error: String? = null,
    enabled: Boolean = true,
    showPreview: Boolean = true,
) {
    val parsed = AmountInput.parse(value)
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        OutlinedTextField(
            value = value,
            onValueChange = { onValueChange(AmountInput.sanitize(it)) },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 72.dp),
            label = { Text(label) },
            prefix = { Text(com.daraza.app.util.CurrencyFormatter.RUPEE_SYMBOL, style = AmountTextStyle.Standard) },
            textStyle = AmountTextStyle.Hero.copy(fontSize = MaterialTheme.typography.headlineMedium.fontSize),
            isError = error != null,
            enabled = enabled,
            singleLine = true,
            supportingText = error?.let { { Text(it) } },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            shape = MaterialTheme.shapes.large,
        )
        if (showPreview && parsed != null && error == null) {
            Text(
                text = parsed.formatInr(),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { contentDescription = parsed.formatInr() },
            )
        }
    }
}

/** A read-only field that opens the Material date picker. [minDate]/[maxDate] grey out dates that cannot be chosen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateField(
    date: LocalDate?,
    onDateChange: (LocalDate) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    error: String? = null,
    supportingText: String? = null,
    minDate: LocalDate? = null,
    maxDate: LocalDate? = null,
    enabled: Boolean = true,
) {
    var open by remember { mutableStateOf(false) }
    val text = date?.let(DateFormatter::format).orEmpty()
    val openLabel = stringResource(R.string.date_field_open, label, text.ifEmpty { stringResource(R.string.date_field_none) })
    Box(modifier = modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = text,
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = Size.minTouchTarget),
            label = { Text(label) },
            trailingIcon = { Icon(Icons.Filled.DateRange, contentDescription = null) },
            isError = error != null,
            supportingText = (error ?: supportingText)?.let { { Text(it) } },
            shape = MaterialTheme.shapes.large,
        )
        if (enabled) {
            // The text field swallows taps; this transparent layer makes the whole field open the picker.
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .semantics { role = Role.Button; contentDescription = openLabel }
                    .clickable { open = true },
            )
        }
    }
    if (open) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = DateFormatter.toPickerMillis(date ?: LocalDate.now()),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                    val d = DateFormatter.fromPickerMillis(utcTimeMillis)
                    return (minDate == null || !d.isBefore(minDate)) && (maxDate == null || !d.isAfter(maxDate))
                }
            },
        )
        DatePickerDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { onDateChange(DateFormatter.fromPickerMillis(it)) }
                    open = false
                }) { Text(stringResource(R.string.action_ok)) }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.action_cancel)) } },
        ) { DatePicker(state = state) }
    }
}
