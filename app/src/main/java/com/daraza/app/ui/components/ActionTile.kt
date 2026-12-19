package com.daraza.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.ui.theme.DarazaTheme

/**
 * Compact touch-friendly shortcut tile matching the mockup Quick Actions grid:
 * soft tinted icon pill centered above the action label.
 */
@Composable
fun ActionTile(
    icon: Painter,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconBackground: Color = DarazaTheme.colors.mintTile,
    iconTint: Color = DarazaTheme.colors.onMintTile,
    highlighted: Boolean = false,
) {
    val pillBg = if (highlighted) MaterialTheme.colorScheme.primary else iconBackground
    val pillTint = if (highlighted) MaterialTheme.colorScheme.onPrimary else iconTint
    DarazaCard(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = 92.dp),
        contentPadding = Spacing.sm,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(pillBg, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = icon,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = pillTint,
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = Spacing.xxs),
            )
        }
    }
}
