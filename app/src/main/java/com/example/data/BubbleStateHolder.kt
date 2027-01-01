package com.example.data

import android.content.Context
import android.graphics.Bitmap
import com.example.domain.AutoCandleScheduler
import com.example.domain.AutoMomentumTracker
import com.example.domain.IndicatorEngine
import com.example.domain.LiveCandleSnapshot
import com.example.domain.PairOcrDetector
import com.example.domain.PairOcrStabilizer
import com.example.domain.PriceOcrDetector
import com.example.domain.ScreenChartAnalyzer
import com.example.domain.ScreenChartOutcome
import com.example.model.BubbleScanState
import com.example.model.CandleTimeframe
import com.example.model.CheckId
import com.example.model.CheckVote
import com.example.model.SignalResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil

sealed interface ScreenCaptureOutcome {
    data class Captured(val bitmap: Bitmap) : ScreenCaptureOutcome
    data class Failed(val reason: String) : ScreenCaptureOutcome
}

data class AutoCountdownUiState(
    val secondsUntilSignal: Int,
    val nextSignalAtMillis: Long,
    val isSignalLockedForMinute: Boolean,
    val timeframe: CandleTimeframe = CandleTimeframe.DEFAULT,
)

object BubbleStateHolder {
    const val AUTO_SCAN_INTERVAL_MS = AutoCandleScheduler.WATCH_INTERVAL_MS

    private val autoMomentumTracker = AutoMomentumTracker()
    private val indicatorEngine = IndicatorEngine()
    private val pairStabilizer = PairOcrStabilizer()
    val autoScheduler = AutoCandleScheduler()
    private var activeScanJob: Job? = null
    private var voiceAnnouncementListener: ((signal: SignalResult, scheduledMinuteIndex: Long?, periodKey: String?) -> Unit)? = null
    private var preferencesLoaded = false

    private val _isServiceRunning = MutableStateFlow(false)
    val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

    private val _isExpanded = MutableStateFlow(false)
    val isExpanded: StateFlow<Boolean> = _isExpanded.asStateFlow()

    private val _isAutoModeEnabled = MutableStateFlow(false)
    val isAutoModeEnabled: StateFlow<Boolean> = _isAutoModeEnabled.asStateFlow()

    private val _isVoiceEnabled = MutableStateFlow(true)
    val isVoiceEnabled: StateFlow<Boolean> = _isVoiceEnabled.asStateFlow()

    private val _autoTimeframe = MutableStateFlow(CandleTimeframe.DEFAULT)
    val autoTimeframe: StateFlow<CandleTimeframe> = _autoTimeframe.asStateFlow()

    private val _isAutoScanning = MutableStateFlow(false)
    val isAutoScanning: StateFlow<Boolean> = _isAutoScanning.asStateFlow()

    private val _autoCountdown = MutableStateFlow<AutoCountdownUiState?>(null)
    val autoCountdown: StateFlow<AutoCountdownUiState?> = _autoCountdown.asStateFlow()

    private val _scanState = MutableStateFlow<BubbleScanState>(BubbleScanState.Idle)
    val scanState: StateFlow<BubbleScanState> = _scanState.asStateFlow()

    private val _lastSignal = MutableStateFlow<SignalResult?>(null)
    val lastSignal: StateFlow<SignalResult?> = _lastSignal.asStateFlow()

    private val _historyEntries = MutableStateFlow<List<SignalHistoryEntry>>(emptyList())
    val historyEntries: StateFlow<List<SignalHistoryEntry>> = _historyEntries.asStateFlow()

    private val _pairWinRates = MutableStateFlow<List<PairWinRateStat>>(emptyList())
    val pairWinRates: StateFlow<List<PairWinRateStat>> = _pairWinRates.asStateFlow()

    private val _indicatorSummary = MutableStateFlow(LOCAL_ONLY_INDICATOR_STATUS)
    val indicatorSummary: StateFlow<String> = _indicatorSummary.asStateFlow()

    fun setServiceRunning(running: Boolean) {
        _isServiceRunning.value = running
        if (!running) {
            activeScanJob?.cancel()
            activeScanJob = null
            autoMomentumTracker.reset()
            pairStabilizer.reset()
            autoScheduler.onAutoModeDisabled()
            _autoCountdown.value = null
            _isAutoScanning.value = false
            _isExpanded.value = false
            _scanState.value = BubbleScanState.Idle
        } else if (_isAutoModeEnabled.value) {
            val now = System.currentTimeMillis()
            autoScheduler.onAutoModeEnabled(now)
            updateAutoCountdown(now)
        }
    }

