package com.daraza.app.ui.components

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/** A message for a form field: either a bundled string or text that came from the domain layer. */
sealed interface FieldMessage {
    data class Res(@StringRes val id: Int) : FieldMessage
    data class Text(val value: String) : FieldMessage
}

@Composable
fun FieldMessage?.asString(): String? = when (this) {
    null -> null
    is FieldMessage.Res -> stringResource(id)
    is FieldMessage.Text -> value
}
