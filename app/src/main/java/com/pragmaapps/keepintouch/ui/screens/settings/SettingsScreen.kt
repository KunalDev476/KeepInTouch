@file:OptIn(ExperimentalMaterial3Api::class)

package com.pragmaapps.keepintouch.ui.screens.settings

import com.pragmaapps.keepintouch.ui.components.walkthrough.LocalWalkthroughState
import com.pragmaapps.keepintouch.ui.components.walkthrough.STEP_SETTINGS
import com.pragmaapps.keepintouch.ui.components.walkthrough.STEP_GO_REMINDERS
import com.pragmaapps.keepintouch.ui.components.walkthrough.TARGET_REMINDERS_CARD
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pragmaapps.keepintouch.debugtools.DebugTools
import com.pragmaapps.keepintouch.ui.components.PermissionStatusCard
import com.pragmaapps.keepintouch.ui.navigation.MissingPermissionsGate
import com.pragmaapps.keepintouch.ui.navigation.ForegroundResetGate
import com.pragmaapps.keepintouch.ui.navigation.LocalBottomBarInset
import com.pragmaapps.keepintouch.ui.theme.Spacing
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import com.pragmaapps.keepintouch.ui.components.walkthrough.TARGET_PERMISSIONS
import com.pragmaapps.keepintouch.ui.components.walkthrough.walkthroughTarget
import com.pragmaapps.keepintouch.ui.theme.extendedColors

@Composable
fun SettingsScreen(
    onReplayTour: () -> Unit = {},
    onOpenReminders: () -> Unit = {},
    onOpenDebug: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshPermissionState()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { viewModel.refreshPermissionState() }

    val phoneStatePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { viewModel.refreshPermissionState() }

    val listState = rememberLazyListState()
    // The tour brings the card it is about to point at into view; the user can't scroll under its scrim.
    val tourStep = LocalWalkthroughState.current?.current?.id
    LaunchedEffect(tourStep) {
        when (tourStep) {
            STEP_SETTINGS -> listState.animateScrollToItem(0)
            STEP_GO_REMINDERS -> listState.animateScrollToItem(REMINDERS_ITEM_INDEX)
        }
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Settings") }) }) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, top = 0.dp, bottom = Spacing.lg + LocalBottomBarInset.current)
        ) {
            item {
                Text(
                    "Change Call Detection settings and choose when you get reminders",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = Spacing.md)
                )
            }
            item { SectionHeader("Permissions") }
            item {
                ContactsPermissionCard(
                    granted = uiState.contactsPermissionGranted,
                    syncedCount = uiState.syncedContactCount,
                    whatsappCount = uiState.whatsappContactCount,
                    onGrant = {
                        ForegroundResetGate.suppressNext()
                        contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                    },
                    onResync = { viewModel.resyncContacts() },
                    modifier = Modifier.padding(bottom = Spacing.sm).walkthroughTarget(TARGET_PERMISSIONS)
                )
            }
            item {
                PermissionStatusCard(
                    title = "Notification permissions",
                    granted = uiState.notificationListenerGranted,
                    description = if (uiState.notificationListenerGranted) {
                        "Granted - this app can read WhatsApp and phone call notifications."
                    } else {
                        "Required to detect WhatsApp and regular phone calls. Android requires this to be granted from Settings, not a normal prompt."
                    },
                    actionLabel = "Open Settings",
                    onAction = {
                        ForegroundResetGate.suppressNext()
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    },
                    modifier = Modifier.padding(bottom = Spacing.sm)
                )
            }
            item {
                PermissionStatusCard(
                    title = "Phone call duration",
                    granted = uiState.phoneStatePermissionGranted,
                    description = if (uiState.phoneStatePermissionGranted) {
                        "Granted - phone call durations are measured even when the call stays on the full-screen call screen."
                    } else {
                        "Needed to measure how long a phone call lasted - some phones show no call notification while " +
                            "the full-screen call screen is open. Only the call's ringing / in progress / ended status " +
                            "is read, never the number."
                    },
                    actionLabel = "Allow phone call status",
                    onAction = {
                        ForegroundResetGate.suppressNext()
                        phoneStatePermissionLauncher.launch(Manifest.permission.READ_PHONE_STATE)
                    },
                    modifier = Modifier.padding(bottom = Spacing.sm)
                )
            }
            item {
                PermissionStatusCard(
                    title = "Call screening (optional backup)",
                    granted = uiState.callScreeningGranted,
                    description = if (uiState.callScreeningGranted) {
                        "On - Android tells this app a phone call's number when it starts, so calls can be matched " +
                            "even when the call notification doesn't name the caller. Turn off from Settings > Apps > " +
                            "Default apps > Caller ID & spam app."
                    } else {
                        "Optional. Only needed if phone calls aren't being marked completed automatically. Replaces " +
                            "any other app that currently screens your calls."
                    },
                    actionLabel = if (uiState.callScreeningGranted) "Details" else "Set up",
                    onAction = { MissingPermissionsGate.showCallScreening() },
                    modifier = Modifier.padding(bottom = Spacing.lg),
                    optional = true
                )
            }

            item { SectionHeader("Detection") }
            item { DetectionSection(uiState, viewModel) }

            item { SectionHeader("Reminders") }
            item {
                Card(
                    Modifier.fillMaxWidth().padding(bottom = Spacing.lg)
                        .walkthroughTarget(TARGET_REMINDERS_CARD).clickable(onClick = onOpenReminders)
                ) {
                    Row(
                        Modifier.padding(Spacing.md).fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text("Call reminders", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Set when you'd like to be reminded about pending calls - on by default at 8pm",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
                    }
                }
            }

            item { SectionHeader("About") }
            item {
                Card(
                    Modifier.fillMaxWidth().padding(bottom = Spacing.sm).clickable(onClick = onReplayTour)
                ) {
                    Row(
                        Modifier.padding(Spacing.md).fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text("Replay app tour", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "See the quick walkthrough of the app again",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
                    }
                }
            }
            item {
                Card(
                    Modifier.fillMaxWidth().padding(bottom = Spacing.sm).clickable {
                        ForegroundResetGate.suppressNext()
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PRIVACY_POLICY_URL)))
                        } catch (e: ActivityNotFoundException) {
                            // No browser installed - nothing sensible to open the link with.
                        }
                    }
                ) {
                    Row(
                        Modifier.padding(Spacing.md).fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text("Privacy policy", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "How this app uses your call log, contacts and notifications",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
                    }
                }
            }
            // Gated by the enableDebugTools flag in build.gradle.kts (compile-time constant).
            if (DebugTools.enabled) item { DebugTools.SettingsSection(onOpenDebug) }
            item { Spacer(Modifier.height(Spacing.xxl)) }
        }
    }
}