    fun setExpanded(expanded: Boolean) {
        _isExpanded.value = expanded
    }

    fun setAutoModeEnabled(enabled: Boolean, nowMillis: Long = System.currentTimeMillis()) {
        _isAutoModeEnabled.value = enabled
        if (enabled) {
            autoMomentumTracker.reset()
            autoScheduler.onAutoModeEnabled(nowMillis)
            updateAutoCountdown(nowMillis)
        } else {
            autoScheduler.onAutoModeDisabled()
            autoMomentumTracker.reset()
            _autoCountdown.value = null
            _isAutoScanning.value = false
        }
    }

    fun setVoiceEnabled(enabled: Boolean) {
        _isVoiceEnabled.value = enabled
    }

    fun loadPersistedPreferences(context: Context, nowMillis: Long = System.currentTimeMillis()) {
        if (preferencesLoaded) return
        preferencesLoaded = true
        val saved = AutoPreferencesStore.loadTimeframe(context)
        _autoTimeframe.value = saved
        autoScheduler.onTimeframeChanged(saved, nowMillis)
        refreshIndicatorSummary(saved)
        val loadedHistory = SignalHistoryStore.load(context)
        _historyEntries.value = loadedHistory
        _pairWinRates.value = SignalHistoryMath.computePairWinRates(loadedHistory)
        if (_isAutoModeEnabled.value) {
            updateAutoCountdown(nowMillis)
        }
    }

    fun markHistoryOutcome(context: Context, entryId: String, outcome: SignalOutcomeMark) {
        val updated = SignalHistoryStore.updateOutcome(context, entryId, outcome)
        _historyEntries.value = updated
        _pairWinRates.value = SignalHistoryMath.computePairWinRates(updated)
    }

    fun upsertTradingViewHistory(context: Context, entry: SignalHistoryEntry): SignalHistoryEntry {
        val res = SignalHistoryStore.upsertTradingViewEntry(context, entry)
        _historyEntries.value = res.entries
        _pairWinRates.value = SignalHistoryMath.computePairWinRates(res.entries)
        return res.entry
    }

    fun updateTradingViewHistoryResult(
        context: Context,
        entryId: String,
        outcome: SignalOutcomeMark,
        closePrice: Double?,
        resultPending: Boolean,
    ) {
        val updated = SignalHistoryStore.updateTradingViewResult(
            context = context,
            entryId = entryId,
            outcome = outcome,
            closePrice = closePrice,
            resultPending = resultPending,
        )
        _historyEntries.value = updated
        _pairWinRates.value = SignalHistoryMath.computePairWinRates(updated)
    }

    private fun recordSignalHistory(
        context: Context?,
        signal: SignalResult,
        timeframe: CandleTimeframe,
    ) {
        val appContext = context?.applicationContext ?: return
        val updated = SignalHistoryStore.append(
            context = appContext,
            signal = signal,
            timeframeLabel = timeframe.shortLabel,
        )
        _historyEntries.value = updated
        _pairWinRates.value = SignalHistoryMath.computePairWinRates(updated)
    }

    private fun refreshIndicatorSummary(
        timeframe: CandleTimeframe = _autoTimeframe.value,
        signal: SignalResult? = null,
    ) {
        val indCheck = signal?.checkResults?.firstOrNull { it.id == CheckId.INDICATORS }
        val snap = indicatorEngine.snapshot(timeframe, includePending = false)
        _indicatorSummary.value = when {
            indCheck != null && indCheck.vote != CheckVote.UNAVAILABLE -> {
                val adxPrefix = signal.adxValue?.let {
                    "ADX ${com.example.domain.TrendAndSrMetrics.formatOneDecimal(it)} • "
                }.orEmpty()
                "${adxPrefix}Indicators: ${indCheck.reasonBn}"
            }
            snap.hasAnyIndicator ->
                "Indicators: ${snap.formatSummary()}"
            snap.closeCount > 0 ->
                "Indicators: দেখা যাচ্ছে না (OCR ${snap.closeCount}/${IndicatorEngine.EMA_SLOW_PERIOD})"
            else ->
                LOCAL_ONLY_INDICATOR_STATUS
        }
    }

