package com.example.ui.main

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoMode
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.PairWinRateStat
import com.example.data.ScreenConsentStatus
import com.example.data.SignalHistoryEntry
import com.example.data.SignalOutcomeMark
import com.example.model.AnalysisSource
import com.example.model.CandleTimeframe
import com.example.model.SignalDirection
import com.example.model.SignalResult
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.QxAmber
import com.example.ui.theme.QxBorderSubtle
import com.example.ui.theme.QxCyan
import com.example.ui.theme.QxGreen
import com.example.ui.theme.QxNavyCard
import com.example.ui.theme.QxNavyDeep
import com.example.ui.theme.QxNavyElevated
import com.example.ui.theme.QxNavySurface
import com.example.ui.theme.QxRed
import com.example.ui.theme.QxTextMuted
import com.example.ui.theme.QxTextPrimary
import com.example.ui.theme.QxTextSecondary
import com.example.ui.theme.SpaceGroteskFontFamily
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun MainScreen(
    isServiceRunning: Boolean,
    isAutoModeEnabled: Boolean = false,
    isVoiceEnabled: Boolean = true,
    selectedTimeframe: CandleTimeframe = CandleTimeframe.DEFAULT,
    isGeminiEnabled: Boolean = false,
    hasGeminiApiKey: Boolean = false,
    geminiMaskedKey: String? = null,
    geminiStatusText: String = "OFF",
    isOpenRouterEnabled: Boolean = false,
    hasOpenRouterApiKey: Boolean = false,
    openRouterMaskedKey: String? = null,
    openRouterStatusText: String = "OFF",
    permissions: PermissionUiState,
    screenConsentStatus: ScreenConsentStatus,
    lastSignal: SignalResult?,
    historyEntries: List<SignalHistoryEntry> = emptyList(),
    pairWinRates: List<PairWinRateStat> = emptyList(),
    onStartBubbleClick: () -> Unit,
    onStopBubbleClick: () -> Unit,
    onGrantOverlayPermissionClick: () -> Unit,
    onRequestNotificationPermissionClick: () -> Unit,
    onRequestScreenCaptureClick: () -> Unit,
    onToggleAutoMode: (Boolean) -> Unit = {},
    onToggleVoice: (Boolean) -> Unit = {},
    onSelectTimeframe: (CandleTimeframe) -> Unit = {},
    onToggleGemini: (Boolean) -> Unit = {},
    onSaveGeminiKey: (String) -> Boolean = { false },
    onClearGeminiKey: () -> Unit = {},
    onToggleOpenRouter: (Boolean) -> Unit = {},
    onSaveOpenRouterKey: (String) -> Boolean = { false },
    onClearOpenRouterKey: () -> Unit = {},
    onMarkHistoryOutcome: (String, SignalOutcomeMark) -> Unit = { _, _ -> },
) {
    Scaffold(
        containerColor = QxNavyDeep,
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(QxCyan.copy(alpha = 0.14f), Color.Transparent),
                            center = Offset(size.width * 0.15f, size.height * 0.08f),
                            radius = size.width * 0.75f,
                        ),
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(QxGreen.copy(alpha = 0.09f), Color.Transparent),
                            center = Offset(size.width * 0.9f, size.height * 0.45f),
                            radius = size.width * 0.65f,
                        ),
                    )
                }
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                HeaderSection(isServiceRunning = isServiceRunning)

                PermissionCard(
                    permissions = permissions,
                    onGrantOverlayPermissionClick = onGrantOverlayPermissionClick,
                    onRequestNotificationPermissionClick = onRequestNotificationPermissionClick,
                )

                ScreenAnalysisCard(
                    consentStatus = screenConsentStatus,
                    onRequestScreenCaptureClick = onRequestScreenCaptureClick,
                )

                AutoModeCard(
                    isAutoModeEnabled = isAutoModeEnabled,
                    isVoiceEnabled = isVoiceEnabled,
                    selectedTimeframe = selectedTimeframe,
                    onToggleAutoMode = onToggleAutoMode,
                    onToggleVoice = onToggleVoice,
                    onSelectTimeframe = onSelectTimeframe,
                )

                GeminiSettingsCard(
                    isGeminiEnabled = isGeminiEnabled,
                    hasGeminiApiKey = hasGeminiApiKey,
                    geminiMaskedKey = geminiMaskedKey,
                    geminiStatusText = geminiStatusText,
                    onToggleGemini = onToggleGemini,
                    onSaveGeminiKey = onSaveGeminiKey,
                    onClearGeminiKey = onClearGeminiKey,
                )

                OpenRouterSettingsCard(
                    isOpenRouterEnabled = isOpenRouterEnabled,
                    hasOpenRouterApiKey = hasOpenRouterApiKey,
                    openRouterMaskedKey = openRouterMaskedKey,
                    openRouterStatusText = openRouterStatusText,
                    onToggleOpenRouter = onToggleOpenRouter,
                    onSaveOpenRouterKey = onSaveOpenRouterKey,
                    onClearOpenRouterKey = onClearOpenRouterKey,
                )

                PrimaryControlSection(
                    isServiceRunning = isServiceRunning,
                    hasOverlayPermission = permissions.hasOverlayPermission,
                    onStartBubbleClick = onStartBubbleClick,
                    onStopBubbleClick = onStopBubbleClick,
                )

                InstructionsCard()

                if (lastSignal != null) {
                    LastSignalSummaryCard(signal = lastSignal)
                }

                SignalHistoryCard(
                    entries = historyEntries,
                    pairWinRates = pairWinRates,
                    onMarkOutcome = onMarkHistoryOutcome,
                )

                DisclaimerCard()

                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun HeaderSection(isServiceRunning: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(QxCyan.copy(alpha = 0.22f), QxGreen.copy(alpha = 0.22f)),
                        ),
                    )
                    .padding(10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ShowChart,
                    contentDescription = null,
                    tint = QxCyan,
                    modifier = Modifier.size(28.dp),
                )
            }
            Column {
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineMedium,
                    color = QxTextPrimary,
                )
                Text(
                    text = stringResource(R.string.app_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = QxTextSecondary,
                )
            }
        }

        Surface(
            color = if (isServiceRunning) QxGreen.copy(alpha = 0.14f) else QxNavyCard,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(
                1.dp,
                if (isServiceRunning) QxGreen.copy(alpha = 0.6f) else QxBorderSubtle,
            ),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (isServiceRunning) QxGreen else QxTextMuted),
                )
                Text(
                    text = if (isServiceRunning) "ACTIVE" else "IDLE",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = if (isServiceRunning) QxGreen else QxTextSecondary,
                )
            }
        }
    }
}

