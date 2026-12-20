package com.daraza.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daraza.app.R
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.ui.theme.DarazaTheme

/** Tone presets for pastel KPI and stat tiles across Dashboard, Analytics, and Ledger. */
enum class TileTone {
    SURFACE,
    MINT,
    TEAL,
    AMBER,
    ROSE,
}

@Composable
fun TileTone.colors(): Pair<Color, Color> {
    val ext = DarazaTheme.colors
    return when (this) {
        TileTone.SURFACE -> MaterialTheme.colorScheme.surface to MaterialTheme.colorScheme.onSurface
        TileTone.MINT -> ext.mintTile to ext.onMintTile
        TileTone.TEAL -> ext.tealTile to ext.onTealTile
        TileTone.AMBER -> ext.amberTile to ext.onAmberTile
        TileTone.ROSE -> ext.roseTile to ext.onRoseTile
    }
}

/**
 * Pastel-tinted fintech KPI tile matching the Daraza mockups: quiet label, crisp optional icon badge,
 * bold tabular value, and optional subtitle/trend note.
 */
@Composable
fun PastelStatTile(
    label: String,
    modifier: Modifier = Modifier,
    tone: TileTone = TileTone.MINT,
    icon: Painter? = null,
    caption: String? = null,
    onClick: (() -> Unit)? = null,
    value: @Composable () -> Unit,
) {
    val (bg, accent) = tone.colors()
    val border = if (tone == TileTone.SURFACE) BorderStroke(1.dp, DarazaTheme.colors.hairlineBorder) else null
    DarazaCard(
        modifier = modifier,
        onClick = onClick,
        containerColor = bg,
        border = border,
        contentPadding = Spacing.sm,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            if (icon != null) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.78f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = icon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            value()
            if (caption != null) {
                Text(
                    text = caption,
                    style = MaterialTheme.typography.labelSmall,
                    color = accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Capsule segmented control matching the mockups (`Overview / Transactions / Borrowers`,
 * `All / Loans / Repayments`, `Partial / Full Settlement`).
 */
@Composable
fun <T> PillSegmentedTabs(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelected: (T) -> Unit,
    modifier: Modifier = Modifier,
    scrollable: Boolean = false,
) {
    val ext = DarazaTheme.colors
    val compactHorizontalPadding = when {
        scrollable -> Spacing.sm
        options.size >= 4 -> Spacing.xxs
        options.size == 3 -> Spacing.xs
        else -> Spacing.sm
    }
    val labelStyle = when {
        scrollable -> MaterialTheme.typography.labelLarge
        options.size >= 4 -> MaterialTheme.typography.labelMedium.copy(fontSize = 12.5.sp, lineHeight = 16.sp, letterSpacing = 0.sp)
        options.size == 3 -> MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp, lineHeight = 18.sp, letterSpacing = 0.sp)
        else -> MaterialTheme.typography.labelLarge
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(50),
        color = ext.segmentedTrack,
        border = BorderStroke(1.dp, ext.hairlineBorder),
    ) {
        val rowModifier = if (scrollable) {
            Modifier.horizontalScroll(rememberScrollState()).height(IntrinsicSize.Min).padding(Spacing.xxs)
        } else {
            Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(Spacing.xxs)
        }
        Row(
            modifier = rowModifier,
            horizontalArrangement = Arrangement.spacedBy(Spacing.xxs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEach { option ->
                val isSelected = option == selected
                val bg = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent
                val fg = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                Box(
                    modifier = (if (scrollable) Modifier else Modifier.weight(1f))
                        .fillMaxHeight()
                        .defaultMinSize(minHeight = 40.dp)
                        .clip(RoundedCornerShape(50))
                        .background(bg)
                        .clickable(role = Role.Tab) { onSelected(option) }
                        .padding(horizontal = compactHorizontalPadding, vertical = Spacing.xs),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label(option),
                        style = labelStyle,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = fg,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** Soft circular icon container used inside activity rows, borrower quick actions, and lists. */
@Composable
fun TintedCircleIcon(
    icon: Painter,
    modifier: Modifier = Modifier,
    containerColor: Color = DarazaTheme.colors.mintTile,
    contentColor: Color = DarazaTheme.colors.onMintTile,
    size: Dp = 42.dp,
    iconSize: Dp = 20.dp,
) {
    Box(
        modifier = modifier
            .size(size)
            .background(containerColor, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(iconSize),
        )
    }
}

/** Pastel avatar circle displaying the borrower's first initial. */
@Composable
fun InitialAvatar(
    name: String,
    modifier: Modifier = Modifier,
    size: Dp = 46.dp,
) {
    val ext = DarazaTheme.colors
    val palette = listOf(
        ext.mintTile to ext.onMintTile,
        ext.tealTile to ext.onTealTile,
        ext.amberTile to ext.onAmberTile,
    )
    val index = ((name.trim().firstOrNull()?.code ?: 0).mod(palette.size))
    val (bg, fg) = palette[index]
    val initial = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    Box(
        modifier = modifier
            .size(size)
            .background(bg, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initial,
            style = if (size >= 56.dp) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = fg,
        )
    }
}

/** Soft pill badge with crisp contrasting label (`Active`, `Overdue`, `Closed`). */
@Composable
fun StatusBadgePill(
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(50),
        modifier = modifier.semantics(mergeDescendants = true) {},
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xxs),
        )
    }
}

/** Branded top header with the Daraza cabinet logo, title, and optional trailing icon buttons. */
@Composable
fun DarazaBrandHeader(
    title: String = stringResource(R.string.app_name),
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Image(
            painter = painterResource(R.drawable.daraza_dashboard_logo),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(40.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.semantics { heading() },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            content = actions,
        )
    }
}

/** Circular icon action button matching the top bar utility buttons in the mockups. */
@Composable
fun HeaderCircleButton(
    icon: Painter,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    badgeDot: Boolean = false,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.size(42.dp),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, DarazaTheme.colors.hairlineBorder),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                painter = icon,
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(20.dp),
            )
            if (badgeDot) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 8.dp, end = 9.dp)
                        .size(7.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                )
            }
        }
    }
}

