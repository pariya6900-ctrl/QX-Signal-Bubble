package com.example.data

import android.content.Context
import android.graphics.Bitmap
import com.example.domain.AiProviderStatusFormatter
import com.example.domain.AutoCandleScheduler
import com.example.domain.AutoMomentumTracker
import com.example.domain.GeminiCallResult
import com.example.domain.GeminiOpinion
import com.example.domain.GeminiSignalCombiner
import com.example.domain.IndicatorEngine
import com.example.domain.LiveCandleSnapshot
import com.example.domain.PairOcrDetector
import com.example.domain.PriceOcrDetector
import com.example.domain.ScreenChartAnalyzer
import com.example.domain.ScreenChartOutcome
import com.example.domain.SignalAnalyzer
import com.example.domain.raceAiProviders
import com.example.model.BubbleScanState
import com.example.model.CandleTimeframe
import com.example.model.SignalResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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

    private val client = YahooFinanceClient()
    private val geminiClient = GeminiVisionClient()
    private val openRouterClient = OpenRouterVisionClient()
    private val autoMomentumTracker = AutoMomentumTracker()
    private val indicatorEngine = IndicatorEngine()
    val autoScheduler = AutoCandleScheduler()
    private var activeScanJob: Job? = null
    private var voiceAnnouncementListener: ((signal: SignalResult, scheduledMinuteIndex: Long?, periodKey: String?) -> Unit)? = null
    private var preferencesLoaded = false

    private val geminiLock = Any()
    private var cachedGeminiOpinion: GeminiOpinion? = null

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

    private val _isGeminiEnabled = MutableStateFlow(false)
    val isGeminiEnabled: StateFlow<Boolean> = _isGeminiEnabled.asStateFlow()

    private val _hasGeminiApiKey = MutableStateFlow(false)
    val hasGeminiApiKey: StateFlow<Boolean> = _hasGeminiApiKey.asStateFlow()

    private val _geminiMaskedKey = MutableStateFlow<String?>(null)
    val geminiMaskedKey: StateFlow<String?> = _geminiMaskedKey.asStateFlow()

    private val _geminiStatusText = MutableStateFlow("OFF")
    val geminiStatusText: StateFlow<String> = _geminiStatusText.asStateFlow()

    private val _isOpenRouterEnabled = MutableStateFlow(false)
    val isOpenRouterEnabled: StateFlow<Boolean> = _isOpenRouterEnabled.asStateFlow()

    private val _hasOpenRouterApiKey = MutableStateFlow(false)
    val hasOpenRouterApiKey: StateFlow<Boolean> = _hasOpenRouterApiKey.asStateFlow()

    private val _openRouterMaskedKey = MutableStateFlow<String?>(null)
    val openRouterMaskedKey: StateFlow<String?> = _openRouterMaskedKey.asStateFlow()

    private val _openRouterStatusText = MutableStateFlow("OFF")
    val openRouterStatusText: StateFlow<String> = _openRouterStatusText.asStateFlow()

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

    private val _indicatorSummary = MutableStateFlow(CHART_ONLY_INDICATOR_STATUS)
    val indicatorSummary: StateFlow<String> = _indicatorSummary.asStateFlow()

    fun setServiceRunning(running: Boolean) {
        _isServiceRunning.value = running
        if (!running) {
            activeScanJob?.cancel()
            activeScanJob = null
            autoMomentumTracker.reset()
            autoScheduler.onAutoModeDisabled()
            clearCachedGeminiOpinion()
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
        refreshIndicatorSummary()
        refreshGeminiSettingsState(context)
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
        @Suppress("UNUSED_PARAMETER") timeframe: CandleTimeframe = _autoTimeframe.value,
        @Suppress("UNUSED_PARAMETER") includePending: Boolean = false,
        signal: SignalResult? = null,
    ) {
        val indCheck = signal?.checkResults?.firstOrNull {
            it.id == com.example.model.CheckId.INDICATORS
        }
        _indicatorSummary.value = if (indCheck != null &&
            indCheck.vote != com.example.model.CheckVote.UNAVAILABLE
        ) {
            "Indicators: ${indCheck.reasonBn}"
        } else {
            CHART_ONLY_INDICATOR_STATUS
        }
    }

    fun refreshGeminiSettingsState(context: Context) {
        val enabled = GeminiSettingsStore.isEnabled(context)
        val hasKey = GeminiSettingsStore.hasApiKey(context)
        val preferredModel = if (hasKey) GeminiSettingsStore.getPreferredModel(context) else null
        geminiClient.seedCachedModel(preferredModel)
        _isGeminiEnabled.value = enabled
        _hasGeminiApiKey.value = hasKey
        _geminiMaskedKey.value = GeminiSettingsStore.getMaskedKey(context)

        val orEnabled = GeminiSettingsStore.isOpenRouterEnabled(context)
        val orHasKey = GeminiSettingsStore.hasOpenRouterApiKey(context)
        val orPreferredModel = if (orHasKey) GeminiSettingsStore.getOpenRouterPreferredModel(context) else null
        openRouterClient.seedCachedModel(orPreferredModel)
        _isOpenRouterEnabled.value = orEnabled
        _hasOpenRouterApiKey.value = orHasKey
        _openRouterMaskedKey.value = GeminiSettingsStore.getMaskedOpenRouterKey(context)
        _openRouterStatusText.value = when {
            !orEnabled -> "OFF"
            !orHasKey -> "Key missing"
            orPreferredModel != null -> orPreferredModel
            else -> "Ready"
        }

        _geminiStatusText.value = when {
            enabled && hasKey -> preferredModel ?: "Ready"
            enabled && !hasKey -> "Key missing"
            orEnabled && orHasKey -> AiProviderStatusFormatter.OPENROUTER_PREFIX + (orPreferredModel ?: "Ready")
            else -> "OFF"
        }
    }

    fun setGeminiEnabled(context: Context, enabled: Boolean) {
        GeminiSettingsStore.setEnabled(context, enabled)
        _isGeminiEnabled.value = enabled
        val hasKey = GeminiSettingsStore.hasApiKey(context)
        val preferredModel = if (hasKey) GeminiSettingsStore.getPreferredModel(context) else null
        geminiClient.seedCachedModel(preferredModel)
        _hasGeminiApiKey.value = hasKey
        _geminiMaskedKey.value = GeminiSettingsStore.getMaskedKey(context)
        if (!enabled) {
            if (!isOpenRouterReady()) clearCachedGeminiOpinion()
            _geminiStatusText.value = if (isOpenRouterReady()) {
                AiProviderStatusFormatter.OPENROUTER_PREFIX + (openRouterClient.getCachedModel() ?: "Ready")
            } else {
                "OFF"
            }
        } else if (!hasKey) {
            _geminiStatusText.value = "Key missing"
        } else {
            _geminiStatusText.value = preferredModel ?: "Ready"
        }
    }

    fun saveGeminiApiKey(context: Context, rawKey: String): Boolean {
        val saved = GeminiSettingsStore.saveApiKey(context, rawKey)
        if (!saved) {
            _geminiStatusText.value = "Key missing"
            return false
        }
        geminiClient.clearCachedModel()
        clearCachedGeminiOpinion()
        _hasGeminiApiKey.value = true
        _geminiMaskedKey.value = GeminiSettingsStore.getMaskedKey(context)
        _geminiStatusText.value = if (_isGeminiEnabled.value) "Ready" else {
            if (isOpenRouterReady()) {
                AiProviderStatusFormatter.OPENROUTER_PREFIX + (openRouterClient.getCachedModel() ?: "Ready")
            } else {
                "OFF"
            }
        }
        return true
    }

    fun clearGeminiApiKey(context: Context) {
        GeminiSettingsStore.clearApiKey(context)
        geminiClient.clearCachedModel()
        if (!isOpenRouterReady()) clearCachedGeminiOpinion()
        _hasGeminiApiKey.value = false
        _geminiMaskedKey.value = null
        _geminiStatusText.value = when {
            _isGeminiEnabled.value -> "Key missing"
            isOpenRouterReady() ->
                AiProviderStatusFormatter.OPENROUTER_PREFIX + (openRouterClient.getCachedModel() ?: "Ready")
            else -> "OFF"
        }
    }

    fun setOpenRouterEnabled(context: Context, enabled: Boolean) {
        GeminiSettingsStore.setOpenRouterEnabled(context, enabled)
        _isOpenRouterEnabled.value = enabled
        val hasKey = GeminiSettingsStore.hasOpenRouterApiKey(context)
        val preferredModel = if (hasKey) GeminiSettingsStore.getOpenRouterPreferredModel(context) else null
        openRouterClient.seedCachedModel(preferredModel)
        _hasOpenRouterApiKey.value = hasKey
        _openRouterMaskedKey.value = GeminiSettingsStore.getMaskedOpenRouterKey(context)
        _openRouterStatusText.value = when {
            !enabled -> "OFF"
            !hasKey -> "Key missing"
            preferredModel != null -> preferredModel
            else -> "Ready"
        }
        if (!enabled && !isGeminiReady()) {
            clearCachedGeminiOpinion()
            _geminiStatusText.value = if (_isGeminiEnabled.value) "Key missing" else "OFF"
        } else if (enabled && hasKey && !_isGeminiEnabled.value) {
            _geminiStatusText.value = AiProviderStatusFormatter.OPENROUTER_PREFIX + (preferredModel ?: "Ready")
        }
    }

    fun saveOpenRouterApiKey(context: Context, rawKey: String): Boolean {
        val saved = GeminiSettingsStore.saveOpenRouterApiKey(context, rawKey)
        if (!saved) {
            _openRouterStatusText.value = "Key missing"
            return false
        }
        openRouterClient.clearCachedModel()
        if (!isGeminiReady()) clearCachedGeminiOpinion()
        _hasOpenRouterApiKey.value = true
        _openRouterMaskedKey.value = GeminiSettingsStore.getMaskedOpenRouterKey(context)
        _openRouterStatusText.value = if (_isOpenRouterEnabled.value) "Ready" else "OFF"
        if (_isOpenRouterEnabled.value && !_isGeminiEnabled.value) {
            _geminiStatusText.value = AiProviderStatusFormatter.OPENROUTER_PREFIX + "Ready"
        }
        return true
    }

    fun clearOpenRouterApiKey(context: Context) {
        GeminiSettingsStore.clearOpenRouterApiKey(context)
        openRouterClient.clearCachedModel()
        if (!isGeminiReady()) clearCachedGeminiOpinion()
        _hasOpenRouterApiKey.value = false
        _openRouterMaskedKey.value = null
        _openRouterStatusText.value = if (_isOpenRouterEnabled.value) "Key missing" else "OFF"
        if (!_isGeminiEnabled.value) {
            _geminiStatusText.value = "OFF"
        }
    }

    fun isGeminiReady(): Boolean = _isGeminiEnabled.value && _hasGeminiApiKey.value

    fun isOpenRouterReady(): Boolean = _isOpenRouterEnabled.value && _hasOpenRouterApiKey.value

    fun isAnyAiReady(): Boolean = isGeminiReady() || isOpenRouterReady()

    private fun clearCachedGeminiOpinion() {
        synchronized(geminiLock) {
            cachedGeminiOpinion = null
        }
    }

    private fun consumeCachedGeminiOpinion(periodKey: String): GeminiOpinion? {
        synchronized(geminiLock) {
            val opinion = cachedGeminiOpinion
            cachedGeminiOpinion = null
            return opinion?.takeIf { it.periodKey == periodKey }
        }
    }

    private suspend fun fetchAiOpinionWithFallback(
        context: Context,
        bitmap: Bitmap,
        timeframe: CandleTimeframe,
        periodKey: String?,
        deadlineMillis: Long,
    ): Pair<GeminiCallResult?, String> {
        val appContext = context.applicationContext
        val geminiEnabled = _isGeminiEnabled.value
        val geminiKey = if (geminiEnabled) GeminiSettingsStore.getApiKey(appContext) else null
        val openRouterEnabled = _isOpenRouterEnabled.value
        val openRouterKey = if (openRouterEnabled) GeminiSettingsStore.getOpenRouterApiKey(appContext) else null

        if (!geminiEnabled && !openRouterEnabled) {
            return null to "OFF"
        }

        val hasGemini = geminiEnabled && geminiKey != null
        val hasOpenRouter = openRouterEnabled && openRouterKey != null

        if (geminiEnabled && geminiKey == null) {
            _geminiStatusText.value = "Key missing"
        }
        if (openRouterEnabled && openRouterKey == null) {
            _openRouterStatusText.value = "Key missing"
        }

        if (!hasGemini && !hasOpenRouter) {
            return if (geminiEnabled) {
                GeminiCallResult.Failure("Key missing") to "Key missing"
            } else {
                GeminiCallResult.Failure("Key missing") to
                    AiProviderStatusFormatter.formatOpenRouterOnlyFailure("Key missing")
            }
        }

        // Encode cropped 640px / quality 60 JPEG ONCE so racing providers share the payload safely.
        val jpegBase64 = try {
            withContext(Dispatchers.IO) {
                GeminiVisionClient.encodeScaledJpegBase64(bitmap)
            }
        } catch (_: Exception) {
            val status = when {
                hasGemini && hasOpenRouter ->
                    AiProviderStatusFormatter.formatCombinedFailure("image error", "image error")
                hasGemini -> AiProviderStatusFormatter.formatGeminiOnlyFailure("image error")
                else -> AiProviderStatusFormatter.formatOpenRouterOnlyFailure("image error")
            }
            return GeminiCallResult.Failure("Could not prepare chart image") to status
        }

        val geminiCall: (suspend () -> GeminiCallResult)? = if (geminiKey != null) {
            {
                geminiClient.analyzeEncodedJpeg(
                    jpegBase64 = jpegBase64,
                    apiKey = geminiKey,
                    timeframe = timeframe,
                    periodKey = periodKey,
                    deadlineMillis = deadlineMillis,
                    onModelCacheChanged = { model ->
                        if (model != null) {
                            GeminiSettingsStore.savePreferredModel(appContext, model)
                        } else {
                            GeminiSettingsStore.clearPreferredModel(appContext)
                        }
                    },
                )
            }
        } else {
            null
        }

        val openRouterCall: (suspend () -> GeminiCallResult)? = if (openRouterKey != null) {
            {
                val outcome = openRouterClient.analyzeEncodedJpeg(
                    jpegBase64 = jpegBase64,
                    apiKey = openRouterKey,
                    timeframe = timeframe,
                    periodKey = periodKey,
                    deadlineMillis = deadlineMillis,
                    onModelCacheChanged = { model ->
                        if (model != null) {
                            GeminiSettingsStore.saveOpenRouterPreferredModel(appContext, model)
                        } else {
                            GeminiSettingsStore.clearOpenRouterPreferredModel(appContext)
                        }
                    },
                )
                if (kotlinx.coroutines.currentCoroutineContext().isActive) {
                    when (outcome) {
                        is GeminiCallResult.Success -> {
                            _openRouterStatusText.value = outcome.modelUsed.ifBlank { "Ready" }
                        }
                        is GeminiCallResult.Failure -> {
                            _openRouterStatusText.value = outcome.userMessage
                        }
                    }
                }
                outcome
            }
        } else {
            null
        }

        return raceAiProviders(
            deadlineMillis = deadlineMillis,
            geminiCall = geminiCall,
            openRouterCall = openRouterCall,
        )
    }

    suspend fun fetchAndCacheGeminiOpinion(
        context: Context,
        periodStartMillis: Long,
        timeframe: CandleTimeframe,
        bitmap: Bitmap,
    ) {
        val periodKey = "${timeframe.shortLabel}:$periodStartMillis"
        val deadlineMillis = autoScheduler.aiDeadlineMillis(periodStartMillis, timeframe)
        try {
            if (!isAnyAiReady()) {
                if (_isGeminiEnabled.value && !_hasGeminiApiKey.value) {
                    _geminiStatusText.value = "Key missing"
                }
                if (_isOpenRouterEnabled.value && !_hasOpenRouterApiKey.value) {
                    _openRouterStatusText.value = "Key missing"
                }
                return
            }
            _geminiStatusText.value = "Checking..."
            val (result, statusText) = fetchAiOpinionWithFallback(
                context = context,
                bitmap = bitmap,
                timeframe = timeframe,
                periodKey = periodKey,
                deadlineMillis = deadlineMillis,
            )
            if (result is GeminiCallResult.Success) {
                val op = result.opinion
                synchronized(geminiLock) {
                    if (isAnyAiReady() && _autoTimeframe.value == timeframe) {
                        cachedGeminiOpinion = op
                    }
                }
            }
            _geminiStatusText.value = statusText
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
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
        clearCachedGeminiOpinion()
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
        geminiContext: Context? = null,
    ) {
        if (activeScanJob?.isActive == true) return

        activeScanJob = scope.launch {
            val captureOutcome = captureScreenFrame?.invoke()
                ?: ScreenCaptureOutcome.Failed("capture service unavailable")

            when (captureOutcome) {
                is ScreenCaptureOutcome.Failed -> {
                    // Restricted Live-Data Fallback: ONLY for capture-permission or capture-failure errors
                    _scanState.value = BubbleScanState.Scanning(stepIndex = 0, isScreenMode = false)

                    val fetchDeferred = async {
                        client.fetchClosed1mCandles(YahooFinanceClient.FIXED_FALLBACK_SYMBOL)
                    }

                    delay(800L)
                    _scanState.value = BubbleScanState.Scanning(stepIndex = 1, isScreenMode = false)
                    delay(800L)
                    _scanState.value = BubbleScanState.Scanning(stepIndex = 2, isScreenMode = false)
                    delay(800L)

                    val englishFailureReason = "Screen capture unavailable: ${captureOutcome.reason}"
                    val liveResult = when (val fetchResult = fetchDeferred.await()) {
                        is YahooFetchResult.Success -> {
                            SignalAnalyzer.analyze(
                                closedCandles = fetchResult.candles,
                                screenFailureReason = englishFailureReason,
                            )
                        }
                        is YahooFetchResult.Failure -> {
                            SignalAnalyzer.unavailableResult(
                                detail = fetchResult.reason,
                                screenFailureReason = englishFailureReason,
                            )
                        }
                    }

                    val manualTf = _autoTimeframe.value
                    val liveResultWithTf = liveResult.copy(timeframeLabel = manualTf.shortLabel)
                    _lastSignal.value = liveResultWithTf
                    _scanState.value = BubbleScanState.Result(liveResultWithTf)
                    recordSignalHistory(geminiContext, liveResultWithTf, manualTf)
                    notifyVoiceIfEnabled(liveResultWithTf)
                }

                is ScreenCaptureOutcome.Captured -> {
                    val capturedBitmap = captureOutcome.bitmap
                    val shouldCallAi = geminiContext != null && isAnyAiReady()
                    if (geminiContext != null && !shouldCallAi) {
                        if (_isGeminiEnabled.value && !_hasGeminiApiKey.value) {
                            _geminiStatusText.value = "Key missing"
                        }
                        if (_isOpenRouterEnabled.value && !_hasOpenRouterApiKey.value) {
                            _openRouterStatusText.value = "Key missing"
                        }
                    }
                    val aiBitmapCopy = if (shouldCallAi) {
                        try {
                            capturedBitmap.copy(capturedBitmap.config ?: Bitmap.Config.ARGB_8888, false)
                        } catch (_: Exception) {
                            null
                        }
                    } else {
                        null
                    }

                    val manualTf = _autoTimeframe.value
                    val appContext = geminiContext?.applicationContext
                    val aiDeferred = if (shouldCallAi && aiBitmapCopy != null && appContext != null) {
                        val manualDeadlineMillis = System.currentTimeMillis() + MANUAL_GEMINI_TIMEOUT_MS
                        _geminiStatusText.value = "Checking..."
                        async(Dispatchers.IO) {
                            try {
                                withTimeoutOrNull(MANUAL_GEMINI_TIMEOUT_MS) {
                                    fetchAiOpinionWithFallback(
                                        context = appContext,
                                        bitmap = aiBitmapCopy,
                                        timeframe = manualTf,
                                        periodKey = null,
                                        deadlineMillis = manualDeadlineMillis,
                                    )
                                } ?: (GeminiCallResult.Failure("timeout") to
                                    AiProviderStatusFormatter.formatCombinedFailure("timeout", "timeout"))
                            } finally {
                                if (!aiBitmapCopy.isRecycled) {
                                    aiBitmapCopy.recycle()
                                }
                            }
                        }
                    } else {
                        null
                    }

                    _scanState.value = BubbleScanState.Scanning(stepIndex = 0, isScreenMode = true)

                    val analysisDeferred = async(Dispatchers.Default) {
                        analyzeCapturedBitmap(capturedBitmap)
                    }

                    delay(800L)
                    _scanState.value = BubbleScanState.Scanning(stepIndex = 1, isScreenMode = true)
                    val (pairLabel, chartOutcome) = analysisDeferred.await()
                    delay(800L)

                    when (chartOutcome) {
                        is ScreenChartOutcome.Success -> {
                            _scanState.value = BubbleScanState.Scanning(stepIndex = 2, isScreenMode = true)
                            delay(800L)
                            val localSignal = chartOutcome.signal.copy(
                                expiryLabel = manualTf.expiryLabel,
                                timeframeLabel = manualTf.shortLabel,
                            )
                            val aiPair = aiDeferred?.await()
                            val geminiOpinion = if (aiPair != null) {
                                _geminiStatusText.value = aiPair.second
                                (aiPair.first as? GeminiCallResult.Success)?.opinion
                            } else {
                                null
                            }
                            // v1.9: do NOT satisfy check (d) with computed IndicatorEngine values
                            val finalSignal = GeminiSignalCombiner.combine(localSignal, geminiOpinion)
                            refreshIndicatorSummary(signal = finalSignal)
                            _lastSignal.value = finalSignal
                            _scanState.value = BubbleScanState.Result(finalSignal)
                            recordSignalHistory(geminiContext, finalSignal, manualTf)
                            notifyVoiceIfEnabled(finalSignal)
                        }

                        is ScreenChartOutcome.NoChart, is ScreenChartOutcome.Failure -> {
                            aiDeferred?.cancel()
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
                    val priceResult = PriceOcrDetector.detect(captureOutcome.bitmap)
                    val snapshot = ScreenChartAnalyzer.extractRightmostCandleSnapshot(
                        bitmap = captureOutcome.bitmap,
                        pairLabel = ocrResult.pairLabel,
                    )
                    Triple(ocrResult.pairLabel, priceResult, snapshot)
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
                return
            }
            val (pairLabel, chartOutcome) = withContext(Dispatchers.Default) {
                analyzeCapturedBitmap(captureOutcome.bitmap)
            }
            if (!_isServiceRunning.value || !_isAutoModeEnabled.value) return
            if (activeScanJob?.isActive == true) return

            when (chartOutcome) {
                is ScreenChartOutcome.Success -> {
                    // v1.9: ALWAYS ignore the live unclosed candle and NEVER use computed IndicatorEngine values
                    val nextCandleOpenMillis = periodStartMillis + timeframe.periodMs
                    val periodKey = "${timeframe.shortLabel}:$periodStartMillis"
                    val cachedOpinion = consumeCachedGeminiOpinion(periodKey)
                    val combinedSignal = GeminiSignalCombiner.combine(
                        localSignal = chartOutcome.signal.copy(
                            enterAtMillis = nextCandleOpenMillis,
                            endsAtMillis = nextCandleOpenMillis + timeframe.periodMs,
                            expiryLabel = timeframe.expiryLabel,
                            timeframeLabel = timeframe.shortLabel,
                        ),
                        geminiOpinion = cachedOpinion,
                    )
                    refreshIndicatorSummary(signal = combinedSignal)
                    val minuteIndex = AutoCandleScheduler.minuteOf(periodStartMillis + timeframe.triggerOffsetMs)
                    _lastSignal.value = combinedSignal
                    _scanState.value = BubbleScanState.Result(combinedSignal)
                    recordSignalHistory(historyContext, combinedSignal, timeframe)
                    notifyVoiceIfEnabled(
                        signal = combinedSignal,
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
    ): Pair<String, ScreenChartOutcome> {
        val (pair, outcome, _) = analyzeCapturedBitmapWithLiveCandle(
            capturedBitmap = capturedBitmap,
            extractLiveCandle = false,
        )
        return pair to outcome
    }

    private suspend fun analyzeCapturedBitmapWithLiveCandle(
        capturedBitmap: Bitmap,
        extractLiveCandle: Boolean = true,
    ): Triple<String, ScreenChartOutcome, LiveCandleSnapshot?> {
        return try {
            val ocrResult = PairOcrDetector.detectPairAndAxis(capturedBitmap)
            val detectedPrice = PriceOcrDetector.detect(capturedBitmap)
            val liveCandle = if (extractLiveCandle) {
                ScreenChartAnalyzer.extractRightmostCandleSnapshot(
                    bitmap = capturedBitmap,
                    pairLabel = ocrResult.pairLabel,
                )
            } else {
                null
            }
            val chartOutcome = ScreenChartAnalyzer.analyzeBitmap(
                bitmap = capturedBitmap,
                detectedPairLabel = ocrResult.pairLabel,
                hasRoundNumberLevel = ocrResult.hasRoundNumberLevel,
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
            Triple(ocrResult.pairLabel, pricedOutcome, liveCandle)
        } finally {
            if (!capturedBitmap.isRecycled) {
                capturedBitmap.recycle()
            }
        }
    }

    private const val MANUAL_GEMINI_TIMEOUT_MS = 20_000L
    private const val CHART_ONLY_INDICATOR_STATUS = "Indicators: দেখা যাচ্ছে না (chart only)"
}