@Composable
private fun PermissionCard(
    permissions: PermissionUiState,
    onGrantOverlayPermissionClick: () -> Unit,
    onRequestNotificationPermissionClick: () -> Unit,
) {
    val granted = permissions.hasOverlayPermission
    val statusColor = if (granted) QxGreen else QxAmber

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("overlay_permission_card"),
        shape = RoundedCornerShape(18.dp),
        color = QxNavySurface,
        border = BorderStroke(
            1.dp,
            if (granted) QxBorderSubtle else QxAmber.copy(alpha = 0.5f),
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.Layers,
                        contentDescription = null,
                        tint = statusColor,
                        modifier = Modifier.size(22.dp),
                    )
                    Text(
                        text = stringResource(R.string.overlay_permission_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = QxTextPrimary,
                    )
                }

                Surface(
                    color = statusColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Text(
                        text = if (granted) "GRANTED" else "REQUIRED",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        color = statusColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            Text(
                text = stringResource(R.string.overlay_permission_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = QxTextSecondary,
            )

            AnimatedVisibility(visible = permissions.overlayPromptMessage != null) {
                Surface(
                    color = QxAmber.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, QxAmber.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = QxAmber,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = permissions.overlayPromptMessage.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = QxTextPrimary,
                        )
                    }
                }
            }

            if (!granted) {
                OutlinedButton(
                    onClick = onGrantOverlayPermissionClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("grant_overlay_permission_button"),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, QxAmber),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = QxAmber.copy(alpha = 0.1f),
                        contentColor = QxAmber,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.overlay_permission_action),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            if (!permissions.hasNotificationPermission) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onRequestNotificationPermissionClick),
                    color = QxNavyCard,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, QxBorderSubtle),
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.NotificationsActive,
                            contentDescription = null,
                            tint = QxCyan,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.notification_permission_missing),
                            style = MaterialTheme.typography.bodyMedium,
                            color = QxTextSecondary,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "ALLOW",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            color = QxCyan,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PrimaryControlSection(
    isServiceRunning: Boolean,
    hasOverlayPermission: Boolean,
    onStartBubbleClick: () -> Unit,
    onStopBubbleClick: () -> Unit,
) {
    if (!isServiceRunning) {
        Button(
            onClick = onStartBubbleClick,
            modifier = Modifier
                .fillMaxWidth()
                .height(58.dp)
                .testTag("start_bubble_button"),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = Color.Transparent,
                contentColor = QxNavyDeep,
            ),
            contentPadding = PaddingValues(0.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.horizontalGradient(
                            colors = if (hasOverlayPermission) {
                                listOf(QxCyan, QxGreen)
                            } else {
                                listOf(QxCyan.copy(alpha = 0.7f), QxCyan.copy(alpha = 0.5f))
                            },
                        ),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = QxNavyDeep,
                        modifier = Modifier.size(24.dp),
                    )
                    Text(
                        text = stringResource(R.string.start_floating_bubble),
                        fontFamily = SpaceGroteskFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        color = QxNavyDeep,
                    )
                }
            }
        }
    } else {
        Button(
            onClick = onStopBubbleClick,
            modifier = Modifier
                .fillMaxWidth()
                .height(58.dp)
                .testTag("stop_bubble_button"),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = QxRed.copy(alpha = 0.16f),
                contentColor = QxRed,
            ),
            border = BorderStroke(1.5.dp, QxRed),
        ) {
            Icon(
                imageVector = Icons.Rounded.Stop,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.stop_floating_bubble),
                fontFamily = SpaceGroteskFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
            )
        }
    }
}