/** Gradient emerald hero card with soft rounded corners for primary portfolio totals. */
@Composable
fun EmeraldHeroCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val ext = DarazaTheme.colors
    val brush = Brush.linearGradient(colors = listOf(ext.heroStart, ext.heroEnd))
    val baseMod = modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(22.dp))
        .background(brush)
        .let { if (onClick != null) it.clickable(onClick = onClick) else it }
    Box(modifier = baseMod) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Spacing.md),
            content = content,
        )
    }
}

/** Mint-tinted preview panel shared by Loan Creation and Repayment Allocation screens. */
@Composable
fun SummaryPreviewBox(
    title: String,
    badgeText: String? = null,
    modifier: Modifier = Modifier,
    icon: Painter = painterResource(R.drawable.ic_receipt),
    content: @Composable ColumnScope.() -> Unit,
) {
    val ext = DarazaTheme.colors
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = ext.mintTile,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
    ) {
        Column(modifier = Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                Icon(
                    painter = icon,
                    contentDescription = null,
                    tint = ext.onMintTile,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = ext.onMintTile,
                    modifier = Modifier.weight(1f),
                )
                if (badgeText != null) {
                    StatusBadgePill(
                        text = badgeText,
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = ext.onMintTile,
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
            content()
        }
    }
}

/** Lets the user choose between sharing a formatted Daraza PNG card or a plain-text message. */
@Composable
fun ShareFormatDialog(
    onShareImage: () -> Unit,
    onShareText: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = DarazaTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.share_choose_title), fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                DarazaCard(
                    onClick = { onDismiss(); onShareImage() },
                    containerColor = ext.mintTile,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                    contentPadding = Spacing.sm,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        TintedCircleIcon(
                            icon = painterResource(R.drawable.ic_receipt),
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            size = 40.dp,
                            iconSize = 18.dp,
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(stringResource(R.string.share_option_image_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = ext.onMintTile)
                            Text(stringResource(R.string.share_option_image_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = ext.onMintTile)
                    }
                }
                DarazaCard(
                    onClick = { onDismiss(); onShareText() },
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentPadding = Spacing.sm,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        TintedCircleIcon(
                            icon = painterResource(R.drawable.ic_comment_sms),
                            containerColor = ext.tealTile,
                            contentColor = ext.onTealTile,
                            size = 40.dp,
                            iconSize = 18.dp,
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(stringResource(R.string.share_option_text_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(stringResource(R.string.share_option_text_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

