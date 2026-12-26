package com.example.ui.overlay

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoMode
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.AutoCountdownUiState
import com.example.domain.AiProviderStatusFormatter
import com.example.domain.SignalAnalyzer
import com.example.model.AnalysisSource
import com.example.model.BubbleScanState
import com.example.model.CandleTimeframe
import com.example.model.SignalDirection
import com.example.model.SignalResult
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.QXSignalBubbleTheme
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
fun OverlayBubbleRoot(
    isExpanded: Boolean,
    scanState: BubbleScanState,
    lastSignal: SignalResult?,
    isAutoModeEnabled: Boolean = false,
    isVoiceEnabled: Boolean = true,
    selectedTimeframe: CandleTimeframe = CandleTimeframe.DEFAULT,
    autoCountdown: AutoCountdownUiState? = null,
    isGeminiEnabled: Boolean = false,
    geminiStatusText: String = "OFF",
    indicatorSummary: String = "Indicators: collecting 0/15",
    onBubbleTap: () -> Unit,
    onMinimize: () -> Unit,
    onCloseService: () -> Unit,
    onToggleAutoMode: () -> Unit = {},
    onToggleVoice: () -> Unit = {},
    onSelectTimeframe: (CandleTimeframe) -> Unit = {},
    onPredict: () -> Unit,
) {
    QXSignalBubbleTheme {
        if (!isExpanded) {
            CollapsedBubbleView(
                scanState = scanState,
                lastSignal = lastSignal,
                isScanning = scanState is BubbleScanState.Scanning,
                isAutoModeEnabled = isAutoModeEnabled,
                autoCountdown = autoCountdown,
                onTap = onBubbleTap,
            )
        } else {
            ExpandedSignalCard(
                scanState = scanState,
                lastSignal = lastSignal,
                isAutoModeEnabled = isAutoModeEnabled,
                isVoiceEnabled = isVoiceEnabled,
                selectedTimeframe = selectedTimeframe,
                autoCountdown = autoCountdown,
                isGeminiEnabled = isGeminiEnabled,
                geminiStatusText = geminiStatusText,
                indicatorSummary = indicatorSummary,
                onMinimize = onMinimize,
                onCloseService = onCloseService,
                onToggleAutoMode = onToggleAutoMode,
                onToggleVoice = onToggleVoice,
                onSelectTimeframe = onSelectTimeframe,
                onPredict = onPredict,
            )
        }
    }
}

@Composable
private fun CollapsedBubbleView(
    scanState: BubbleScanState,
    lastSignal: SignalResult?,
    isScanning: Boolean,
    isAutoModeEnabled: Boolean,
    autoCountdown: AutoCountdownUiState?,
    onTap: () -> Unit,
) {
    val infiniteTransition = rememberInfiniteTransition(label = "bubble_pulse")
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulse_alpha",
    )

    val showWatchingCountdown = isAutoModeEnabled &&
        autoCountdown != null &&
        !autoCountdown.isSignalLockedForMinute &&
        !isScanning &&
        scanState !is BubbleScanState.NoChart

    val ringColor = when {
        isScanning -> QxCyan
        scanState is BubbleScanState.NoChart -> QxAmber
        showWatchingCountdown -> QxCyan
        lastSignal?.direction == SignalDirection.CALL -> QxGreen
        lastSignal?.direction == SignalDirection.PUT -> QxRed
        lastSignal?.direction == SignalDirection.WAIT -> QxAmber
        else -> QxCyan
    }

    Box(
        modifier = Modifier
            .padding(4.dp)
            .size(62.dp)
            .testTag("floating_bubble_circle")
            .clip(CircleShape)
            .background(
                Brush.radialGradient(
                    colors = listOf(QxNavyElevated, QxNavyDeep),
                ),
            )
            .border(
                width = 2.dp,
                brush = Brush.linearGradient(
                    colors = listOf(
                        ringColor.copy(alpha = pulse),
                        QxGreen.copy(alpha = pulse * 0.85f),
                    ),
                ),
                shape = CircleShape,
            )
            .clickable(onClick = onTap),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "QX",
                fontFamily = SpaceGroteskFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                color = QxTextPrimary,
                letterSpacing = 0.5.sp,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(ringColor),
                )
                Text(
                    text = when {
                        isScanning -> "SCAN"
                        scanState is BubbleScanState.NoChart -> "ALERT"
                        showWatchingCountdown -> formatCompactCountdown(autoCountdown.secondsUntilSignal)
                        lastSignal?.direction == SignalDirection.CALL -> "CALL"
                        lastSignal?.direction == SignalDirection.PUT -> "PUT"
                        lastSignal?.direction == SignalDirection.WAIT -> "WAIT"
                        isAutoModeEnabled -> "AUTO"
                        else -> "OCR"
                    },
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 8.sp,
                    color = ringColor,
                )
            }
        }
        if (isAutoModeEnabled) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(QxGreen)
                    .border(1.dp, QxNavyDeep, CircleShape),
            )
        }
    }
}