@Composable
private fun InstructionsCard() {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("instructions_card"),
        shape = RoundedCornerShape(18.dp),
        color = QxNavySurface,
        border = BorderStroke(1.dp, QxBorderSubtle),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.instructions_title),
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                color = QxCyan,
            )
            Text(
                text = stringResource(R.string.instructions_bn),
                style = MaterialTheme.typography.bodyMedium,
                color = QxTextPrimary,
            )
            Text(
                text = stringResource(R.string.instructions_en),
                style = MaterialTheme.typography.bodyMedium,
                color = QxTextSecondary,
            )
        }
    }
}

@Composable
private fun ScreenAnalysisCard(
    consentStatus: ScreenConsentStatus,
    onRequestScreenCaptureClick: () -> Unit,
) {
    val statusColor = when (consentStatus) {
        ScreenConsentStatus.GRANTED -> QxGreen
        ScreenConsentStatus.NOT_REQUESTED -> QxCyan
        ScreenConsentStatus.DENIED, ScreenConsentStatus.NEEDS_REFRESH -> QxAmber
    }
    val statusLabel = when (consentStatus) {
        ScreenConsentStatus.GRANTED -> "READY"
        ScreenConsentStatus.NOT_REQUESTED -> "AUTO ON PREDICT"
        ScreenConsentStatus.DENIED -> "DENIED"
        ScreenConsentStatus.NEEDS_REFRESH -> "REFRESH NEEDED"
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("screen_analysis_card"),
        shape = RoundedCornerShape(18.dp),
        color = QxNavySurface,
        border = BorderStroke(1.dp, QxBorderSubtle),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Screenshot,
                        contentDescription = null,
                        tint = statusColor,
                        modifier = Modifier.size(22.dp),
                    )
                    Text(
                        text = stringResource(R.string.screen_analysis_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = QxTextPrimary,
                    )
                }

                Surface(
                    color = statusColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Text(
                        text = statusLabel,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        color = statusColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            Text(
                text = stringResource(R.string.screen_analysis_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = QxTextSecondary,
            )

            if (consentStatus != ScreenConsentStatus.GRANTED) {
                OutlinedButton(
                    onClick = onRequestScreenCaptureClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("grant_screen_capture_button"),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, QxCyan.copy(alpha = 0.7f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = QxCyan.copy(alpha = 0.08f),
                        contentColor = QxCyan,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Screenshot,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (consentStatus == ScreenConsentStatus.NEEDS_REFRESH) {
                            stringResource(R.string.screen_analysis_refresh)
                        } else {
                            stringResource(R.string.screen_analysis_grant)
                        },
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
private fun AutoModeCard(
    isAutoModeEnabled: Boolean,
    isVoiceEnabled: Boolean,
    selectedTimeframe: CandleTimeframe,
    onToggleAutoMode: (Boolean) -> Unit,
    onToggleVoice: (Boolean) -> Unit,
    onSelectTimeframe: (CandleTimeframe) -> Unit,
) {
    val autoColor = if (isAutoModeEnabled) QxGreen else QxTextSecondary

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("auto_mode_card"),
        shape = RoundedCornerShape(18.dp),
        color = QxNavySurface,
        border = BorderStroke(
            1.dp,
            if (isAutoModeEnabled) QxGreen.copy(alpha = 0.5f) else QxBorderSubtle,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoMode,
                        contentDescription = null,
                        tint = autoColor,
                        modifier = Modifier.size(22.dp),
                    )
                    Text(
                        text = stringResource(R.string.auto_mode_card_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = QxTextPrimary,
                    )
                }

                Surface(
                    color = autoColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Text(
                        text = if (isAutoModeEnabled) "AUTO ON" else "AUTO OFF",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        color = autoColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            Text(
                text = stringResource(R.string.auto_mode_card_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = QxTextSecondary,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.auto_mode_toggle_label),
                        style = MaterialTheme.typography.titleSmall,
                        color = QxTextPrimary,
                    )
                    Text(
                        text = stringResource(R.string.auto_mode_toggle_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = QxTextSecondary,
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = isAutoModeEnabled,
                    onCheckedChange = onToggleAutoMode,
                    modifier = Modifier.testTag("auto_mode_switch"),
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = QxNavyDeep,
                        checkedTrackColor = QxGreen,
                        uncheckedThumbColor = QxTextSecondary,
                        uncheckedTrackColor = QxNavyCard,
                        uncheckedBorderColor = QxBorderSubtle,
                    ),
                )
            }

            HorizontalDivider(color = QxBorderSubtle, thickness = 1.dp)

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.auto_timeframe_label),
                        style = MaterialTheme.typography.titleSmall,
                        color = QxTextPrimary,
                    )
                    Text(
                        text = "Signal at ${selectedTimeframe.scheduleHint}",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 11.sp,
                        color = QxCyan,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CandleTimeframe.entries.forEach { tf ->
                        val selected = tf == selectedTimeframe
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("main_tf_${tf.shortLabel}")
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onSelectTimeframe(tf) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) QxCyan.copy(alpha = 0.16f) else QxNavyCard,
                                border = BorderStroke(
                                    width = 1.dp,
                                    color = if (selected) QxCyan.copy(alpha = 0.75f) else QxBorderSubtle,
                                ),
                            ) {
                                Box(
                                    modifier = Modifier.padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = tf.shortLabel,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        color = if (selected) QxCyan else QxTextSecondary,
                                    )
                                }
                            }
                        }
                    }
                }
                Text(
                    text = stringResource(R.string.auto_timeframe_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = QxTextSecondary,
                )
            }

            HorizontalDivider(color = QxBorderSubtle, thickness = 1.dp)

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = if (isVoiceEnabled) {
                            Icons.AutoMirrored.Rounded.VolumeUp
                        } else {
                            Icons.AutoMirrored.Rounded.VolumeOff
                        },
                        contentDescription = null,
                        tint = if (isVoiceEnabled) QxCyan else QxTextMuted,
                        modifier = Modifier.size(18.dp),
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.voice_toggle_label),
                            style = MaterialTheme.typography.titleSmall,
                            color = QxTextPrimary,
                        )
                        Text(
                            text = stringResource(R.string.voice_toggle_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = QxTextSecondary,
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = isVoiceEnabled,
                    onCheckedChange = onToggleVoice,
                    modifier = Modifier.testTag("voice_switch"),
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = QxNavyDeep,
                        checkedTrackColor = QxCyan,
                        uncheckedThumbColor = QxTextSecondary,
                        uncheckedTrackColor = QxNavyCard,
                        uncheckedBorderColor = QxBorderSubtle,
                    ),
                )
            }
        }
    }
}