/** Position of the "Call reminders" card in the list above; keep in step when adding items before it. */
private const val REMINDERS_ITEM_INDEX = 9

private const val PRIVACY_POLICY_URL = "https://pragmaapps.com/privacy-policy/"

@Composable
private fun SectionHeader(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = Spacing.md, bottom = Spacing.sm)
    )
}

@Composable
private fun ContactsPermissionCard(
    granted: Boolean,
    syncedCount: Int,
    whatsappCount: Int,
    onGrant: () -> Unit,
    onResync: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(Spacing.lg)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                Box(
                    Modifier.size(44.dp).background(
                        if (granted) MaterialTheme.extendedColors.successGreen.copy(alpha = 0.15f) else MaterialTheme.colorScheme.errorContainer,
                        CircleShape
                    ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Filled.Contacts,
                        contentDescription = null,
                        tint = if (granted) MaterialTheme.extendedColors.successGreen else MaterialTheme.colorScheme.error
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text("Contacts access", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (granted) "Read-only - used to find who has WhatsApp" else "Needed to find saved contacts and detect WhatsApp presence",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (granted) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = "Granted", tint = MaterialTheme.extendedColors.successGreen)
                }
            }

            if (granted) {
                Row(
                    Modifier.fillMaxWidth().padding(top = Spacing.md),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    StatChip(label = "synced", value = syncedCount, modifier = Modifier.weight(1f))
                    StatChip(label = "with WhatsApp", value = whatsappCount, modifier = Modifier.weight(1f))
                }
            }

            Spacer(Modifier.height(Spacing.md))
            if (granted) {
                OutlinedButton(onClick = onResync, modifier = Modifier.fillMaxWidth()) { Text("Re-sync now") }
            } else {
                Button(onClick = onGrant, modifier = Modifier.fillMaxWidth()) { Text("Grant access") }
            }
        }
    }
}

@Composable
private fun StatChip(label: String, value: Int, modifier: Modifier = Modifier) {
    Column(
        modifier
            .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.medium)
            .padding(horizontal = Spacing.md, vertical = Spacing.sm)
    ) {
        Text("$value", style = MaterialTheme.typography.titleMedium)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun DetectionSection(uiState: SettingsUiState, viewModel: SettingsViewModel) {
    val settings = uiState.detectionSettings
    Card(Modifier.fillMaxWidth().padding(bottom = Spacing.lg)) {
        Column(Modifier.padding(Spacing.lg)) {
            Text("Minimum call duration: ${settings.minDurationMs / 1000}s", style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = (settings.minDurationMs / 1000L).toFloat(),
                onValueChange = { viewModel.setMinDurationSeconds(it.toInt()) },
                valueRange = 1f..30f,
                steps = 28
            )
            ToggleRow("Count incoming calls", settings.countIncoming, viewModel::setCountIncoming)
            ToggleRow("Count outgoing calls", settings.countOutgoing, viewModel::setCountOutgoing)
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