@Composable
private fun ExpandedSignalCard(
    scanState: BubbleScanState,
    lastSignal: SignalResult?,
    isAutoModeEnabled: Boolean,
    isVoiceEnabled: Boolean,
    selectedTimeframe: CandleTimeframe,
    autoCountdown: AutoCountdownUiState?,
    isGeminiEnabled: Boolean,
    geminiStatusText: String,
    indicatorSummary: String,
    onMinimize: () -> Unit,
    onCloseService: () -> Unit,
    onToggleAutoMode: () -> Unit,
    onToggleVoice: () -> Unit,
    onSelectTimeframe: (CandleTimeframe) -> Unit,
    onPredict: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .width(300.dp)
            .heightIn(max = 520.dp)
            .testTag("floating_signal_card"),
        shape = RoundedCornerShape(20.dp),
        color = QxNavySurface.copy(alpha = 0.97f),
        border = BorderStroke(
            width = 1.2.dp,
            brush = Brush.linearGradient(
                colors = listOf(QxCyan.copy(alpha = 0.65f), QxGreen.copy(alpha = 0.45f)),
            ),
        ),
        shadowElevation = 14.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Header bar (draggable left area + controls right)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(QxNavyCard)
                    .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(QxGreen),
                    )
                    Text(
                        text = "QX SIGNAL",
                        fontFamily = SpaceGroteskFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        color = QxCyan,
                    )
                    Surface(
                        color = QxNavyElevated,
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, QxBorderSubtle),
                    ) {
                        Text(
                            text = "CHART OCR",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 9.sp,
                            color = QxTextSecondary,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onMinimize,
                        modifier = Modifier
                            .size(38.dp)
                            .testTag("overlay_minimize_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "Minimize to bubble",
                            tint = QxTextSecondary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    IconButton(
                        onClick = onCloseService,
                        modifier = Modifier
                            .size(38.dp)
                            .testTag("overlay_close_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close floating bubble",
                            tint = QxRed,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            HorizontalDivider(color = QxBorderSubtle, thickness = 1.dp)

            OverlayModeToggleRow(
                isAutoModeEnabled = isAutoModeEnabled,
                isVoiceEnabled = isVoiceEnabled,
                onToggleAutoMode = onToggleAutoMode,
                onToggleVoice = onToggleVoice,
            )

            OverlayTimeframeRow(
                selectedTimeframe = selectedTimeframe,
                onSelectTimeframe = onSelectTimeframe,
            )

            if (isAutoModeEnabled && autoCountdown != null) {
                AutoModeCountdownBar(countdown = autoCountdown)
            }

            GeminiOverlayStatusBar(
                isGeminiEnabled = isGeminiEnabled,
                geminiStatusText = geminiStatusText,
            )

            IndicatorOverlayStatusBar(
                indicatorSummary = indicatorSummary,
            )

            HorizontalDivider(color = QxBorderSubtle, thickness = 1.dp)

            // Main scrollable card body
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp),
            ) {
                AnimatedContent(
                    targetState = scanState,
                    label = "overlay_scan_state",
                ) { state ->
                    when (state) {
                        is BubbleScanState.Idle -> {
                            OverlayIdleView(
                                previousSignal = lastSignal,
                                onPredict = onPredict,
                            )
                        }
                        is BubbleScanState.Scanning -> {
                            OverlayScanningView(
                                stepIndex = state.stepIndex,
                                isScreenMode = state.isScreenMode,
                            )
                        }
                        is BubbleScanState.Result -> {
                            OverlayResultView(
                                signal = state.signal,
                                onScanAgain = onPredict,
                            )
                        }
                        is BubbleScanState.NoChart -> {
                            OverlayNoChartView(
                                state = state,
                                onRetry = onPredict,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OverlayModeToggleRow(
    isAutoModeEnabled: Boolean,
    isVoiceEnabled: Boolean,
    onToggleAutoMode: () -> Unit,
    onToggleVoice: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(QxNavyCard.copy(alpha = 0.7f))
            .padding(horizontal = 10.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val autoAccent = if (isAutoModeEnabled) QxGreen else QxTextSecondary
        Box(
            modifier = Modifier
                .weight(1f)
                .height(48.dp)
                .testTag("overlay_auto_toggle")
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onToggleAutoMode),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(9.dp),
                color = if (isAutoModeEnabled) QxGreen.copy(alpha = 0.16f) else QxNavyElevated,
                border = BorderStroke(
                    1.dp,
                    if (isAutoModeEnabled) QxGreen.copy(alpha = 0.65f) else QxBorderSubtle,
                ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoMode,
                        contentDescription = if (isAutoModeEnabled) "Disable auto mode" else "Enable auto mode",
                        tint = autoAccent,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = if (isAutoModeEnabled) "AUTO ON" else "AUTO OFF",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        color = autoAccent,
                        maxLines = 1,
                    )
                }
            }
        }

        val voiceAccent = if (isVoiceEnabled) QxCyan else QxTextSecondary
        Box(
            modifier = Modifier
                .weight(1f)
                .height(48.dp)
                .testTag("overlay_voice_toggle")
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onToggleVoice),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(9.dp),
                color = if (isVoiceEnabled) QxCyan.copy(alpha = 0.16f) else QxNavyElevated,
                border = BorderStroke(
                    1.dp,
                    if (isVoiceEnabled) QxCyan.copy(alpha = 0.65f) else QxBorderSubtle,
                ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = if (isVoiceEnabled) {
                            Icons.AutoMirrored.Rounded.VolumeUp
                        } else {
                            Icons.AutoMirrored.Rounded.VolumeOff
                        },
                        contentDescription = if (isVoiceEnabled) "Mute voice alerts" else "Enable voice alerts",
                        tint = voiceAccent,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = if (isVoiceEnabled) "VOICE ON" else "VOICE OFF",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        color = voiceAccent,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun OverlayTimeframeRow(
    selectedTimeframe: CandleTimeframe,
    onSelectTimeframe: (CandleTimeframe) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(QxNavyCard.copy(alpha = 0.55f))
            .padding(horizontal = 10.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "TF",
            fontFamily = JetBrainsMonoFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 9.sp,
            color = QxTextMuted,
            modifier = Modifier.padding(end = 2.dp),
        )
        CandleTimeframe.entries.forEach { tf ->
            val selected = tf == selectedTimeframe
            val accent = if (selected) QxCyan else QxTextSecondary
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("overlay_tf_${tf.shortLabel}")
                    .clip(RoundedCornerShape(9.dp))
                    .clickable { onSelectTimeframe(tf) },
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp),
                    color = if (selected) QxCyan.copy(alpha = 0.16f) else QxNavyElevated,
                    border = BorderStroke(
                        1.dp,
                        if (selected) QxCyan.copy(alpha = 0.7f) else QxBorderSubtle,
                    ),
                ) {
                    Box(
                        modifier = Modifier.padding(vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = tf.shortLabel,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            color = accent,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AutoModeCountdownBar(
    countdown: AutoCountdownUiState,
) {
    val labelPrefix = if (countdown.isSignalLockedForMinute) "NEXT" else "WATCHING"
    val targetTime = formatTimeHms(countdown.nextSignalAtMillis)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 4.dp)
            .testTag("auto_countdown_bar"),
        shape = RoundedCornerShape(8.dp),
        color = QxNavyCard,
        border = BorderStroke(1.dp, QxBorderSubtle),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 9.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (countdown.isSignalLockedForMinute) QxTextSecondary else QxCyan),
                )
                Text(
                    text = "$labelPrefix ${countdown.timeframe.shortLabel} • $targetTime",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Medium,
                    fontSize = 10.sp,
                    color = QxTextSecondary,
                )
            }
            Text(
                text = formatCompactCountdown(countdown.secondsUntilSignal),
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                color = QxCyan,
            )
        }
    }
}

@Composable
private fun GeminiOverlayStatusBar(
    isGeminiEnabled: Boolean,
    geminiStatusText: String,
) {
    val isOpenRouterLine = geminiStatusText.startsWith("OPENROUTER •")
    val isUnifiedAiLine = geminiStatusText.startsWith("AI:")
    val isActiveLine = isGeminiEnabled || isOpenRouterLine || isUnifiedAiLine

    val isWarningStatus = isActiveLine && AiProviderStatusFormatter.isWarningStatusText(geminiStatusText)
    val accent = when {
        !isActiveLine -> QxTextMuted
        isWarningStatus -> QxAmber
        else -> QxCyan
    }

    val (prefix, detail) = when {
        isUnifiedAiLine -> "AI:" to geminiStatusText.removePrefix("AI:").trim()
        isOpenRouterLine -> "OPENROUTER" to "• ${geminiStatusText.removePrefix("OPENROUTER •").trim()}"
        isGeminiEnabled -> "GEMINI: ON" to "• $geminiStatusText"
        else -> "GEMINI: OFF" to "• Local only"
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 3.dp)
            .testTag("gemini_overlay_status"),
        shape = RoundedCornerShape(8.dp),
        color = QxNavyCard,
        border = BorderStroke(
            width = 1.dp,
            color = if (isActiveLine) accent.copy(alpha = 0.45f) else QxBorderSubtle,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 9.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(accent),
            )
            Text(
                text = prefix,
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 9.sp,
                color = accent,
                maxLines = 1,
            )
            Text(
                text = detail,
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Medium,
                fontSize = 9.sp,
                color = if (isWarningStatus) QxAmber else QxTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun IndicatorOverlayStatusBar(
    indicatorSummary: String,
) {
    val isCollecting = indicatorSummary.startsWith("Indicators: collecting", ignoreCase = true)
    val accent = if (isCollecting) QxTextMuted else QxGreen
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 2.dp)
            .testTag("overlay_indicator_status"),
        shape = RoundedCornerShape(8.dp),
        color = QxNavyCard,
        border = BorderStroke(
            width = 1.dp,
            color = if (isCollecting) QxBorderSubtle else QxGreen.copy(alpha = 0.35f),
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 9.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(accent),
            )
            Text(
                text = indicatorSummary,
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Medium,
                fontSize = 9.sp,
                color = if (isCollecting) QxTextMuted else QxTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

private fun formatCompactCountdown(seconds: Int): String {
    val safe = seconds.coerceAtLeast(0)
    return if (safe >= 60) {
        val m = safe / 60
        val s = safe % 60
        String.format(Locale.US, "%d:%02d", m, s)
    } else {
        "${safe}s"
    }
}

@Composable
private fun OverlayIdleView(
    previousSignal: SignalResult?,
    onPredict: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Screen Chart Scanner",
                    fontFamily = SpaceGroteskFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    color = QxTextPrimary,
                )
                Text(
                    text = "Auto-detects pair + candles on Quotex",
                    style = MaterialTheme.typography.bodyMedium,
                    fontSize = 11.sp,
                    color = QxTextSecondary,
                )
            }
            Surface(
                color = QxCyan.copy(alpha = 0.14f),
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, QxCyan.copy(alpha = 0.4f)),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Screenshot,
                    contentDescription = null,
                    tint = QxCyan,
                    modifier = Modifier.padding(6.dp).size(18.dp),
                )
            }
        }

        if (previousSignal != null) {
            val prevColor = directionColor(previousSignal.direction)
            Surface(
                color = QxNavyCard,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, QxBorderSubtle),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = previousSignal.detectedPairLabel,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 11.sp,
                        color = QxTextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (previousSignal.source != AnalysisSource.UNAVAILABLE) {
                            "${previousSignal.direction.name} ${previousSignal.confidencePercent}%"
                        } else {
                            "WAIT"
                        },
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        color = prevColor,
                    )
                }
            }
        }

        Button(
            onClick = onPredict,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .testTag("overlay_predict_button"),
            shape = RoundedCornerShape(14.dp),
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
                            colors = listOf(QxCyan, QxGreen),
                        ),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Bolt,
                        contentDescription = null,
                        tint = QxNavyDeep,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "PREDICT",
                        fontFamily = SpaceGroteskFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        letterSpacing = 1.sp,
                        color = QxNavyDeep,
                    )
                }
            }
        }
    }
}