@Composable
private fun GeminiSettingsCard(
    isGeminiEnabled: Boolean,
    hasGeminiApiKey: Boolean,
    geminiMaskedKey: String?,
    geminiStatusText: String,
    onToggleGemini: (Boolean) -> Unit,
    onSaveGeminiKey: (String) -> Boolean,
    onClearGeminiKey: () -> Unit,
) {
    val statusDisplayText = if (
        geminiStatusText.startsWith("OPENROUTER •") || geminiStatusText.startsWith("AI:")
    ) {
        geminiStatusText
    } else {
        "Gemini: ${if (isGeminiEnabled) "ON" else "OFF"} • $geminiStatusText"
    }

    AiProviderSettingsCard(
        tagPrefix = "gemini",
        cardTestTag = "gemini_settings_card",
        providerBadge = if (isGeminiEnabled) "GEMINI: ON" else "GEMINI: OFF",
        title = stringResource(R.string.gemini_card_title),
        description = stringResource(R.string.gemini_card_desc),
        toggleLabel = stringResource(R.string.gemini_toggle_label),
        toggleHint = stringResource(R.string.gemini_toggle_hint),
        inputLabel = stringResource(R.string.gemini_key_input_label),
        inputPlaceholder = stringResource(R.string.gemini_key_input_placeholder),
        replacePlaceholder = stringResource(R.string.gemini_key_replace_placeholder),
        savedKeyPrefixText = if (hasGeminiApiKey && !geminiMaskedKey.isNullOrEmpty()) {
            stringResource(R.string.gemini_saved_key_prefix, geminiMaskedKey)
        } else {
            stringResource(R.string.gemini_no_key_saved)
        },
        localOnlyNote = stringResource(R.string.gemini_local_only_note),
        statusDisplayText = statusDisplayText,
        rawStatusText = geminiStatusText,
        isEnabled = isGeminiEnabled,
        hasApiKey = hasGeminiApiKey,
        onToggle = onToggleGemini,
        onSaveKey = onSaveGeminiKey,
        onClearKey = onClearGeminiKey,
        emptySaveFeedback = "Paste a Gemini API key before saving.",
    )
}