    fun setAutoTimeframe(
        timeframe: CandleTimeframe,
        context: Context? = null,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (_autoTimeframe.value == timeframe) return
        _autoTimeframe.value = timeframe
        if (context != null) {
            AutoPreferencesStore.saveTimeframe(context, timeframe)
            preferencesLoaded = true
        }
        autoMomentumTracker.reset()
        autoScheduler.onTimeframeChanged(timeframe, nowMillis)
        refreshIndicatorSummary(timeframe)
        if (_isAutoModeEnabled.value) {
            updateAutoCountdown(nowMillis)
        }
    }

    fun setVoiceAnnouncementListener(listener: ((SignalResult, Long?, String?) -> Unit)?) {
        voiceAnnouncementListener = listener
    }

    fun updateAutoCountdown(nowMillis: Long = System.currentTimeMillis()) {
        if (!_isAutoModeEnabled.value) {
            _autoCountdown.value = null
            return
        }
        val tf = autoScheduler.currentTimeframe()
        val targetMillis = autoScheduler.nextTargetMillis(nowMillis)
        val remainingMs = (targetMillis - nowMillis).coerceAtLeast(0L)
        val secondsLeft = ceil(remainingMs / 1_000.0).toInt()
        val lockedForThisPeriod = autoScheduler.isLockedForCurrentPeriod(nowMillis)
        _autoCountdown.value = AutoCountdownUiState(
            secondsUntilSignal = secondsLeft,
            nextSignalAtMillis = targetMillis,
            isSignalLockedForMinute = lockedForThisPeriod,
            timeframe = tf,
        )
    }

    private fun notifyVoiceIfEnabled(
        signal: SignalResult,
        scheduledMinuteIndex: Long? = null,
        periodKey: String? = null,
    ) {
        if (_isVoiceEnabled.value && _isServiceRunning.value) {
            voiceAnnouncementListener?.invoke(signal, scheduledMinuteIndex, periodKey)
        }
    }