@Composable
private fun OverlayScanningView(
    stepIndex: Int,
    isScreenMode: Boolean,
) {
    val infiniteTransition = rememberInfiniteTransition(label = "radar_scan")
    val sweepAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "sweep_angle",
    )
    val barProgress by infiniteTransition.animateFloat(
        initialValue = 0.0f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "bar_progress",
    )

    val stepLabel = when {
        isScreenMode && stepIndex == 0 -> "Reading pair name on screen via OCR..."
        isScreenMode && stepIndex == 1 -> "Detecting green/red chart candles..."
        isScreenMode -> "Evaluating trend, zone & screen signal..."
        stepIndex == 0 -> "Checking screen chart capture..."
        stepIndex == 1 -> "Fetching fallback live candles (EURJPY=X)..."
        else -> "Computing EMA 9/20/50, RSI(14) & S/R..."
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .testTag("overlay_scanning_view"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier.size(72.dp),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val radius = size.minDimension / 2f - 4.dp.toPx()
                val center = Offset(size.width / 2f, size.height / 2f)
                drawCircle(
                    color = QxBorderSubtle,
                    radius = radius,
                    center = center,
                    style = Stroke(width = 2.dp.toPx()),
                )
                drawCircle(
                    color = QxCyan.copy(alpha = 0.2f),
                    radius = radius * 0.62f,
                    center = center,
                    style = Stroke(width = 1.dp.toPx()),
                )
                drawArc(
                    brush = Brush.sweepGradient(
                        colors = listOf(Color.Transparent, QxCyan, QxGreen),
                        center = center,
                    ),
                    startAngle = sweepAngle,
                    sweepAngle = 140f,
                    useCenter = false,
                    style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round),
                )
            }
            Text(
                text = if (isScreenMode) "OCR" else "QX",
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                color = QxCyan,
            )
        }

        Text(
            text = "SCANNING MARKET...",
            fontFamily = SpaceGroteskFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 15.sp,
            letterSpacing = 1.2.sp,
            color = QxCyan,
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(QxNavyCard),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.35f + (barProgress * 0.65f))
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(Brush.horizontalGradient(listOf(QxCyan, QxGreen))),
            )
        }

        Text(
            text = stepLabel,
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 11.sp,
            color = QxTextSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun OverlayResultView(
    signal: SignalResult,
    onScanAgain: () -> Unit,
) {
    val accentColor = directionColor(signal.direction)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("overlay_result_view"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val badgeColor = when (signal.source) {
            AnalysisSource.SCREEN_ANALYSIS -> QxCyan
            AnalysisSource.LIVE_DATA -> QxGreen
            AnalysisSource.UNAVAILABLE -> QxRed
        }
        val badgeText = when (signal.source) {
            AnalysisSource.SCREEN_ANALYSIS -> "SCREEN ANALYSIS"
            AnalysisSource.LIVE_DATA -> "LIVE DATA"
            AnalysisSource.UNAVAILABLE -> "NO LIVE DATA"
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                color = badgeColor.copy(alpha = 0.14f),
                shape = RoundedCornerShape(6.dp),
                border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.55f)),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(badgeColor),
                    )
                    Text(
                        text = badgeText,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.sp,
                        color = badgeColor,
                        modifier = Modifier.testTag("signal_source_badge"),
                    )
                }
            }

            if (signal.lastCandleTimeSec != null && signal.lastCandlePrice != null) {
                Text(
                    text = "${formatTimeHm(signal.lastCandleTimeSec * 1000L)} • ${SignalAnalyzer.formatPrice(signal.lastCandlePrice)}",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                    color = QxTextSecondary,
                )
            } else if (signal.source == AnalysisSource.SCREEN_ANALYSIS) {
                Text(
                    text = "ON-DEVICE CHART",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                    color = QxTextSecondary,
                )
            }
        }

        // Detected Pair Pill (always explicitly shown)
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("detected_pair_banner"),
            shape = RoundedCornerShape(10.dp),
            color = QxNavyCard,
            border = BorderStroke(1.dp, QxCyan.copy(alpha = 0.35f)),
        ) {
            Text(
                text = "PAIR: ${signal.detectedPairLabel}",
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                color = if (signal.detectedPairLabel.startsWith("Unknown")) QxAmber else QxTextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            )
        }

        if (signal.screenFailureReason == null) { Surface(modifier = Modifier.fillMaxWidth().testTag("current_price_banner"), shape = RoundedCornerShape(10.dp), color = QxNavyCard, border = BorderStroke(1.dp, QxCyan.copy(alpha = 0.35f))) { Text(text = "PRICE: " + (signal.currentPriceLabel ?: signal.lastCandlePrice?.toString() ?: "--"), fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = if (signal.currentPriceLabel == null && signal.lastCandlePrice == null) QxAmber else QxTextPrimary, maxLines = 1, modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) } }
        // Matched Pattern Banner (always explicitly shown for screen analysis)
        val patternName = signal.matchedPatternName ?: if (signal.source == AnalysisSource.SCREEN_ANALYSIS) "None matched" else null
        if (patternName != null) {
            val isMatched = patternName != "None matched"
            val patternColor = if (isMatched) QxCyan else QxTextSecondary
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("matched_pattern_banner"),
                shape = RoundedCornerShape(10.dp),
                color = if (isMatched) QxCyan.copy(alpha = 0.12f) else QxNavyCard,
                border = BorderStroke(1.dp, if (isMatched) QxCyan.copy(alpha = 0.5f) else QxBorderSubtle),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = if (isMatched) Icons.Rounded.Bolt else Icons.Rounded.HourglassEmpty,
                        contentDescription = null,
                        tint = patternColor,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = "PATTERN: $patternName",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        color = patternColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // Proximity Warning Banner (e.g. Near resistance / Near support)
        signal.proximityWarning?.let { warningText ->
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("proximity_warning_banner"),
                shape = RoundedCornerShape(10.dp),
                color = QxAmber.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, QxAmber.copy(alpha = 0.65f)),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = QxAmber,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = warningText,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Medium,
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        color = QxAmber,
                    )
                }
            }
        }

        // Explicit screen failure banner when falling back to live data
        signal.screenFailureReason?.let { failureReason ->
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("screen_failure_banner"),
                shape = RoundedCornerShape(10.dp),
                color = QxAmber.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, QxAmber.copy(alpha = 0.55f)),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = QxAmber,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = failureReason,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        color = QxAmber,
                    )
                }
            }
        }

        // Big Signal Direction Banner
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = accentColor.copy(alpha = 0.13f),
            border = BorderStroke(1.5.dp, accentColor.copy(alpha = 0.7f)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(accentColor.copy(alpha = 0.22f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = when (signal.direction) {
                                SignalDirection.CALL -> Icons.Rounded.ArrowUpward
                                SignalDirection.PUT -> Icons.Rounded.ArrowDownward
                                SignalDirection.WAIT -> Icons.Rounded.HourglassEmpty
                            },
                            contentDescription = signal.direction.name,
                            tint = accentColor,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                    Column {
                        Text(
                            text = signal.direction.name,
                            fontFamily = SpaceGroteskFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 24.sp,
                            color = accentColor,
                            modifier = Modifier.testTag("signal_direction_text"),
                        )
                        Text(
                            text = signal.detectedPairLabel,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = QxTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = if (signal.source != AnalysisSource.UNAVAILABLE && signal.confidencePercent > 0) {
                            "${signal.confidencePercent}%"
                        } else {
                            "--%"
                        },
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 22.sp,
                        color = accentColor,
                    )
                    Text(
                        text = "CONFIDENCE",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 9.sp,
                        color = QxTextSecondary,
                    )
                }
            }
        }

        // Short Auto Mode / Momentum Reason Pill
        signal.shortReason?.takeIf { it.isNotBlank() }?.let { shortText ->
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("short_reason_banner"),
                shape = RoundedCornerShape(10.dp),
                color = accentColor.copy(alpha = 0.09f),
                border = BorderStroke(1.dp, accentColor.copy(alpha = 0.35f)),
            ) {
                Text(
                    text = "REASON: $shortText",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = QxTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                )
            }
        }

        // Timing Grid
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = QxNavyCard,
            border = BorderStroke(1.dp, QxBorderSubtle),
        ) {
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    TimingCell(
                        label = "SIGNAL TIME",
                        value = formatTimeHms(signal.signalTimeMillis),
                        valueColor = QxTextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    TimingCell(
                        label = "ENTER AT",
                        value = formatTimeHms(signal.enterAtMillis),
                        valueColor = QxCyan,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(modifier = Modifier.fillMaxWidth()) {
                    TimingCell(
                        label = "EXPIRY",
                        value = signal.expiryLabel,
                        valueColor = QxTextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    TimingCell(
                        label = "ENDS AT",
                        value = formatTimeHms(signal.endsAtMillis),
                        valueColor = QxTextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // Screen chart detected candle sequence & zone summary
        signal.detectedCandleSequence?.let { seq ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = QxNavyCard,
                border = BorderStroke(1.dp, QxBorderSubtle),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = "CANDLES: $seq",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        color = QxCyan,
                    )
                    signal.chartZoneSummary?.let { zone ->
                        Text(
                            text = zone,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = QxTextSecondary,
                        )
                    }
                }
            }
        }

        // Indicator telemetry row if live fallback was used
        signal.indicators?.let { ind ->
            Text(
                text = "EMA9 ${SignalAnalyzer.formatPrice(ind.ema9)}  •  EMA20 ${SignalAnalyzer.formatPrice(ind.ema20)}  •  RSI ${String.format(Locale.US, "%.1f", ind.rsi14)}",
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 10.sp,
                color = QxTextMuted,
            )
        }

        // Decision reasons / Failed reasons + compact v1.9 ordered Bengali checks
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (signal.checkReasonsBn.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bengali_check_reasons_list"),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    signal.checkReasonsBn.forEach { lineBn ->
                        val isUnavailable = lineBn.contains("দেখা যাচ্ছে না")
                        Text(
                            text = lineBn,
                            fontSize = 10.sp,
                            lineHeight = 13.sp,
                            color = if (isUnavailable) QxTextMuted else QxTextPrimary,
                        )
                    }
                }
            }
            if (signal.direction == SignalDirection.WAIT) {
                Text(
                    text = "GATE CHECKS FAILED",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                    color = QxAmber,
                )
                signal.failedReasons.forEach { reason ->
                    ReasonRow(text = reason, isPass = false)
                }
                if (signal.reasons.isNotEmpty()) {
                    signal.reasons.forEach { reason ->
                        ReasonRow(text = reason, isPass = true)
                    }
                }
            } else {
                Text(
                    text = "DECISION REASONS",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                    color = accentColor,
                )
                signal.reasons.forEach { reason ->
                    ReasonRow(text = reason, isPass = true)
                }
                signal.failedReasons.forEach { caution ->
                    ReasonRow(text = "Note: $caution", isPass = false)
                }
            }
        }

        OutlinedButton(
            onClick = onScanAgain,
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .testTag("overlay_scan_again_button"),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, QxCyan.copy(alpha = 0.7f)),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = QxCyan.copy(alpha = 0.08f),
                contentColor = QxCyan,
            ),
        ) {
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Scan again",
                fontFamily = SpaceGroteskFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
            )
        }
    }
}

