package com.daraza.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import com.daraza.app.core.designsystem.Spacing

/** A labelled figure. The label is small and quiet; the [value] carries the visual weight. */
@Composable
fun StatTile(
    label: String,
    modifier: Modifier = Modifier,
    tone: TileTone = TileTone.SURFACE,
    icon: Painter? = null,
    caption: String? = null,
    value: @Composable () -> Unit,
) {
    PastelStatTile(
        label = label,
        modifier = modifier,
        tone = tone,
        icon = icon,
        caption = caption,
        value = value,
    )
}