@Composable
private fun OpenRouterSettingsCard(
    isOpenRouterEnabled: Boolean,
    hasOpenRouterApiKey: Boolean,
    openRouterMaskedKey: String?,
    openRouterStatusText: String,
    onToggleOpenRouter: (Boolean) -> Unit,
    onSaveOpenRouterKey: (String) -> Boolean,
    onClearOpenRouterKey: () -> Unit,
) {
    AiProviderSettingsCard(
        tagPrefix = "openrouter",
        cardTestTag = "openrouter_settings_card",
        providerBadge = if (isOpenRouterEnabled) "OPENROUTER: ON" else "OPENROUTER: OFF",
        title = stringResource(R.string.openrouter_card_title),
        description = stringResource(R.string.openrouter_card_desc),
        toggleLabel = stringResource(R.string.openrouter_toggle_label),
        toggleHint = stringResource(R.string.openrouter_toggle_hint),
        inputLabel = stringResource(R.string.openrouter_key_input_label),
        inputPlaceholder = stringResource(R.string.openrouter_key_input_placeholder),
        replacePlaceholder = stringResource(R.string.openrouter_key_replace_placeholder),
        savedKeyPrefixText = if (hasOpenRouterApiKey && !openRouterMaskedKey.isNullOrEmpty()) {
            stringResource(R.string.gemini_saved_key_prefix, openRouterMaskedKey)
        } else {
            stringResource(R.string.gemini_no_key_saved)
        },
        localOnlyNote = stringResource(R.string.openrouter_local_only_note),
        statusDisplayText = "OpenRouter: ${if (isOpenRouterEnabled) "ON" else "OFF"} • $openRouterStatusText",
        rawStatusText = openRouterStatusText,
        isEnabled = isOpenRouterEnabled,
        hasApiKey = hasOpenRouterApiKey,
        onToggle = onToggleOpenRouter,
        onSaveKey = onSaveOpenRouterKey,
        onClearKey = onClearOpenRouterKey,
        emptySaveFeedback = "Paste an OpenRouter API key before saving.",
    )
}