@Composable
private fun TimingCell(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(
            text = label,
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 9.sp,
            color = QxTextMuted,
        )
        Text(
            text = value,
            fontFamily = JetBrainsMonoFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp,
            color = valueColor,
        )
    }
}

@Composable
private fun ReasonRow(
    text: String,
    isPass: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = if (isPass) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = if (isPass) QxGreen else QxAmber,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(13.dp),
        )
        Text(
            text = text,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            color = if (isPass) QxTextPrimary else QxTextSecondary,
        )
    }
}

@Composable
private fun OverlayNoChartView(
    state: BubbleScanState.NoChart,
    onRetry: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("overlay_no_chart_view"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(60.dp)
                .clip(CircleShape)
                .background(QxAmber.copy(alpha = 0.16f))
                .border(1.5.dp, QxAmber.copy(alpha = 0.6f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = QxAmber,
                modifier = Modifier.size(30.dp),
            )
        }

        Text(
            text = state.title,
            fontFamily = SpaceGroteskFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp,
            letterSpacing = 1.sp,
            color = QxAmber,
            modifier = Modifier.testTag("no_chart_title"),
        )

        state.detectedPairLabel?.let { pair ->
            Surface(
                color = QxNavyCard,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, QxBorderSubtle),
            ) {
                Text(
                    text = "PAIR: $pair",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 11.sp,
                    color = QxCyan,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = QxNavyCard,
            border = BorderStroke(1.dp, QxBorderSubtle),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = state.messageBn,
                    fontFamily = SpaceGroteskFontFamily,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = QxTextPrimary,
                )
                Text(
                    text = state.messageEn,
                    fontFamily = SpaceGroteskFontFamily,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = QxTextSecondary,
                )
            }
        }

        Button(
            onClick = onRetry,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("no_chart_retry_button"),
            shape = RoundedCornerShape(12.dp),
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
                            colors = listOf(QxCyan, QxGreen),
                        ),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = QxNavyDeep,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "SCAN AGAIN",
                        fontFamily = SpaceGroteskFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        letterSpacing = 1.sp,
                        color = QxNavyDeep,
                    )
                }
            }
        }
    }
}

private fun directionColor(direction: SignalDirection): Color = when (direction) {
    SignalDirection.CALL -> QxGreen
    SignalDirection.PUT -> QxRed
    SignalDirection.WAIT -> QxAmber
}

private fun formatTimeHms(millis: Long): String {
    val formatter = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    return formatter.format(Date(millis))
}

private fun formatTimeHm(millis: Long): String {
    val formatter = SimpleDateFormat("HH:mm", Locale.getDefault())
    return formatter.format(Date(millis))
}
