package com.daraza.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.daraza.app.R
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.feature.common.labelRes

/** Header for sub-screens: a large back button and a title. (The bottom bar is hidden on these screens.) */
@Composable
fun ScreenTopBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = Spacing.xs, end = Spacing.xs, top = Spacing.xs, bottom = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(Size.minTouchTarget)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier
                .weight(1f)
                .padding(start = Spacing.xs)
                .semantics { heading() },
            maxLines = 2,
        )
        actions()
    }
}

@Composable
fun LoadingView(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
    }
}

/** A calm, plain-language error with an optional retry. */
@Composable
fun MessageView(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(Spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.CenterVertically),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(message, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        action?.invoke()
    }
}

/** Status as words AND colour (never colour alone), styled as a soft pill matching the mockups. */
@Composable
fun StatusChip(status: LoanStatus, modifier: Modifier = Modifier) {
    val ext = com.daraza.app.ui.theme.DarazaTheme.colors
    val (container, content) = when (status) {
        LoanStatus.ACTIVE -> ext.mintTile to ext.onMintTile
        LoanStatus.MATURED -> ext.amberTile to ext.onAmberTile
        LoanStatus.OVERDUE -> ext.roseTile to ext.onRoseTile
        LoanStatus.SETTLED -> ext.tealTile to ext.onTealTile
        LoanStatus.DRAFT, LoanStatus.CANCELLED -> ext.neutralTile to ext.onNeutralTile
    }
    StatusBadgePill(
        text = stringResource(status.labelRes()),
        containerColor = container,
        contentColor = content,
        modifier = modifier,
    )
}

/** A row of single-select chips (filters, sort, payment method). */
@Composable
fun <T> ChipRow(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelected: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        options.forEach { option ->
            FilterChip(
                selected = option == selected,
                onClick = { onSelected(option) },
                label = { Text(label(option)) },
                modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget),
            )
        }
    }
}

/** One radio choice with a title and a plain-language description. The whole row is the touch target. */
@Composable
fun <T> ChoiceRow(
    option: T,
    title: String,
    description: String?,
    selected: T,
    modifier: Modifier = Modifier,
    onSelected: (T) -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = Size.minTouchTarget)
            .selectable(selected = option == selected, onClick = { onSelected(option) }, role = Role.RadioButton)
            .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        RadioButton(selected = option == selected, onClick = null)
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            if (description != null) {
                Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Groups [ChoiceRow]s so screen readers announce them as one radio group. */
@Composable
fun ChoiceGroup(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier = modifier.selectableGroup()) { content() }
}

/** A gentle explanation card ("what does this setting mean?") for non-technical users. */
@Composable
fun HintCard(text: String, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(0.dp, Color.Transparent),
        modifier = modifier.fillMaxWidth(),
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(Spacing.md))
    }
}

/** "Step 2 of 6" with a rounded capsule progress bar. */
@Composable
fun StepHeader(step: Int, total: Int, title: String, modifier: Modifier = Modifier) {
    val ext = com.daraza.app.ui.theme.DarazaTheme.colors
    Column(modifier = modifier.fillMaxWidth().padding(bottom = Spacing.xs), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        StatusBadgePill(
            text = stringResource(R.string.step_of, step, total),
            containerColor = ext.mintTile,
            contentColor = ext.onMintTile,
        )
        LinearProgressIndicator(
            progress = { step.toFloat() / total },
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.primary,
            trackColor = ext.mintTile,
        )
        Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
    }
}
