package com.example.ui.tradingview

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.BubbleStateHolder
import com.example.data.SignalHistoryEntry
import com.example.data.SignalHistoryOrigin
import com.example.data.SignalOutcomeMark
import com.example.data.YahooChartClient
import com.example.data.YahooChartFetchResult
import com.example.domain.AdxRegime
import com.example.domain.AdxState
import com.example.domain.TradingViewAnalysisOutcome
import com.example.domain.TradingViewAnalysisResult
import com.example.domain.TradingViewAnalyzer
import com.example.domain.TradingViewMessages
import com.example.domain.TradingViewPair
import com.example.domain.TradingViewResultEvaluator
import com.example.domain.TradingViewTradeOutcome
import com.example.model.CandleTimeframe
import com.example.model.SignalDirection
import com.example.service.SignalVoiceSpeaker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

data class TradingViewUiState(
    val selectedPair: TradingViewPair = TradingViewPair.DEFAULT,
    val selectedTimeframe: CandleTimeframe = CandleTimeframe.DEFAULT,
    val isAnalyzing: Boolean = false,
    val analysisResult: TradingViewAnalysisResult? = null,
    val analysisErrorBn: String? = null,
    val entryOpenRetryNoticeBn: String? = null,
    val activeResultBannerBn: String? = null,
    val activeResultOutcome: TradingViewTradeOutcome = TradingViewTradeOutcome.NONE,
    val checkingEntryIds: Set<String> = emptySet(),
    val chartLoadErrorBn: String? = null,
)

private data class PendingCheckSnapshot(
    val entryId: String,
    val pair: TradingViewPair,
    val timeframe: CandleTimeframe,
    val direction: SignalDirection,
    val signalStartMs: Long,
    val signalEndMs: Long,
    val entryPrice: Double,
)

class TradingViewViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(TradingViewUiState())
    val uiState: StateFlow<TradingViewUiState> = _uiState.asStateFlow()

    val historyEntries: StateFlow<List<SignalHistoryEntry>> = BubbleStateHolder.historyEntries

    private var analyzeJob: Job? = null
    private val pendingJobsByEntryId = mutableMapOf<String, Job>()
    private var voiceSpeaker: SignalVoiceSpeaker? = null

    fun selectPair(pair: TradingViewPair) {
        if (_uiState.value.selectedPair == pair) return
        _uiState.update {
            it.copy(
                selectedPair = pair,
                chartLoadErrorBn = null,
                analysisErrorBn = null,
                entryOpenRetryNoticeBn = null,
            )
        }
    }

    fun selectTimeframe(timeframe: CandleTimeframe) {
        if (_uiState.value.selectedTimeframe == timeframe) return
        _uiState.update {
            it.copy(
                selectedTimeframe = timeframe,
                chartLoadErrorBn = null,
                analysisErrorBn = null,
                entryOpenRetryNoticeBn = null,
            )
        }
    }

    fun onChartLoadError() {
        _uiState.update { it.copy(chartLoadErrorBn = TradingViewMessages.CHART_LOAD_ERROR_BN) }
    }

    fun clearChartLoadError() {
        _uiState.update { it.copy(chartLoadErrorBn = null) }
    }

    fun dismissResultBanner() {
        _uiState.update {
            it.copy(
                activeResultBannerBn = null,
                activeResultOutcome = TradingViewTradeOutcome.NONE,
            )
        }
    }

    fun ensureVoiceSpeaker(context: Context) {
        if (voiceSpeaker == null) {
            voiceSpeaker = SignalVoiceSpeaker(context.applicationContext)
        }
    }

    fun disposeVoiceSpeaker() {
        voiceSpeaker?.shutdown()
        voiceSpeaker = null
    }

    fun analyze(context: Context) {
        val appContext = context.applicationContext
        BubbleStateHolder.loadPersistedPreferences(appContext)
        ensureVoiceSpeaker(appContext)

        val snapshotPair = _uiState.value.selectedPair
        val snapshotTimeframe = _uiState.value.selectedTimeframe

        analyzeJob?.cancel()
        analyzeJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isAnalyzing = true,
                    analysisErrorBn = null,
                    entryOpenRetryNoticeBn = null,
                )
            }

            val fetchResult = withContext(Dispatchers.IO) {
                YahooChartClient.fetchChart(snapshotPair, snapshotTimeframe)
            }

            when (fetchResult) {
                is YahooChartFetchResult.Error -> {
                    _uiState.update {
                        it.copy(
                            isAnalyzing = false,
                            analysisResult = null,
                            analysisErrorBn = fetchResult.messageBn,
                            entryOpenRetryNoticeBn = null,
                        )
                    }
                    return@launch
                }

                is YahooChartFetchResult.Success -> {
                    val nowMillis = System.currentTimeMillis()
                    val outcome = TradingViewAnalyzer.analyze(
                        pair = snapshotPair,
                        timeframe = snapshotTimeframe,
                        bars = fetchResult.bars,
                        regularMarketTimeSec = fetchResult.regularMarketTimeSec,
                        nowMillis = nowMillis,
                    )

                    when (outcome) {
                        is TradingViewAnalysisOutcome.Error -> {
                            _uiState.update {
                                it.copy(
                                    isAnalyzing = false,
                                    analysisResult = null,
                                    analysisErrorBn = outcome.messageBn,
                                    entryOpenRetryNoticeBn = null,
                                )
                            }
                            return@launch
                        }

                        is TradingViewAnalysisOutcome.Success -> {
                            var result = outcome.result

                            // If signal is UP/DOWN and forming candle open is not yet published, retry briefly without inventing price.
                            if (result.direction != SignalDirection.WAIT && result.entryPrice == null) {
                                result = retryFetchEntryOpen(
                                    pair = snapshotPair,
                                    timeframe = snapshotTimeframe,
                                    initial = result,
                                )
                            }

                            val hasEntryAndSignal = result.direction != SignalDirection.WAIT && result.entryPrice != null
                            val confidence = when (result.direction) {
                                SignalDirection.CALL, SignalDirection.PUT -> when (val adx = result.adxState) {
                                    is AdxState.Available -> if (adx.regime == AdxRegime.STRONG) 78 else 72
                                    else -> 70
                                }
                                SignalDirection.WAIT -> null
                            }

                            val historyEntry = SignalHistoryEntry(
                                id = UUID.randomUUID().toString(),
                                timestampMillis = result.analyzedAtMillis,
                                pairLabel = result.pair.displaySymbol,
                                timeframeLabel = result.timeframe.shortLabel,
                                direction = result.direction,
                                confidencePercent = confidence,
                                checkReasonsBn = buildList {
                                    add(result.gateSummaryBn)
                                    addAll(result.reasonsBn)
                                }.distinct(),
                                outcome = SignalOutcomeMark.UNMARKED,
                                origin = SignalHistoryOrigin.TRADING_VIEW,
                                entryTimeMillis = result.signalCandleStartMillis,
                                endTimeMillis = result.signalCandleEndMillis,
                                entryPrice = result.entryPrice,
                                closePrice = null,
                                resultPending = hasEntryAndSignal,
                                pairSymbol = result.pair.displaySymbol,
                            )

                            val saved = BubbleStateHolder.upsertTradingViewHistory(appContext, historyEntry)
                            val savedOutcome = saved.outcome.toTradeOutcome()
                            val isSettled = savedOutcome != TradingViewTradeOutcome.NONE
                            val finalResult = result.copy(
                                historyEntryId = saved.id,
                                outcome = savedOutcome,
                                closePrice = saved.closePrice,
                                isResultPending = if (isSettled) false else hasEntryAndSignal,
                                entryPrice = saved.entryPrice ?: result.entryPrice,
                                entryPriceMissingMessageBn = if (
                                    (saved.entryPrice ?: result.entryPrice) == null &&
                                    result.direction != SignalDirection.WAIT
                                ) {
                                    TradingViewMessages.ENTRY_OPEN_UNAVAILABLE_BN
                                } else {
                                    null
                                },
                            )

                            _uiState.update {
                                it.copy(
                                    isAnalyzing = false,
                                    analysisResult = finalResult,
                                    analysisErrorBn = null,
                                    entryOpenRetryNoticeBn = null,
                                )
                            }

                            val resolvedEntryPrice = finalResult.entryPrice
                            if (!isSettled && finalResult.direction != SignalDirection.WAIT && resolvedEntryPrice != null) {
                                val checkSnapshot = PendingCheckSnapshot(
                                    entryId = saved.id,
                                    pair = finalResult.pair,
                                    timeframe = finalResult.timeframe,
                                    direction = finalResult.direction,
                                    signalStartMs = finalResult.signalCandleStartMillis,
                                    signalEndMs = finalResult.signalCandleEndMillis,
                                    entryPrice = resolvedEntryPrice,
                                )
                                scheduleResultCheck(
                                    context = appContext,
                                    snapshot = checkSnapshot,
                                    immediate = false,
                                    forceReplace = false,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun retryFetchEntryOpen(
        pair: TradingViewPair,
        timeframe: CandleTimeframe,
        initial: TradingViewAnalysisResult,
    ): TradingViewAnalysisResult {
        _uiState.update { it.copy(entryOpenRetryNoticeBn = TradingViewMessages.ENTRY_OPEN_RETRYING_BN) }
        repeat(ENTRY_OPEN_RETRY_COUNT) {
            delay(ENTRY_OPEN_RETRY_DELAY_MS)
            val retryFetch = withContext(Dispatchers.IO) {
                YahooChartClient.fetchChart(pair, timeframe)
            }
            if (retryFetch is YahooChartFetchResult.Success) {
                val periodMs = timeframe.periodMs
                val match = retryFetch.bars.firstOrNull { bar ->
                    val startMs = bar.timestampSec * 1000L
                    Math.floorDiv(startMs, periodMs) * periodMs == initial.signalCandleStartMillis
                }
                val realOpen = match?.open?.takeIf { it.isFinite() && it > 0.0 }
                if (realOpen != null) {
                    return initial.copy(
                        entryPrice = realOpen,
                        entryPriceMissingMessageBn = null,
                        isResultPending = true,
                    )
                }
            }
        }
        return initial.copy(
            entryPrice = null,
            entryPriceMissingMessageBn = TradingViewMessages.ENTRY_OPEN_UNAVAILABLE_BN,
            isResultPending = false,
        )
    }

    fun checkOverduePendingSignals(context: Context) {
        val appContext = context.applicationContext
        BubbleStateHolder.loadPersistedPreferences(appContext)
        ensureVoiceSpeaker(appContext)

        val now = System.currentTimeMillis()
        val pending = BubbleStateHolder.historyEntries.value.filter { entry ->
            entry.origin == SignalHistoryOrigin.TRADING_VIEW &&
                entry.resultPending &&
                entry.direction != SignalDirection.WAIT &&
                entry.outcome == SignalOutcomeMark.UNMARKED &&
                entry.entryPrice != null &&
                entry.entryTimeMillis != null &&
                entry.endTimeMillis != null &&
                now >= entry.endTimeMillis
        }
        for (entry in pending) {
            val snapshot = entry.toPendingSnapshot() ?: continue
            scheduleResultCheck(
                context = appContext,
                snapshot = snapshot,
                immediate = true,
                forceReplace = false,
            )
        }
    }

    fun retryPendingResult(context: Context, entryId: String) {
        val appContext = context.applicationContext
        BubbleStateHolder.loadPersistedPreferences(appContext)
        ensureVoiceSpeaker(appContext)

        val entry = BubbleStateHolder.historyEntries.value.firstOrNull { it.id == entryId } ?: return
        val snapshot = entry.toPendingSnapshot() ?: return
        scheduleResultCheck(
            context = appContext,
            snapshot = snapshot,
            immediate = true,
            forceReplace = true,
        )
    }

    private fun scheduleResultCheck(
        context: Context,
        snapshot: PendingCheckSnapshot,
        immediate: Boolean,
        forceReplace: Boolean,
    ) {
        val existing = pendingJobsByEntryId[snapshot.entryId]
        if (existing?.isActive == true) {
            if (!forceReplace) return
            existing.cancel()
        }

        val job = viewModelScope.launch {
            try {
                if (!immediate) {
                    val waitMs = (snapshot.signalEndMs + POST_CLOSE_INITIAL_DELAY_MS) - System.currentTimeMillis()
                    if (waitMs > 0L) {
                        delay(waitMs)
                    }
                }

                _uiState.update { it.copy(checkingEntryIds = it.checkingEntryIds + snapshot.entryId) }

                var resolvedOutcome: TradingViewTradeOutcome? = null
                var resolvedClose: Double? = null

                for (delayBeforeAttempt in RESULT_RETRY_DELAYS_MS) {
                    if (delayBeforeAttempt > 0L) {
                        delay(delayBeforeAttempt)
                    }
                    val fetchResult = withContext(Dispatchers.IO) {
                        YahooChartClient.fetchChart(snapshot.pair, snapshot.timeframe)
                    }
                    if (fetchResult is YahooChartFetchResult.Success) {
                        val closedBar = YahooChartClient.findClosedCandleForPeriod(
                            bars = fetchResult.bars,
                            timeframe = snapshot.timeframe,
                            signalStartMs = snapshot.signalStartMs,
                            nowMillis = System.currentTimeMillis(),
                        )
                        if (closedBar != null && closedBar.close.isFinite() && closedBar.close > 0.0) {
                            resolvedClose = closedBar.close
                            resolvedOutcome = TradingViewResultEvaluator.evaluate(
                                direction = snapshot.direction,
                                entryPrice = snapshot.entryPrice,
                                closePrice = closedBar.close,
                            )
                            break
                        }
                    }
                }

                if (resolvedOutcome != null && resolvedOutcome != TradingViewTradeOutcome.NONE && resolvedClose != null) {
                    val outcomeMark = resolvedOutcome.toHistoryMark()
                    BubbleStateHolder.updateTradingViewHistoryResult(
                        context = context,
                        entryId = snapshot.entryId,
                        outcome = outcomeMark,
                        closePrice = resolvedClose,
                        resultPending = false,
                    )
                    val bannerBn = TradingViewResultEvaluator.formatResultMessageBn(
                        outcome = resolvedOutcome,
                        pair = snapshot.pair,
                        timeframe = snapshot.timeframe,
                        entryPrice = snapshot.entryPrice,
                        closePrice = resolvedClose,
                    )
                    _uiState.update { state ->
                        val updatedResult = if (state.analysisResult?.historyEntryId == snapshot.entryId) {
                            state.analysisResult.copy(
                                outcome = resolvedOutcome,
                                closePrice = resolvedClose,
                                isResultPending = false,
                                lastResultMessageBn = bannerBn,
                            )
                        } else {
                            state.analysisResult
                        }
                        state.copy(
                            analysisResult = updatedResult,
                            activeResultBannerBn = bannerBn,
                            activeResultOutcome = resolvedOutcome,
                            checkingEntryIds = state.checkingEntryIds - snapshot.entryId,
                        )
                    }
                    if (BubbleStateHolder.isVoiceEnabled.value) {
                        ensureVoiceSpeaker(context)
                        val spoken = TradingViewResultEvaluator.formatSpokenResultBn(
                            outcome = resolvedOutcome,
                            pair = snapshot.pair,
                            timeframe = snapshot.timeframe,
                        )
                        voiceSpeaker?.speakBengali(spoken)
                    }
                } else {
                    BubbleStateHolder.updateTradingViewHistoryResult(
                        context = context,
                        entryId = snapshot.entryId,
                        outcome = SignalOutcomeMark.UNMARKED,
                        closePrice = null,
                        resultPending = true,
                    )
                    _uiState.update { state ->
                        val updatedResult = if (state.analysisResult?.historyEntryId == snapshot.entryId) {
                            state.analysisResult.copy(
                                isResultPending = true,
                                lastResultMessageBn = TradingViewMessages.RESULT_PENDING_UNAVAILABLE_BN,
                            )
                        } else {
                            state.analysisResult
                        }
                        state.copy(
                            analysisResult = updatedResult,
                            activeResultBannerBn = TradingViewMessages.RESULT_PENDING_UNAVAILABLE_BN,
                            activeResultOutcome = TradingViewTradeOutcome.NONE,
                            checkingEntryIds = state.checkingEntryIds - snapshot.entryId,
                        )
                    }
                }
            } finally {
                _uiState.update { it.copy(checkingEntryIds = it.checkingEntryIds - snapshot.entryId) }
                pendingJobsByEntryId.remove(snapshot.entryId)
            }
        }
        pendingJobsByEntryId[snapshot.entryId] = job
    }

    private fun SignalHistoryEntry.toPendingSnapshot(): PendingCheckSnapshot? {
        if (origin != SignalHistoryOrigin.TRADING_VIEW) return null
        if (direction == SignalDirection.WAIT) return null
        val startMs = entryTimeMillis ?: return null
        val endMs = endTimeMillis ?: return null
        val entryPx = entryPrice ?: return null
        val pair = TradingViewPair.fromDisplaySymbol(pairSymbol ?: pairLabel) ?: return null
        val tf = when {
            timeframeLabel.startsWith("5") -> CandleTimeframe.M5
            timeframeLabel.startsWith("2") -> CandleTimeframe.M2
            else -> CandleTimeframe.M1
        }
        return PendingCheckSnapshot(
            entryId = id,
            pair = pair,
            timeframe = tf,
            direction = direction,
            signalStartMs = startMs,
            signalEndMs = endMs,
            entryPrice = entryPx,
        )
    }

    private fun SignalOutcomeMark.toTradeOutcome(): TradingViewTradeOutcome = when (this) {
        SignalOutcomeMark.WIN -> TradingViewTradeOutcome.WIN
        SignalOutcomeMark.LOSS -> TradingViewTradeOutcome.LOSS
        SignalOutcomeMark.DRAW -> TradingViewTradeOutcome.DRAW
        SignalOutcomeMark.UNMARKED -> TradingViewTradeOutcome.NONE
    }

    private fun TradingViewTradeOutcome.toHistoryMark(): SignalOutcomeMark = when (this) {
        TradingViewTradeOutcome.WIN -> SignalOutcomeMark.WIN
        TradingViewTradeOutcome.LOSS -> SignalOutcomeMark.LOSS
        TradingViewTradeOutcome.DRAW -> SignalOutcomeMark.DRAW
        TradingViewTradeOutcome.NONE -> SignalOutcomeMark.UNMARKED
    }

    override fun onCleared() {
        super.onCleared()
        analyzeJob?.cancel()
        pendingJobsByEntryId.values.forEach { it.cancel() }
        pendingJobsByEntryId.clear()
        disposeVoiceSpeaker()
    }

    private companion object {
        const val ENTRY_OPEN_RETRY_COUNT = 2
        const val ENTRY_OPEN_RETRY_DELAY_MS = 3_000L
        const val POST_CLOSE_INITIAL_DELAY_MS = 4_000L
        val RESULT_RETRY_DELAYS_MS = longArrayOf(0L, 6_000L, 10_000L, 15_000L, 20_000L, 30_000L)
    }
}