@Composable
private fun AiProviderSettingsCard(
    tagPrefix: String,
    cardTestTag: String,
    providerBadge: String,
    title: String,
    description: String,
    toggleLabel: String,
    toggleHint: String,
    inputLabel: String,
    inputPlaceholder: String,
    replacePlaceholder: String,
    savedKeyPrefixText: String,
    localOnlyNote: String,
    statusDisplayText: String,
    rawStatusText: String,
    isEnabled: Boolean,
    hasApiKey: Boolean,
    onToggle: (Boolean) -> Unit,
    onSaveKey: (String) -> Boolean,
    onClearKey: () -> Unit,
    emptySaveFeedback: String,
) {
    var keyInput by remember { mutableStateOf("") }
    var showKeyText by remember { mutableStateOf(false) }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }

    val isWarningStatus = (isEnabled || rawStatusText.startsWith("AI:")) &&
        com.example.domain.AiProviderStatusFormatter.isWarningStatusText(rawStatusText)
    val accentColor = when {
        !isEnabled -> QxTextSecondary
        isWarningStatus -> QxAmber
        else -> QxCyan
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(cardTestTag),
        shape = RoundedCornerShape(18.dp),
        color = QxNavySurface,
        border = BorderStroke(
            width = 1.dp,
            color = if (isEnabled) accentColor.copy(alpha = 0.5f) else QxBorderSubtle,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(22.dp),
                    )
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = QxTextPrimary,
                    )
                }

                Surface(
                    color = accentColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Text(
                        text = providerBadge,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        color = accentColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = QxTextSecondary,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = toggleLabel,
                        style = MaterialTheme.typography.titleSmall,
                        color = QxTextPrimary,
                    )
                    Text(
                        text = toggleHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = QxTextSecondary,
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = isEnabled,
                    onCheckedChange = onToggle,
                    modifier = Modifier.testTag("${tagPrefix}_switch"),
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = QxNavyDeep,
                        checkedTrackColor = QxCyan,
                        uncheckedThumbColor = QxTextSecondary,
                        uncheckedTrackColor = QxNavyCard,
                        uncheckedBorderColor = QxBorderSubtle,
                    ),
                )
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("${tagPrefix}_status_banner"),
                shape = RoundedCornerShape(10.dp),
                color = QxNavyCard,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (isWarningStatus) QxAmber.copy(alpha = 0.55f) else QxBorderSubtle,
                ),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = statusDisplayText,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        color = if (isWarningStatus) QxAmber else if (isEnabled) QxCyan else QxTextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("${tagPrefix}_status_text"),
                    )
                    Text(
                        text = savedKeyPrefixText,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        color = if (hasApiKey) QxGreen else QxTextMuted,
                    )
                }
            }

            OutlinedTextField(
                value = keyInput,
                onValueChange = {
                    keyInput = it
                    feedbackMessage = null
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("${tagPrefix}_api_key_input"),
                singleLine = true,
                label = {
                    Text(text = inputLabel)
                },
                placeholder = {
                    Text(text = if (hasApiKey) replacePlaceholder else inputPlaceholder)
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Key,
                        contentDescription = null,
                        tint = QxCyan,
                        modifier = Modifier.size(18.dp),
                    )
                },
                trailingIcon = {
                    IconButton(
                        onClick = { showKeyText = !showKeyText },
                        modifier = Modifier.testTag("${tagPrefix}_key_visibility_toggle"),
                    ) {
                        Icon(
                            imageVector = if (showKeyText) {
                                Icons.Rounded.VisibilityOff
                            } else {
                                Icons.Rounded.Visibility
                            },
                            contentDescription = if (showKeyText) {
                                stringResource(R.string.gemini_hide_key)
                            } else {
                                stringResource(R.string.gemini_show_key)
                            },
                            tint = QxTextSecondary,
                        )
                    }
                },
                visualTransformation = if (showKeyText) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = QxCyan,
                    unfocusedBorderColor = QxBorderSubtle,
                    focusedTextColor = QxTextPrimary,
                    unfocusedTextColor = QxTextPrimary,
                    focusedLabelColor = QxCyan,
                    unfocusedLabelColor = QxTextSecondary,
                    focusedPlaceholderColor = QxTextMuted,
                    unfocusedPlaceholderColor = QxTextMuted,
                    cursorColor = QxCyan,
                    focusedContainerColor = QxNavyCard,
                    unfocusedContainerColor = QxNavyCard,
                ),
            )

            feedbackMessage?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = QxCyan,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = {
                        val saved = onSaveKey(keyInput)
                        if (saved) {
                            keyInput = ""
                            showKeyText = false
                            feedbackMessage = "API key saved privately on this device."
                        } else {
                            feedbackMessage = emptySaveFeedback
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("${tagPrefix}_save_button"),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = QxCyan,
                        contentColor = QxNavyDeep,
                    ),
                ) {
                    Text(
                        text = stringResource(R.string.gemini_save_key),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                    )
                }

                OutlinedButton(
                    onClick = {
                        onClearKey()
                        keyInput = ""
                        showKeyText = false
                        feedbackMessage = if (hasApiKey) {
                            "Saved API key cleared from this device."
                        } else {
                            "No saved API key to clear."
                        }
                    },
                    enabled = hasApiKey || keyInput.isNotEmpty(),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("${tagPrefix}_clear_button"),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (hasApiKey || keyInput.isNotEmpty()) {
                            QxRed.copy(alpha = 0.7f)
                        } else {
                            QxBorderSubtle
                        },
                    ),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = QxRed,
                        disabledContentColor = QxTextMuted,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.gemini_clear_key),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            Text(
                text = localOnlyNote,
                style = MaterialTheme.typography.bodySmall,
                color = QxTextMuted,
            )
        }
    }
}

