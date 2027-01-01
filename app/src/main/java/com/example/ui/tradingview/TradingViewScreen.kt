package com.example.ui.tradingview

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Analytics
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CandlestickChart
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.data.SignalHistoryEntry
import com.example.data.SignalHistoryOrigin
import com.example.data.SignalOutcomeMark
import com.example.domain.AdxRegime
import com.example.domain.AdxState
import com.example.domain.TradingViewAnalysisResult
import com.example.domain.TradingViewMessages
import com.example.domain.TradingViewPair
import com.example.domain.TradingViewTradeOutcome
import com.example.domain.TradingViewUrls
import com.example.domain.bengaliLabel
import com.example.domain.formatForexPrice
import com.example.model.CandleTimeframe
import com.example.model.SignalDirection
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.QxAmber
import com.example.ui.theme.QxBorderSubtle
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
fun TradingViewScreen(
    uiState: TradingViewUiState,
    historyEntries: List<SignalHistoryEntry>,
    onSelectPair: (TradingViewPair) -> Unit,
    onSelectTimeframe: (CandleTimeframe) -> Unit,
    onAnalyzeClick: () -> Unit,
    onChartError: () -> Unit,
    onClearChartError: () -> Unit,
    onDismissResultBanner: () -> Unit,
    onRetryPendingResult: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tvHistory = remember(historyEntries) {
        historyEntries.filter { it.origin == SignalHistoryOrigin.TRADING_VIEW }
    }
    var reloadNonce by remember { mutableIntStateOf(0) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(QxNavyDeep)
            .drawBehind {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(QxAmber.copy(alpha = 0.14f), Color.Transparent),
                        center = Offset(size.width * 0.85f, size.height * 0.08f),
                        radius = size.width * 0.72f,
                    ),
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(QxAmber.copy(alpha = 0.06f), Color.Transparent),
                        center = Offset(size.width * 0.15f, size.height * 0.65f),
                        radius = size.width * 0.65f,
                    ),
                )
            },
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            TradingViewHeader(
                selectedPair = uiState.selectedPair,
                selectedTimeframe = uiState.selectedTimeframe,
            )

            AnimatedVisibility(visible = !uiState.activeResultBannerBn.isNullOrBlank()) {
                ResultAnnouncementBanner(
                    messageBn = uiState.activeResultBannerBn.orEmpty(),
                    outcome = uiState.activeResultOutcome,
                    onDismiss = onDismissResultBanner,
                )
            }

            PairSelectorCard(
                selectedPair = uiState.selectedPair,
                onSelectPair = onSelectPair,
            )

            TimeframeSelectorCard(
                selectedTimeframe = uiState.selectedTimeframe,
                onSelectTimeframe = onSelectTimeframe,
            )

            TradingViewChartCard(
                pair = uiState.selectedPair,
                timeframe = uiState.selectedTimeframe,
                reloadNonce = reloadNonce,
                chartErrorBn = uiState.chartLoadErrorBn,
                onChartError = onChartError,
                onRetryChart = {
                    onClearChartError()
                    reloadNonce++
                },
            )

            Button(
                onClick = onAnalyzeClick,
                enabled = !uiState.isAnalyzing,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .testTag("tv_analyze_button"),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = QxAmber,
                    contentColor = QxNavyDeep,
                    disabledContainerColor = QxAmber.copy(alpha = 0.45f),
                    disabledContentColor = QxNavyDeep.copy(alpha = 0.7f),
                ),
            ) {
                if (uiState.isAnalyzing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = QxNavyDeep,
                        strokeWidth = 2.5.dp,
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "বিশ্লেষণ করা হচ্ছে...",
                        fontFamily = SpaceGroteskFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Analytics,
                        contentDescription = "বিশ্লেষণ করুন",
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "বিশ্লেষণ করুন",
                        fontFamily = SpaceGroteskFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                    )
                }
            }

            AnimatedVisibility(visible = !uiState.entryOpenRetryNoticeBn.isNullOrBlank()) {
                NoticeCard(
                    textBn = uiState.entryOpenRetryNoticeBn.orEmpty(),
                    accent = QxAmber,
                )
            }

            AnimatedVisibility(visible = !uiState.analysisErrorBn.isNullOrBlank()) {
                NoticeCard(
                    textBn = uiState.analysisErrorBn.orEmpty(),
                    accent = QxRed,
                    modifier = Modifier.testTag("tv_analysis_error"),
                )
            }

            uiState.analysisResult?.let { result ->
                TradingViewAnalysisCard(
                    result = result,
                    isCheckingResult = result.historyEntryId != null &&
                        uiState.checkingEntryIds.contains(result.historyEntryId),
                    onRetryResult = {
                        result.historyEntryId?.let(onRetryPendingResult)
                    },
                )
            }

            TradingViewHistoryCard(
                entries = tvHistory,
                checkingEntryIds = uiState.checkingEntryIds,
                onRetryPendingResult = onRetryPendingResult,
            )

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = QxNavyElevated.copy(alpha = 0.6f),
                border = BorderStroke(1.dp, QxBorderSubtle),
            ) {
                Text(
                    text = "তথ্যসূত্র: ফ্রি TradingView চার্ট ও বাস্তব Yahoo Finance ফরেক্স OHLC ডেটা। কোনো এআই বা পেইড এপিআই কী ব্যবহৃত হয় না।",
                    style = MaterialTheme.typography.bodySmall,
                    color = QxTextSecondary,
                    modifier = Modifier.padding(12.dp),
                    lineHeight = 17.sp,
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@Composable
private fun TradingViewHeader(
    selectedPair: TradingViewPair,
    selectedTimeframe: CandleTimeframe,
) {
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
                            colors = listOf(QxAmber.copy(alpha = 0.25f), QxAmber.copy(alpha = 0.08f)),
                        ),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.CandlestickChart,
                    contentDescription = "ট্রেডিংভিউ চার্ট",
                    tint = QxAmber,
                    modifier = Modifier.size(28.dp),
                )
            }
            Column {
                Text(
                    text = "ট্রেডিংভিউ",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = QxTextPrimary,
                )
                Text(
                    text = "বাস্তব ফরেক্স চার্ট ও v1.16 কনফ্লুয়েন্স",
                    style = MaterialTheme.typography.bodySmall,
                    color = QxTextSecondary,
                )
            }
        }

        Surface(
            color = QxAmber.copy(alpha = 0.14f),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, QxAmber.copy(alpha = 0.55f)),
        ) {
            Text(
                text = "${selectedPair.displaySymbol} • ${selectedTimeframe.shortLabel}",
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                color = QxAmber,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun ResultAnnouncementBanner(
    messageBn: String,
    outcome: TradingViewTradeOutcome,
    onDismiss: () -> Unit,
) {
    val accent = when (outcome) {
        TradingViewTradeOutcome.WIN -> QxGreen
        TradingViewTradeOutcome.LOSS -> QxRed
        TradingViewTradeOutcome.DRAW -> QxAmber
        TradingViewTradeOutcome.NONE -> QxAmber
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("tv_result_banner"),
        shape = RoundedCornerShape(14.dp),
        color = accent.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.65f)),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = if (outcome == TradingViewTradeOutcome.WIN) {
                    Icons.Rounded.CheckCircle
                } else {
                    Icons.Rounded.WarningAmber
                },
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = messageBn,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = QxTextPrimary,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("tv_dismiss_banner_button"),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "বার্তা বন্ধ করুন",
                    tint = QxTextSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun PairSelectorCard(
    selectedPair: TradingViewPair,
    onSelectPair: (TradingViewPair) -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("tv_pair_selector_card"),
        shape = RoundedCornerShape(16.dp),
        color = QxNavySurface,
        border = BorderStroke(1.dp, QxBorderSubtle),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "পেয়ার নির্বাচন করুন",
                    style = MaterialTheme.typography.titleSmall,
                    color = QxTextPrimary,
                )
                Text(
                    text = "১০টি ফরেক্স পেয়ার",
                    style = MaterialTheme.typography.labelSmall,
                    color = QxAmber,
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TradingViewPair.entries.forEach { pair ->
                    val isSelected = pair == selectedPair
                    Box(
                        modifier = Modifier
                            .height(48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .testTag("tv_pair_${pair.name}")
                            .clickable { onSelectPair(pair) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) QxAmber.copy(alpha = 0.2f) else QxNavyCard,
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) QxAmber else QxBorderSubtle,
                            ),
                        ) {
                            Text(
                                text = pair.displaySymbol,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                color = if (isSelected) QxAmber else QxTextSecondary,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TimeframeSelectorCard(
    selectedTimeframe: CandleTimeframe,
    onSelectTimeframe: (CandleTimeframe) -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("tv_timeframe_selector_card"),
        shape = RoundedCornerShape(16.dp),
        color = QxNavySurface,
        border = BorderStroke(1.dp, QxBorderSubtle),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "টাইমফ্রেম নির্বাচন করুন",
                style = MaterialTheme.typography.titleSmall,
                color = QxTextPrimary,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CandleTimeframe.entries.forEach { tf ->
                    val isSelected = tf == selectedTimeframe
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .testTag("tv_tf_${tf.shortLabel}")
                            .clickable { onSelectTimeframe(tf) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) QxAmber.copy(alpha = 0.2f) else QxNavyCard,
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) QxAmber else QxBorderSubtle,
                            ),
                        ) {
                            Column(
                                modifier = Modifier.padding(vertical = 7.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    text = tf.bengaliLabel(),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    color = if (isSelected) QxAmber else QxTextPrimary,
                                )
                                Text(
                                    text = tf.shortLabel,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = if (isSelected) QxAmber.copy(alpha = 0.9f) else QxTextMuted,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun TradingViewChartCard(
    pair: TradingViewPair,
    timeframe: CandleTimeframe,
    reloadNonce: Int,
    chartErrorBn: String?,
    onChartError: () -> Unit,
    onRetryChart: () -> Unit,
) {
    val widgetUrl = remember(pair, timeframe) {
        TradingViewUrls.widgetEmbedUrl(pair, timeframe)
    }
    val webViewHolder = remember { arrayOfNulls<WebView>(1) }

    DisposableEffect(Unit) {
        onDispose {
            webViewHolder[0]?.apply {
                stopLoading()
                destroy()
            }
            webViewHolder[0] = null
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("tv_chart_card"),
        shape = RoundedCornerShape(16.dp),
        color = QxNavySurface,
        border = BorderStroke(1.dp, QxBorderSubtle),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "লাইভ চার্ট • ${pair.tvSymbol}",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = QxAmber,
                )
                IconButton(
                    onClick = onRetryChart,
                    modifier = Modifier.testTag("tv_reload_chart_button"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "চার্ট রিলোড করুন",
                        tint = QxTextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(300.dp)
                    .background(QxNavyDeep),
                contentAlignment = Alignment.Center,
            ) {
                if (chartErrorBn == null) {
                    AndroidView(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("tv_chart_webview"),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                setBackgroundColor(AndroidColor.parseColor("#070B14"))
                                settings.apply {
                                    javaScriptEnabled = true
                                    domStorageEnabled = true
                                    loadsImagesAutomatically = true
                                    cacheMode = WebSettings.LOAD_DEFAULT
                                    useWideViewPort = true
                                    loadWithOverviewMode = true
                                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun onReceivedError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        error: WebResourceError?,
                                    ) {
                                        if (request?.isForMainFrame == true) {
                                            onChartError()
                                        }
                                    }

                                    override fun onReceivedHttpError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        errorResponse: WebResourceResponse?,
                                    ) {
                                        if (request?.isForMainFrame == true &&
                                            (errorResponse?.statusCode ?: 0) >= 400
                                        ) {
                                            onChartError()
                                        }
                                    }
                                }
                                tag = "$widgetUrl#$reloadNonce"
                                loadUrl(widgetUrl)
                                webViewHolder[0] = this
                            }
                        },
                        update = { wv ->
                            webViewHolder[0] = wv
                            val nextTag = "$widgetUrl#$reloadNonce"
                            if (wv.tag != nextTag) {
                                wv.tag = nextTag
                                wv.loadUrl(widgetUrl)
                            }
                        },
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .padding(20.dp)
                            .testTag("tv_chart_error_state"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = QxAmber,
                            modifier = Modifier.size(32.dp),
                        )
                        Text(
                            text = chartErrorBn,
                            style = MaterialTheme.typography.bodyMedium,
                            color = QxTextPrimary,
                            textAlign = TextAlign.Center,
                        )
                        OutlinedButton(
                            onClick = onRetryChart,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("tv_retry_chart_button"),
                            border = BorderStroke(1.dp, QxAmber),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = QxAmber),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("আবার চেষ্টা করুন")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NoticeCard(
    textBn: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = accent.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = textBn,
                style = MaterialTheme.typography.bodyMedium,
                color = QxTextPrimary,
            )
        }
    }
}

@Composable
private fun TradingViewAnalysisCard(
    result: TradingViewAnalysisResult,
    isCheckingResult: Boolean,
    onRetryResult: () -> Unit,
) {
    val accent = when (result.direction) {
        SignalDirection.CALL -> QxGreen
        SignalDirection.PUT -> QxRed
        SignalDirection.WAIT -> QxAmber
    }

    val adxDisplay = when (val adx = result.adxState) {
        is AdxState.Available -> {
            val tag = when (adx.regime) {
                AdxRegime.STRONG -> "শক্তিশালী"
                AdxRegime.MEDIUM -> "মাঝারি সতর্কতা"
                AdxRegime.SIDEWAYS -> "দুর্বল"
            }
            "${formatOneDecimal(adx.value)} ($tag)"
        }
        is AdxState.InsufficientCandles -> "অপর্যাপ্ত (${adx.barCount}/28)"
        is AdxState.Unavailable -> "পাওয়া যায়নি"
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("tv_analysis_result_card"),
        shape = RoundedCornerShape(18.dp),
        color = QxNavySurface,
        border = BorderStroke(1.5.dp, accent.copy(alpha = 0.65f)),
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
                    text = "${result.pair.displaySymbol} • ${result.timeframe.bengaliLabel()} (${result.timeframe.shortLabel})",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    color = QxAmber,
                )
                Text(
                    text = "স্কোর: ${result.scoreDisplay}",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = QxTextPrimary,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = when (result.direction) {
                            SignalDirection.CALL -> Icons.Rounded.ArrowUpward
                            SignalDirection.PUT -> Icons.Rounded.ArrowDownward
                            SignalDirection.WAIT -> Icons.Rounded.HourglassEmpty
                        },
                        contentDescription = result.directionLabelBn,
                        tint = accent,
                        modifier = Modifier.size(26.dp),
                    )
                }
                Column {
                    Text(
                        text = result.directionLabelBn,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = accent,
                    )
                    Text(
                        text = "বন্ধ ক্যান্ডেল: ${result.closedCandleCount}টি",
                        style = MaterialTheme.typography.bodySmall,
                        color = QxTextSecondary,
                    )
                }
            }

            HorizontalDivider(color = QxBorderSubtle)

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                MetricRow("EMA 9", formatForexPrice(result.ema9, result.pair))
                MetricRow("EMA 21", formatForexPrice(result.ema21, result.pair))
                MetricRow("RSI (14)", result.rsi14?.let { formatOneDecimal(it) } ?: "—")
                MetricRow("ADX (14)", adxDisplay)
                MetricRow(
                    "শেষ বন্ধ বডি %",
                    result.lastClosedBodyPercent?.let { "$it%" } ?: "—",
                )
            }

            result.srWarningBn?.let { warning ->
                NoticeCard(textBn = warning, accent = QxAmber)
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = QxNavyCard,
                border = BorderStroke(1.dp, QxBorderSubtle),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Schedule,
                            contentDescription = null,
                            tint = QxAmber,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "এন্ট্রি ও ক্লোজ সময়",
                            style = MaterialTheme.typography.labelLarge,
                            color = QxAmber,
                        )
                    }
                    MetricRow("এন্ট্রি সময়", formatFullDateTime(result.signalCandleStartMillis))
                    MetricRow("শেষ সময়", formatFullDateTime(result.signalCandleEndMillis))
                    MetricRow(
                        "এন্ট্রি প্রাইস",
                        result.entryPrice?.let { formatForexPrice(it, result.pair) } ?: "পাওয়া যায়নি",
                    )
                    if (result.closePrice != null) {
                        MetricRow("ক্লোজ প্রাইস", formatForexPrice(result.closePrice, result.pair))
                    }
                    if (result.outcome != TradingViewTradeOutcome.NONE) {
                        val outColor = when (result.outcome) {
                            TradingViewTradeOutcome.WIN -> QxGreen
                            TradingViewTradeOutcome.LOSS -> QxRed
                            TradingViewTradeOutcome.DRAW -> QxAmber
                            TradingViewTradeOutcome.NONE -> QxTextSecondary
                        }
                        Text(
                            text = "ফলাফল: ${result.outcome.labelBn}",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            color = outColor,
                        )
                    } else if (result.direction != SignalDirection.WAIT) {
                        val statusText = when {
                            isCheckingResult -> TradingViewMessages.RESULT_CHECKING_BN
                            result.entryPriceMissingMessageBn != null -> result.entryPriceMissingMessageBn
                            result.lastResultMessageBn != null -> result.lastResultMessageBn
                            else -> TradingViewMessages.WAITING_CANDLE_END_BN
                        }
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = QxAmber,
                        )
                        if (result.isResultPending &&
                            !isCheckingResult &&
                            System.currentTimeMillis() >= result.signalCandleEndMillis
                        ) {
                            OutlinedButton(
                                onClick = onRetryResult,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("tv_retry_current_result_button"),
                                border = BorderStroke(1.dp, QxAmber),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = QxAmber),
                            ) {
                                Text("ফলাফল যাচাই")
                            }
                        }
                    }
                }
            }

            if (result.reasonsBn.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "বিশ্লেষণের কারণ",
                        style = MaterialTheme.typography.titleSmall,
                        color = QxTextPrimary,
                    )
                    result.reasonsBn.forEach { reason ->
                        Text(
                            text = "• $reason",
                            style = MaterialTheme.typography.bodySmall,
                            color = QxTextSecondary,
                            lineHeight = 18.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = QxTextSecondary,
        )
        Text(
            text = value,
            fontFamily = JetBrainsMonoFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 12.sp,
            color = QxTextPrimary,
        )
    }
}

