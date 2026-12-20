package com.daraza.app.feature.notifications

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.common.LocalSnackbar
import com.daraza.app.core.common.NotificationDispatchResult
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.model.NotificationPreferences
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.PillSegmentedTabs
import com.daraza.app.ui.components.ScreenTopBar
import com.daraza.app.ui.components.SectionHeader
import com.daraza.app.ui.components.TintedCircleIcon
import com.daraza.app.ui.theme.DarazaTheme
import kotlinx.coroutines.launch

@Composable
fun NotificationSettingsRoute(
    onBack: () -> Unit,
    onOpenReminders: () -> Unit,
) {
    val container = LocalAppContainer.current
    val snackbar = LocalSnackbar.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs by container.settingsRepository.notificationPreferences.collectAsStateWithLifecycle(NotificationPreferences())
    var hasPermission by remember { mutableStateOf(container.reminderNotifier.hasPermission()) }

    LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        hasPermission = container.reminderNotifier.hasPermission()
    }

    fun updatePrefs(transform: (NotificationPreferences) -> NotificationPreferences) {
        val next = transform(prefs)
        scope.launch {
            container.settingsRepository.setNotificationPreferences(next)
            container.reminderNotifier.syncSchedule(next)
        }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasPermission = container.reminderNotifier.hasPermission()
        container.reminderNotifier.syncSchedule(prefs)
    }

    val msgPostedFmt = stringResource(R.string.notif_test_posted)
    val msgPostedSample = stringResource(R.string.notif_test_posted_sample)
    val msgDenied = stringResource(R.string.notif_test_denied)
    val msgDisabled = stringResource(R.string.notif_test_disabled)

    NotificationSettingsScreen(
        prefs = prefs,
        hasPermission = hasPermission,
        onBack = onBack,
        onOpenReminders = onOpenReminders,
        onToggleMaster = { checked ->
            updatePrefs { it.copy(enabled = checked) }
            if (checked && !hasPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                permLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        },
        onToggleCollectDay = { checked -> updatePrefs { it.copy(collectDayEnabled = checked) } },
        onToggleOverdue = { checked -> updatePrefs { it.copy(overdueEnabled = checked) } },
        onSelectLeadDays = { days -> updatePrefs { it.copy(dueSoonDays = days) } },
        onSelectHour = { hour -> updatePrefs { it.copy(reminderHour = hour) } },
        onRequestPermission = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                permLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        },
        onOpenSystemSettings = {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
            runCatching { context.startActivity(intent) }
        },
        onSendTest = {
            scope.launch {
                val msg = when (val res = container.reminderNotifier.checkAndNotify(force = true, sendSampleIfEmpty = true)) {
                    is NotificationDispatchResult.Posted -> if (res.isSample) msgPostedSample else String.format(msgPostedFmt, res.count)
                    NotificationDispatchResult.PermissionDenied -> msgDenied
                    NotificationDispatchResult.Disabled -> msgDisabled
                    NotificationDispatchResult.NoDueReminders -> msgPostedSample
                    NotificationDispatchResult.AlreadySentToday -> msgPostedSample
                }
                snackbar(msg)
            }
        },
    )
}