@Composable
private fun LastSignalSummaryCard(signal: SignalResult) {
    val accent = when (signal.direction) {
        SignalDirection.CALL -> QxGreen
        SignalDirection.PUT -> QxRed
        SignalDirection.WAIT -> QxAmber
    }
    val sourceLabel = when (signal.source) {
        AnalysisSource.SCREEN_ANALYSIS -> "SCREEN ANALYSIS"
        AnalysisSource.LIVE_DATA -> "LIVE DATA"
        AnalysisSource.UNAVAILABLE -> "NO LIVE DATA"
    }
    val sourceColor = when (signal.source) {
        AnalysisSource.SCREEN_ANALYSIS -> QxCyan
        AnalysisSource.LIVE_DATA -> QxGreen
        AnalysisSource.UNAVAILABLE -> QxRed
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = QxNavySurface,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "LAST BUBBLE SCAN",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = QxTextSecondary,
                )
                Text(
                    text = sourceLabel,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                    color = sourceColor,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = when (signal.direction) {
                            SignalDirection.CALL -> Icons.Rounded.ArrowUpward
                            SignalDirection.PUT -> Icons.Rounded.ArrowDownward
                            SignalDirection.WAIT -> Icons.Rounded.HourglassEmpty
                        },
                        contentDescription = null,
                        tint = accent,
                    )
                    Text(
                        text = "${signal.direction.name} • ${signal.detectedPairLabel}",
                        style = MaterialTheme.typography.titleLarge,
                        color = accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = if (signal.source != AnalysisSource.UNAVAILABLE && signal.confidencePercent > 0) {
                        "${signal.confidencePercent}%"
                    } else {
                        "--%"
                    },
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    color = accent,
                )
            }

            signal.screenFailureReason?.let { reason ->
                Text(
                    text = reason,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 11.sp,
                    color = QxAmber,
                )
            }

            signal.matchedPatternName?.let { pattern ->
                Text(
                    text = "Pattern: $pattern",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = if (pattern != "None matched") QxCyan else QxTextSecondary,
                )
            }

            signal.proximityWarning?.let { warning ->
                Text(
                    text = "Warning: $warning",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Medium,
                    fontSize = 11.sp,
                    color = QxAmber,
                )
            }

            signal.detectedCandleSequence?.let { seq ->
                Text(
                    text = "Candles: $seq",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 11.sp,
                    color = QxCyan,
                )
            }

            if (signal.checkReasonsBn.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    signal.checkReasonsBn.forEach { lineBn ->
                        val isUnavailable = lineBn.contains("দেখা যাচ্ছে না")
                        Text(
                            text = lineBn,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = if (isUnavailable) QxTextMuted else QxTextPrimary,
                        )
                    }
                }
            }

            if (signal.direction == SignalDirection.WAIT && signal.failedReasons.isNotEmpty()) {
                signal.failedReasons.forEach { reason ->
                    Text(
                        text = reason,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = QxAmber,
                    )
                }
            }

            Text(
                text = "Enter at ${formatHms(signal.enterAtMillis)}  •  Ends at ${formatHms(signal.endsAtMillis)}",
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 11.sp,
                color = QxTextSecondary,
            )
        }
    }
}

