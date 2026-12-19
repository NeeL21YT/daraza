package com.daraza.app.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import com.daraza.app.domain.model.Money
import com.daraza.app.ui.theme.AmountTextStyle
import com.daraza.app.util.formatInr

/** Displays [money] in INR with the app's amount typography. */
@Composable
fun AmountText(
    money: Money,
    modifier: Modifier = Modifier,
    style: TextStyle = AmountTextStyle.Standard,
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
    Text(text = money.formatInr(), modifier = modifier, style = style, color = color)
}
