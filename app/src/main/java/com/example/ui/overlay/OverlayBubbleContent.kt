package com.example.ui.overlay

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Refresh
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.example.model.AnalysisSource
import com.example.model.BubbleScanState
import com.example.model.SignalDirection
import com.example.model.SignalResult
import com.example.model.TradingPair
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
    selectedPair: TradingPair,
    scanState: BubbleScanState,
    lastSignal: SignalResult?,
    onBubbleTap: () -> Unit,
    onMinimize: () -> Unit,
    onCloseService: () -> Unit,
    onSelectPair: (TradingPair) -> Unit,
    onPredict: () -> Unit,
) {
    QXSignalBubbleTheme {
        if (!isExpanded) {
            CollapsedBubbleView(
                lastSignal = lastSignal,
                isScanning = scanState is BubbleScanState.Scanning,
                onTap = onBubbleTap,
            )
        } else {
            ExpandedSignalCard(
                selectedPair = selectedPair,
                scanState = scanState,
                lastSignal = lastSignal,
                onMinimize = onMinimize,
                onCloseService = onCloseService,
                onSelectPair = onSelectPair,
                onPredict = onPredict,
            )
        }
    }
}

@Composable
private fun CollapsedBubbleView(
    lastSignal: SignalResult?,
    isScanning: Boolean,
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

    val ringColor = when {
        isScanning -> QxCyan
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
                        lastSignal?.direction == SignalDirection.CALL -> "CALL"
                        lastSignal?.direction == SignalDirection.PUT -> "PUT"
                        lastSignal?.direction == SignalDirection.WAIT -> "WAIT"
                        else -> "LIVE"
                    },
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 8.sp,
                    color = ringColor,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExpandedSignalCard(
    selectedPair: TradingPair,
    scanState: BubbleScanState,
    lastSignal: SignalResult?,
    onMinimize: () -> Unit,
    onCloseService: () -> Unit,
    onSelectPair: (TradingPair) -> Unit,
    onPredict: () -> Unit,
) {
    var showPairPicker by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .width(300.dp)
            .heightIn(max = 500.dp)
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
                        text = "QX",
                        fontFamily = SpaceGroteskFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        color = QxCyan,
                    )
                    // Compact Pair Selector Pill
                    Surface(
                        modifier = Modifier
                            .testTag("overlay_pair_selector")
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = scanState !is BubbleScanState.Scanning) {
                                showPairPicker = !showPairPicker
                            },
                        color = QxNavyElevated,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, QxBorderSubtle),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = selectedPair.displayName,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                color = QxTextPrimary,
                            )
                            Icon(
                                imageVector = Icons.Rounded.ArrowDropDown,
                                contentDescription = "Change pair",
                                tint = QxCyan,
                                modifier = Modifier.size(16.dp),
                            )
                        }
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

            // Expandable inline pair picker inside overlay card
            AnimatedVisibility(visible = showPairPicker && scanState !is BubbleScanState.Scanning) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(QxNavyDeep.copy(alpha = 0.7f))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = "SELECT PAIR",
                        style = MaterialTheme.typography.labelSmall,
                        color = QxTextSecondary,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        TradingPair.entries.forEach { pair ->
                            val isSelected = pair == selectedPair
                            Surface(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        onSelectPair(pair)
                                        showPairPicker = false
                                    },
                                color = if (isSelected) QxCyan.copy(alpha = 0.18f) else QxNavyCard,
                                border = BorderStroke(
                                    1.dp,
                                    if (isSelected) QxCyan else QxBorderSubtle,
                                ),
                                shape = RoundedCornerShape(8.dp),
                            ) {
                                Text(
                                    text = pair.displayName,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    fontSize = 11.sp,
                                    color = if (isSelected) QxCyan else QxTextSecondary,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }
            }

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
                                pair = selectedPair,
                                previousSignal = lastSignal?.takeIf { it.pair == selectedPair },
                                onPredict = {
                                    showPairPicker = false
                                    onPredict()
                                },
                            )
                        }
                        is BubbleScanState.Scanning -> {
                            OverlayScanningView(
                                pair = state.pair,
                                stepIndex = state.stepIndex,
                                isScreenMode = state.isScreenMode,
                            )
                        }
                        is BubbleScanState.Result -> {
                            OverlayResultView(
                                signal = state.signal,
                                onScanAgain = {
                                    showPairPicker = false
                                    onPredict()
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OverlayIdleView(
    pair: TradingPair,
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
            Column {
                Text(
                    text = pair.displayName,
                    fontFamily = SpaceGroteskFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 20.sp,
                    color = QxTextPrimary,
                )
                Text(
                    text = "1m Closed Candles • EMA + RSI + S/R",
                    style = MaterialTheme.typography.bodyMedium,
                    fontSize = 11.sp,
                    color = QxTextSecondary,
                )
            }
            Surface(
                color = QxCyan.copy(alpha = 0.14f),
                shape = RoundedCornerShape(6.dp),
                border = BorderStroke(1.dp, QxCyan.copy(alpha = 0.4f)),
            ) {
                Text(
                    text = "1M",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = QxCyan,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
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
                        text = "Last scan (${formatTimeHms(previousSignal.signalTimeMillis)})",
                        style = MaterialTheme.typography.labelSmall,
                        color = QxTextSecondary,
                    )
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
    pair: TradingPair,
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
        isScreenMode && stepIndex == 0 -> "Detecting green/red chart candles..."
        isScreenMode && stepIndex == 1 -> "Clustering candle columns & trend..."
        isScreenMode -> "Evaluating zone & screen signal..."
        stepIndex == 0 -> "Checking screen chart & live feed..."
        stepIndex == 1 -> "Fetching live 1m candles (${pair.yahooSymbol})..."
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
                text = pair.displayName.take(3),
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

        // Neon animated laser progress track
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
        // Source badge + last candle / chart zone summary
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
                    text = "${formatTimeHm(signal.lastCandleTimeSec * 1000L)} • ${signal.pair.formatPrice(signal.lastCandlePrice)}",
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
                            text = signal.pair.displayName,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 11.sp,
                            color = QxTextSecondary,
                        )
                    }
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = if (signal.source != AnalysisSource.UNAVAILABLE) {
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

        // Indicator telemetry row if available
        signal.indicators?.let { ind ->
            Text(
                text = "EMA9 ${signal.pair.formatPrice(ind.ema9)}  •  EMA20 ${signal.pair.formatPrice(ind.ema20)}  •  RSI ${String.format(Locale.US, "%.1f", ind.rsi14)}",
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 10.sp,
                color = QxTextMuted,
            )
        }

        // Decision reasons / Failed reasons
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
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

        // Scan again button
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