@Composable
private fun SignalHistoryCard(
    entries: List<SignalHistoryEntry>,
    pairWinRates: List<PairWinRateStat>,
    onMarkOutcome: (String, SignalOutcomeMark) -> Unit,
) {
    var showAll by remember { mutableStateOf(false) }
    val visibleEntries = if (showAll || entries.size <= 10) entries else entries.take(10)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("signal_history_card"),
        shape = RoundedCornerShape(18.dp),
        color = QxNavySurface,
        border = BorderStroke(1.dp, QxBorderSubtle),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "SIGNAL HISTORY",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = QxTextSecondary,
                )
                Text(
                    text = "${entries.size} saved",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                    color = QxTextMuted,
                )
            }

            if (pairWinRates.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(QxNavyCard)
                        .padding(10.dp)
                        .testTag("pair_win_rates_section"),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "WIN RATE BY PAIR",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.sp,
                        color = QxCyan,
                    )
                    pairWinRates.forEach { stat ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stat.pairLabel,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.sp,
                                color = QxTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "${stat.wins}W / ${stat.losses}L  •  ${stat.winPercent}%",
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp,
                                color = if (stat.winPercent >= 50) QxGreen else QxRed,
                            )
                        }
                    }
                }
            }

            if (entries.isEmpty()) {
                Text(
                    text = "No signals saved yet. Scan a chart or run Auto Mode to log signals locally.",
                    style = MaterialTheme.typography.bodySmall,
                    color = QxTextMuted,
                )
            } else {
                visibleEntries.forEachIndexed { idx, entry ->
                    if (idx > 0) {
                        HorizontalDivider(color = QxBorderSubtle.copy(alpha = 0.6f))
                    }
                    SignalHistoryRow(
                        entry = entry,
                        onMarkOutcome = onMarkOutcome,
                    )
                }

                if (entries.size > 10) {
                    OutlinedButton(
                        onClick = { showAll = !showAll },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("history_toggle_expand_button"),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, QxBorderSubtle),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = QxCyan),
                    ) {
                        Text(
                            text = if (showAll) "Show less" else "Show all (${entries.size})",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 11.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SignalHistoryRow(
    entry: SignalHistoryEntry,
    onMarkOutcome: (String, SignalOutcomeMark) -> Unit,
) {
    val dirColor = when (entry.direction) {
        SignalDirection.CALL -> QxGreen
        SignalDirection.PUT -> QxRed
        SignalDirection.WAIT -> QxAmber
    }
    var showReasons by remember(entry.id) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .testTag("history_entry_${entry.id}"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = entry.checkReasonsBn.isNotEmpty()) {
                    showReasons = !showReasons
                },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${entry.pairLabel}  •  ${entry.timeframeLabel}",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = QxTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = formatDateTime(entry.timestampMillis),
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 9.sp,
                    color = QxTextMuted,
                )
            }
            Text(
                text = if (entry.confidencePercent != null && entry.confidencePercent > 0) {
                    "${entry.direction.name} ${entry.confidencePercent}%"
                } else {
                    entry.direction.name
                },
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                color = dirColor,
            )
        }

        if (showReasons && entry.checkReasonsBn.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(QxNavyCard)
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                entry.checkReasonsBn.forEach { line ->
                    Text(
                        text = line,
                        fontSize = 10.sp,
                        lineHeight = 13.sp,
                        color = if (line.contains("দেখা যাচ্ছে না")) QxTextMuted else QxTextSecondary,
                    )
                }
            }
        }

        if (entry.direction != SignalDirection.WAIT) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val isWin = entry.outcome == SignalOutcomeMark.WIN
                val isLoss = entry.outcome == SignalOutcomeMark.LOSS
                OutlinedButton(
                    onClick = {
                        val next = if (isWin) SignalOutcomeMark.UNMARKED else SignalOutcomeMark.WIN
                        onMarkOutcome(entry.id, next)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("history_win_${entry.id}"),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, if (isWin) QxGreen else QxBorderSubtle),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (isWin) QxGreen.copy(alpha = 0.16f) else Color.Transparent,
                        contentColor = if (isWin) QxGreen else QxTextSecondary,
                    ),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Text(
                        text = if (isWin) "WIN ✓" else "WIN",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                    )
                }
                OutlinedButton(
                    onClick = {
                        val next = if (isLoss) SignalOutcomeMark.UNMARKED else SignalOutcomeMark.LOSS
                        onMarkOutcome(entry.id, next)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("history_loss_${entry.id}"),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, if (isLoss) QxRed else QxBorderSubtle),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (isLoss) QxRed.copy(alpha = 0.16f) else Color.Transparent,
                        contentColor = if (isLoss) QxRed else QxTextSecondary,
                    ),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Text(
                        text = if (isLoss) "LOSS ✓" else "LOSS",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                    )
                }
            }
        }
    }
}

private fun formatDateTime(millis: Long): String =
    SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(millis))

@Composable
private fun DisclaimerCard() {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("disclaimer_card"),
        shape = RoundedCornerShape(16.dp),
        color = QxNavyElevated.copy(alpha = 0.65f),
        border = BorderStroke(1.dp, QxBorderSubtle),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = Icons.Rounded.Info,
                contentDescription = null,
                tint = QxCyan,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(18.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    text = stringResource(R.string.disclaimer_bn),
                    style = MaterialTheme.typography.bodyMedium,
                    color = QxTextPrimary,
                )
                Text(
                    text = stringResource(R.string.disclaimer_en),
                    style = MaterialTheme.typography.bodyMedium,
                    color = QxTextSecondary,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.screen_disclaimer_bn),
                    style = MaterialTheme.typography.bodyMedium,
                    color = QxTextPrimary,
                )
                Text(
                    text = stringResource(R.string.screen_disclaimer_en),
                    style = MaterialTheme.typography.bodyMedium,
                    color = QxTextSecondary,
                )
            }
        }
    }
}

private fun formatHms(millis: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(millis))