@Composable
private fun TradingViewHistoryCard(
    entries: List<SignalHistoryEntry>,
    checkingEntryIds: Set<String>,
    onRetryPendingResult: (String) -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("tv_history_card"),
        shape = RoundedCornerShape(16.dp),
        color = QxNavySurface,
        border = BorderStroke(1.dp, QxBorderSubtle),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "ট্রেডিংভিউ সিগন্যাল হিস্ট্রি",
                    style = MaterialTheme.typography.titleSmall,
                    color = QxTextPrimary,
                )
                Text(
                    text = "${entries.size}টি",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 11.sp,
                    color = QxAmber,
                )
            }

            if (entries.isEmpty()) {
                Text(
                    text = "এখনো কোনো ট্রেডিংভিউ সিগন্যাল সংরক্ষণ করা হয়নি।",
                    style = MaterialTheme.typography.bodySmall,
                    color = QxTextMuted,
                )
            } else {
                entries.take(20).forEachIndexed { idx, entry ->
                    if (idx > 0) {
                        HorizontalDivider(color = QxBorderSubtle.copy(alpha = 0.6f))
                    }
                    TradingViewHistoryRow(
                        entry = entry,
                        isChecking = checkingEntryIds.contains(entry.id),
                        onRetry = { onRetryPendingResult(entry.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun TradingViewHistoryRow(
    entry: SignalHistoryEntry,
    isChecking: Boolean,
    onRetry: () -> Unit,
) {
    val pair = remember(entry.pairSymbol, entry.pairLabel) {
        TradingViewPair.fromDisplaySymbol(entry.pairSymbol ?: entry.pairLabel)
    }
    val dirColor = when (entry.direction) {
        SignalDirection.CALL -> QxGreen
        SignalDirection.PUT -> QxRed
        SignalDirection.WAIT -> QxAmber
    }
    val outcomeText = when {
        entry.direction == SignalDirection.WAIT -> "WAIT"
        entry.outcome == SignalOutcomeMark.WIN -> "WIN ✅"
        entry.outcome == SignalOutcomeMark.LOSS -> "LOSS ❌"
        entry.outcome == SignalOutcomeMark.DRAW -> "DRAW"
        isChecking -> "যাচাই হচ্ছে..."
        entry.resultPending -> "অপেক্ষমান"
        else -> "এন্ট্রি অসম্পূর্ণ"
    }
    val outcomeColor = when (entry.outcome) {
        SignalOutcomeMark.WIN -> QxGreen
        SignalOutcomeMark.LOSS -> QxRed
        SignalOutcomeMark.DRAW -> QxAmber
        SignalOutcomeMark.UNMARKED -> if (entry.resultPending) QxAmber else QxTextMuted
    }
    val canRetry = entry.direction != SignalDirection.WAIT &&
        entry.resultPending &&
        entry.outcome == SignalOutcomeMark.UNMARKED &&
        entry.entryPrice != null &&
        (entry.endTimeMillis ?: Long.MAX_VALUE) <= System.currentTimeMillis() &&
        !isChecking

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .testTag("tv_history_row_${entry.id}"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f),
            ) {
                Surface(
                    color = QxAmber.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, QxAmber.copy(alpha = 0.5f)),
                ) {
                    Text(
                        text = "ট্রেডিংভিউ",
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = QxAmber,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                    )
                }
                Text(
                    text = "${entry.pairLabel} • ${entry.timeframeLabel}",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = QxTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = when (entry.direction) {
                    SignalDirection.CALL -> "UP"
                    SignalDirection.PUT -> "DOWN"
                    SignalDirection.WAIT -> "WAIT"
                },
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                color = dirColor,
            )
        }

        val entryFmt = entry.entryPrice?.let { px ->
            if (pair != null) formatForexPrice(px, pair) else px.toString()
        } ?: "—"
        val closeFmt = entry.closePrice?.let { px ->
            if (pair != null) formatForexPrice(px, pair) else px.toString()
        } ?: "—"
        val timeRange = if (entry.entryTimeMillis != null && entry.endTimeMillis != null) {
            "${formatFullDateTime(entry.entryTimeMillis)} → ${formatShortTime(entry.endTimeMillis)}"
        } else {
            formatFullDateTime(entry.timestampMillis)
        }

        Text(
            text = timeRange,
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 10.sp,
            color = QxTextMuted,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "এন্ট্রি: $entryFmt • ক্লোজ: $closeFmt",
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 10.sp,
                color = QxTextSecondary,
            )
            Text(
                text = outcomeText,
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                color = outcomeColor,
            )
        }

        if (canRetry) {
            OutlinedButton(
                onClick = onRetry,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("tv_history_retry_${entry.id}"),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, QxAmber.copy(alpha = 0.7f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = QxAmber),
                contentPadding = PaddingValues(horizontal = 10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "ফলাফল যাচাই",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

private fun formatOneDecimal(value: Double): String =
    String.format(Locale.US, "%.1f", value)

private fun formatFullDateTime(millis: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(millis))

private fun formatShortTime(millis: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(millis))