@Composable
fun NotificationSettingsScreen(
    prefs: NotificationPreferences,
    hasPermission: Boolean,
    onBack: () -> Unit,
    onOpenReminders: () -> Unit,
    onToggleMaster: (Boolean) -> Unit,
    onToggleCollectDay: (Boolean) -> Unit,
    onToggleOverdue: (Boolean) -> Unit,
    onSelectLeadDays: (Int) -> Unit,
    onSelectHour: (Int) -> Unit,
    onRequestPermission: () -> Unit,
    onOpenSystemSettings: () -> Unit,
    onSendTest: () -> Unit,
) {
    val ext = DarazaTheme.colors

    Column(modifier = Modifier.fillMaxSize()) {
        ScreenTopBar(title = stringResource(R.string.settings_notifications_title), onBack = onBack)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            if (!hasPermission) {
                item(key = "perm") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        color = ext.amberTile,
                        border = BorderStroke(1.dp, ext.onAmberTile.copy(alpha = 0.18f)),
                    ) {
                        Column(modifier = Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                            Text(stringResource(R.string.notif_perm_missing_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = ext.onAmberTile)
                            Text(stringResource(R.string.notif_perm_missing_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    Button(onClick = onRequestPermission, shape = RoundedCornerShape(50)) {
                                        Text(stringResource(R.string.notif_perm_allow))
                                    }
                                }
                                OutlinedButton(onClick = onOpenSystemSettings, shape = RoundedCornerShape(50)) {
                                    Text(stringResource(R.string.notif_perm_open_settings))
                                }
                            }
                        }
                    }
                }
            }

            item(key = "triggers") {
                Column {
                    SectionHeader(stringResource(R.string.notif_section_triggers))
                    DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.xs) {
                        ToggleRow(
                            title = stringResource(R.string.notif_master_title),
                            subtitle = stringResource(R.string.notif_master_body),
                            checked = prefs.enabled,
                            onCheckedChange = onToggleMaster,
                        )
                        HorizontalDivider(color = ext.hairlineBorder)
                        ToggleRow(
                            title = stringResource(R.string.notif_collect_title),
                            subtitle = stringResource(R.string.notif_collect_body),
                            checked = prefs.collectDayEnabled,
                            enabled = prefs.enabled,
                            onCheckedChange = onToggleCollectDay,
                        )
                        HorizontalDivider(color = ext.hairlineBorder)
                        ToggleRow(
                            title = stringResource(R.string.notif_overdue_title),
                            subtitle = stringResource(R.string.notif_overdue_body),
                            checked = prefs.overdueEnabled,
                            enabled = prefs.enabled,
                            onCheckedChange = onToggleOverdue,
                        )
                    }
                }
            }

            item(key = "timing") {
                Column {
                    SectionHeader(stringResource(R.string.notif_section_timing))
                    DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.sm) {
                        Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                            Text(stringResource(R.string.notif_lead_label), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                            PillSegmentedTabs(
                                options = NotificationPreferences.DUE_SOON_OPTIONS,
                                selected = prefs.dueSoonDays,
                                label = { d -> stringResource(leadDaysLabelRes(d)) },
                                onSelected = onSelectLeadDays,
                            )
                            HorizontalDivider(color = ext.hairlineBorder)
                            Text(stringResource(R.string.notif_time_label), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                            PillSegmentedTabs(
                                options = NotificationPreferences.REMINDER_HOUR_OPTIONS,
                                selected = prefs.reminderHour,
                                label = { h -> stringResource(hourLabelRes(h)) },
                                onSelected = onSelectHour,
                            )
                        }
                    }
                }
            }

            item(key = "preview") {
                Column {
                    SectionHeader(stringResource(R.string.notif_section_test))
                    DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.xs) {
                        ActionNavRow(
                            icon = R.drawable.ic_bell,
                            title = stringResource(R.string.notif_send_test_title),
                            subtitle = stringResource(R.string.notif_send_test_body),
                            onClick = onSendTest,
                        )
                        HorizontalDivider(color = ext.hairlineBorder)
                        ActionNavRow(
                            icon = R.drawable.ic_calendar,
                            title = stringResource(R.string.notif_view_all_title),
                            subtitle = stringResource(R.string.notif_view_all_body),
                            onClick = onOpenReminders,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = Size.minTouchTarget)
            .clickable(enabled = enabled, role = Role.Switch) { onCheckedChange(!checked) }
            .padding(horizontal = Spacing.xs, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun ActionNavRow(
    icon: Int,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    val ext = DarazaTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = Size.minTouchTarget)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Spacing.xs, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        TintedCircleIcon(painterResource(icon), containerColor = ext.mintTile, contentColor = ext.onMintTile, size = 38.dp, iconSize = 18.dp)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun leadDaysLabelRes(days: Int): Int = when (days) {
    0 -> R.string.notif_lead_off
    1 -> R.string.notif_lead_1d
    7 -> R.string.notif_lead_7d
    else -> R.string.notif_lead_3d
}

fun reminderHourLabelRes(hour: Int): Int = when (hour) {
    8 -> R.string.notif_time_8
    10 -> R.string.notif_time_10
    18 -> R.string.notif_time_18
    else -> R.string.notif_time_9
}

private fun hourLabelRes(hour: Int): Int = reminderHourLabelRes(hour)