    fun triggerPredict(
        scope: CoroutineScope,
        captureScreenFrame: (suspend () -> ScreenCaptureOutcome)? = null,
        appContext: Context? = null,
    ) {
        if (activeScanJob?.isActive == true) return

        activeScanJob = scope.launch {
            val captureOutcome = captureScreenFrame?.invoke()
                ?: ScreenCaptureOutcome.Failed("capture service unavailable")

            when (captureOutcome) {
                is ScreenCaptureOutcome.Failed -> {
                    // Fully local: never fall back to any network source when capture fails/is denied.
                    _scanState.value = captureFailedNoChartState(captureOutcome.reason)
                }

                is ScreenCaptureOutcome.Captured -> {
                    val capturedBitmap = captureOutcome.bitmap
                    val manualTf = _autoTimeframe.value
                    val indicatorSnapshot = indicatorEngine.snapshot(manualTf, includePending = false)

                    _scanState.value = BubbleScanState.Scanning(stepIndex = 0, isScreenMode = true)

                    val analysisDeferred = async(Dispatchers.Default) {
                        analyzeCapturedBitmap(
                            capturedBitmap = capturedBitmap,
                            indicatorSnapshot = indicatorSnapshot,
                            timeframe = manualTf,
                        )
                    }

                    delay(800L)
                    _scanState.value = BubbleScanState.Scanning(stepIndex = 1, isScreenMode = true)
                    val (pairLabel, chartOutcome) = analysisDeferred.await()
                    delay(800L)

                    when (chartOutcome) {
                        is ScreenChartOutcome.Success -> {
                            _scanState.value = BubbleScanState.Scanning(stepIndex = 2, isScreenMode = true)
                            delay(800L)
                            val finalSignal = chartOutcome.signal.copy(
                                expiryLabel = manualTf.expiryLabel,
                                timeframeLabel = manualTf.shortLabel,
                            )
                            refreshIndicatorSummary(timeframe = manualTf, signal = finalSignal)
                            _lastSignal.value = finalSignal
                            _scanState.value = BubbleScanState.Result(finalSignal)
                            recordSignalHistory(appContext, finalSignal, manualTf)
                            notifyVoiceIfEnabled(finalSignal)
                        }

                        is ScreenChartOutcome.NoChart, is ScreenChartOutcome.Failure -> {
                            // No chart detected: DO NOT give CALL/PUT/WAIT signal and DO NOT fall back to live data!
                            _scanState.value = BubbleScanState.NoChart(
                                title = "NO CHART FOUND",
                                messageBn = "কোনো চার্ট দেখতে পাচ্ছি না — Quotex chart খুলে আবার চাপুন",
                                messageEn = "No chart visible — open a Quotex chart and tap again.",
                                detectedPairLabel = if (pairLabel != PairOcrDetector.UNKNOWN_PAIR_LABEL) pairLabel else null,
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * Silently samples live candle momentum during seconds 00..49 of the minute.
     * NEVER updates `_lastSignal`, `_scanState`, or triggers voice announcements.
     */
    suspend fun runAutoWatchCycle(
        captureScreenFrame: suspend () -> ScreenCaptureOutcome,
    ) {
        if (!_isServiceRunning.value || !_isAutoModeEnabled.value) return
        if (activeScanJob?.isActive == true) return
        if (_isAutoScanning.value) return

        _isAutoScanning.value = true
        try {
            val captureOutcome = captureScreenFrame()
            if (captureOutcome !is ScreenCaptureOutcome.Captured) return
            val watchTimestamp = System.currentTimeMillis()
            val (ocrPairLabel, detectedPrice, liveSnapshot) = withContext(Dispatchers.Default) {
                try {
                    val ocrResult = PairOcrDetector.detectPairAndAxis(captureOutcome.bitmap)
                    val stabilizedPair = pairStabilizer.stabilize(ocrResult.pairLabel, watchTimestamp)
                    val priceResult = PriceOcrDetector.detect(captureOutcome.bitmap)
                    val snapshot = ScreenChartAnalyzer.extractRightmostCandleSnapshot(
                        bitmap = captureOutcome.bitmap,
                        pairLabel = stabilizedPair,
                    )
                    Triple(stabilizedPair, priceResult, snapshot)
                } finally {
                    if (!captureOutcome.bitmap.isRecycled) {
                        captureOutcome.bitmap.recycle()
                    }
                }
            }
            if (!_isServiceRunning.value || !_isAutoModeEnabled.value) return
            if (detectedPrice != null) {
                val tf = _autoTimeframe.value
                indicatorEngine.recordPrice(
                    timeframe = tf,
                    pairLabel = ocrPairLabel,
                    price = detectedPrice.value,
                    timestampMillis = watchTimestamp,
                )
                refreshIndicatorSummary(tf)
            }
            if (liveSnapshot != null) {
                autoMomentumTracker.recordAndAssess(liveSnapshot)
            }
        } finally {
            _isAutoScanning.value = false
        }
    }

    /**
     * Executes the single finalized Auto Mode analysis at T-5s of [periodStartMillis]
     * for [timeframe], applying momentum watched during this candle, updating the signal
     * ONCE with matching timeframe entry/expiry timing, and speaking ONCE.
     */
    suspend fun runAutoFinalSignalCycle(
        periodStartMillis: Long,
        timeframe: CandleTimeframe,
        captureScreenFrame: suspend () -> ScreenCaptureOutcome,
        historyContext: Context? = null,
    ) {
        if (!_isServiceRunning.value || !_isAutoModeEnabled.value) return
        if (activeScanJob?.isActive == true) return
        if (_isAutoScanning.value) return

        _isAutoScanning.value = true
        try {
            val captureOutcome = captureScreenFrame()
            if (captureOutcome !is ScreenCaptureOutcome.Captured) {
                val reason = (captureOutcome as? ScreenCaptureOutcome.Failed)?.reason
                    ?: "capture unavailable"
                val current = _scanState.value
                if (current is BubbleScanState.Idle || current is BubbleScanState.NoChart) {
                    _scanState.value = captureFailedNoChartState(reason)
                }
                return
            }
            val indicatorSnapshot = indicatorEngine.snapshot(timeframe, includePending = false)
            val (pairLabel, chartOutcome) = withContext(Dispatchers.Default) {
                analyzeCapturedBitmap(
                    capturedBitmap = captureOutcome.bitmap,
                    indicatorSnapshot = indicatorSnapshot,
                    timeframe = timeframe,
                )
            }
            if (!_isServiceRunning.value || !_isAutoModeEnabled.value) return
            if (activeScanJob?.isActive == true) return

            when (chartOutcome) {
                is ScreenChartOutcome.Success -> {
                    val nextCandleOpenMillis = periodStartMillis + timeframe.periodMs
                    val periodKey = "${timeframe.shortLabel}:$periodStartMillis"
                    val finalSignal = chartOutcome.signal.copy(
                        enterAtMillis = nextCandleOpenMillis,
                        endsAtMillis = nextCandleOpenMillis + timeframe.periodMs,
                        expiryLabel = timeframe.expiryLabel,
                        timeframeLabel = timeframe.shortLabel,
                    )
                    refreshIndicatorSummary(timeframe = timeframe, signal = finalSignal)
                    val minuteIndex = AutoCandleScheduler.minuteOf(periodStartMillis + timeframe.triggerOffsetMs)
                    _lastSignal.value = finalSignal
                    _scanState.value = BubbleScanState.Result(finalSignal)
                    recordSignalHistory(historyContext, finalSignal, timeframe)
                    notifyVoiceIfEnabled(
                        signal = finalSignal,
                        scheduledMinuteIndex = minuteIndex,
                        periodKey = periodKey,
                    )
                    autoMomentumTracker.reset()
                }

                is ScreenChartOutcome.NoChart, is ScreenChartOutcome.Failure -> {
                    val current = _scanState.value
                    if (current is BubbleScanState.Idle || current is BubbleScanState.NoChart) {
                        _scanState.value = BubbleScanState.NoChart(
                            title = "NO CHART FOUND",
                            messageBn = "কোনো চার্ট দেখতে পাচ্ছি না — Quotex chart খুলে আবার চাপুন",
                            messageEn = "No chart visible — open a Quotex chart and tap again.",
                            detectedPairLabel = if (pairLabel != PairOcrDetector.UNKNOWN_PAIR_LABEL) pairLabel else null,
                        )
                    }
                }
            }
        } finally {
            _isAutoScanning.value = false
        }
    }

    private suspend fun analyzeCapturedBitmap(
        capturedBitmap: Bitmap,
        indicatorSnapshot: com.example.domain.LiveIndicatorSnapshot? = null,
        timeframe: CandleTimeframe = _autoTimeframe.value,
    ): Pair<String, ScreenChartOutcome> {
        val (pair, outcome, _) = analyzeCapturedBitmapWithLiveCandle(
            capturedBitmap = capturedBitmap,
            extractLiveCandle = false,
            indicatorSnapshot = indicatorSnapshot,
            timeframe = timeframe,
        )
        return pair to outcome
    }

    private suspend fun analyzeCapturedBitmapWithLiveCandle(
        capturedBitmap: Bitmap,
        extractLiveCandle: Boolean = true,
        indicatorSnapshot: com.example.domain.LiveIndicatorSnapshot? = null,
        timeframe: CandleTimeframe = _autoTimeframe.value,
    ): Triple<String, ScreenChartOutcome, LiveCandleSnapshot?> {
        return try {
            val nowMillis = System.currentTimeMillis()
            val ocrResult = PairOcrDetector.detectPairAndAxis(capturedBitmap)
            val stabilizedPair = pairStabilizer.stabilize(ocrResult.pairLabel, nowMillis)
            val detectedPrice = PriceOcrDetector.detect(capturedBitmap)
            val liveCandle = if (extractLiveCandle) {
                ScreenChartAnalyzer.extractRightmostCandleSnapshot(
                    bitmap = capturedBitmap,
                    pairLabel = stabilizedPair,
                )
            } else {
                null
            }
            val chartOutcome = ScreenChartAnalyzer.analyzeBitmap(
                bitmap = capturedBitmap,
                detectedPairLabel = stabilizedPair,
                hasRoundNumberLevel = ocrResult.hasRoundNumberLevel,
                nowMillis = nowMillis,
                indicatorSnapshot = indicatorSnapshot,
                timeframe = timeframe,
            )
            val pricedOutcome = if (chartOutcome is ScreenChartOutcome.Success && detectedPrice != null) {
                ScreenChartOutcome.Success(
                    chartOutcome.signal.copy(
                        lastCandlePrice = detectedPrice.value,
                        currentPriceLabel = detectedPrice.label,
                    ),
                )
            } else {
                chartOutcome
            }
            Triple(stabilizedPair, pricedOutcome, liveCandle)
        } finally {
            if (!capturedBitmap.isRecycled) {
                capturedBitmap.recycle()
            }
        }
    }

    private fun captureFailedNoChartState(reason: String): BubbleScanState.NoChart =
        BubbleScanState.NoChart(
            title = "WAIT • CAPTURE FAILED",
            messageBn = "স্ক্রিন ক্যাপচার ব্যর্থ বা বন্ধ আছে — কোনো চার্ট দেখা যাচ্ছে না, তাই WAIT। Screen Share চালু করে Quotex chart খুলে আবার চাপুন।",
            messageEn = "Screen capture failed ($reason) — no network signal used. Allow screen share and open a Quotex chart to scan again.",
            detectedPairLabel = null,
        )

    private const val LOCAL_ONLY_INDICATOR_STATUS = "Indicators: দেখা যাচ্ছে না (local only)"
}
