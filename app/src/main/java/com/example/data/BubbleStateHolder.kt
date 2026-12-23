package com.example.data

import android.content.Context
import android.graphics.Bitmap
import com.example.domain.AiProviderStatusFormatter
import com.example.domain.AutoCandleScheduler
import com.example.domain.AutoMomentumTracker
import com.example.domain.GeminiCallResult
import com.example.domain.GeminiOpinion
import com.example.domain.GeminiSignalCombiner
import com.example.domain.LiveCandleSnapshot
import com.example.domain.PairOcrDetector
import com.example.domain.PriceOcrDetector
import com.example.domain.ScreenChartAnalyzer
import com.example.domain.ScreenChartOutcome
import com.example.domain.SignalAnalyzer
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
        refreshGeminiSettingsState(context)
        if (_isAutoModeEnabled.value) {
            updateAutoCountdown(nowMillis)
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
    ): Pair<GeminiCallResult?, String> {
        val appContext = context.applicationContext
        val geminiEnabled = _isGeminiEnabled.value
        val geminiKey = if (geminiEnabled) GeminiSettingsStore.getApiKey(appContext) else null
        val openRouterEnabled = _isOpenRouterEnabled.value
        val openRouterKey = if (openRouterEnabled) GeminiSettingsStore.getOpenRouterApiKey(appContext) else null

        if (!geminiEnabled && !openRouterEnabled) {
            return null to "OFF"
        }

        // 1) Try Gemini first if enabled and key is saved
        var geminiFailureMessage: String? = null
        if (geminiEnabled) {
            if (geminiKey == null) {
                geminiFailureMessage = "Key missing"
            } else {
                when (val gResult = geminiClient.analyzeChartBitmap(
                    bitmap = bitmap,
                    apiKey = geminiKey,
                    timeframe = timeframe,
                    periodKey = periodKey,
                    onModelCacheChanged = { model ->
                        if (model != null) {
                            GeminiSettingsStore.savePreferredModel(appContext, model)
                        } else {
                            GeminiSettingsStore.clearPreferredModel(appContext)
                        }
                    },
                )) {
                    is GeminiCallResult.Success -> {
                        val status = AiProviderStatusFormatter.formatSuccessStatus(gResult)
                        return gResult to status
                    }
                    is GeminiCallResult.Failure -> {
                        geminiFailureMessage = gResult.userMessage
                    }
                }
            }
        }

        // 2) Fallback to OpenRouter if enabled and key is saved (even if Gemini failed/no key/OFF)
        if (openRouterEnabled && openRouterKey != null) {
            when (val oResult = openRouterClient.analyzeChartBitmap(
                bitmap = bitmap,
                apiKey = openRouterKey,
                timeframe = timeframe,
                periodKey = periodKey,
                onModelCacheChanged = { model ->
                    if (model != null) {
                        GeminiSettingsStore.saveOpenRouterPreferredModel(appContext, model)
                    } else {
                        GeminiSettingsStore.clearOpenRouterPreferredModel(appContext)
                    }
                },
            )) {
                is GeminiCallResult.Success -> {
                    _openRouterStatusText.value = oResult.modelUsed.ifBlank { "Ready" }
                    val status = AiProviderStatusFormatter.formatSuccessStatus(oResult)
                    return oResult to status
                }
                is GeminiCallResult.Failure -> {
                    _openRouterStatusText.value = oResult.userMessage
                    val combinedStatus = if (geminiEnabled && geminiFailureMessage != null) {
                        AiProviderStatusFormatter.formatCombinedFailure(
                            geminiReason = geminiFailureMessage,
                            openRouterReason = oResult.userMessage,
                        )
                    } else {
                        AiProviderStatusFormatter.formatOpenRouterOnlyFailure(oResult.userMessage)
                    }
                    return oResult to combinedStatus
                }
            }
        }

        // OpenRouter is OFF or has no key: preserve exact Gemini-only behavior and status
        if (geminiEnabled) {
            val gMsg = geminiFailureMessage ?: "Gemini request failed"
            if (openRouterEnabled && openRouterKey == null) {
                _openRouterStatusText.value = "Key missing"
            }
            return GeminiCallResult.Failure(gMsg) to gMsg
        }

        _openRouterStatusText.value = "Key missing"
        return GeminiCallResult.Failure("Key missing") to AiProviderStatusFormatter.formatOpenRouterOnlyFailure("Key missing")
    }

    suspend fun fetchAndCacheGeminiOpinion(
        context: Context,
        periodStartMillis: Long,
        timeframe: CandleTimeframe,
        bitmap: Bitmap,
    ) {
        val periodKey = "${timeframe.shortLabel}:$periodStartMillis"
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

                    _lastSignal.value = liveResult
                    _scanState.value = BubbleScanState.Result(liveResult)
                    notifyVoiceIfEnabled(liveResult)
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
                        _geminiStatusText.value = "Checking..."
                        async(Dispatchers.IO) {
                            try {
                                withTimeoutOrNull(MANUAL_GEMINI_TIMEOUT_MS) {
                                    fetchAiOpinionWithFallback(
                                        context = appContext,
                                        bitmap = aiBitmapCopy,
                                        timeframe = manualTf,
                                        periodKey = null,
                                    )
                                } ?: (GeminiCallResult.Failure("AI timed out") to "AI timed out")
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
                            val aiPair = aiDeferred?.await()
                            val geminiOpinion = if (aiPair != null) {
                                _geminiStatusText.value = aiPair.second
                                (aiPair.first as? GeminiCallResult.Success)?.opinion
                            } else {
                                null
                            }
                            val finalSignal = GeminiSignalCombiner.combine(chartOutcome.signal, geminiOpinion)
                            _lastSignal.value = finalSignal
                            _scanState.value = BubbleScanState.Result(finalSignal)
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
            val liveSnapshot = withContext(Dispatchers.Default) {
                try {
                    val ocrResult = PairOcrDetector.detectPairAndAxis(captureOutcome.bitmap)
                    ScreenChartAnalyzer.extractRightmostCandleSnapshot(
                        bitmap = captureOutcome.bitmap,
                        pairLabel = ocrResult.pairLabel,
                    )
                } finally {
                    if (!captureOutcome.bitmap.isRecycled) {
                        captureOutcome.bitmap.recycle()
                    }
                }
            }
            if (!_isServiceRunning.value || !_isAutoModeEnabled.value) return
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
            val (pairLabel, chartOutcome, liveSnapshot) = withContext(Dispatchers.Default) {
                analyzeCapturedBitmapWithLiveCandle(captureOutcome.bitmap)
            }
            if (!_isServiceRunning.value || !_isAutoModeEnabled.value) return
            if (activeScanJob?.isActive == true) return

            when (chartOutcome) {
                is ScreenChartOutcome.Success -> {
                    val baseWithMomentum = if (liveSnapshot != null) {
                        val assessment = autoMomentumTracker.recordAndAssess(liveSnapshot)
                        autoMomentumTracker.applyToSignal(chartOutcome.signal, assessment)
                    } else {
                        chartOutcome.signal.copy(
                            shortReason = AutoMomentumTracker.deriveShortReason(chartOutcome.signal),
                        )
                    }
                    val nextCandleOpenMillis = periodStartMillis + timeframe.periodMs
                    val periodKey = "${timeframe.shortLabel}:$periodStartMillis"
                    // Non-blocking synchronous read of any Gemini opinion pre-fetched for THIS candle
                    val cachedOpinion = consumeCachedGeminiOpinion(periodKey)
                    val combinedSignal = GeminiSignalCombiner.combine(
                        localSignal = baseWithMomentum.copy(
                            enterAtMillis = nextCandleOpenMillis,
                            endsAtMillis = nextCandleOpenMillis + timeframe.periodMs,
                            expiryLabel = timeframe.expiryLabel,
                        ),
                        geminiOpinion = cachedOpinion,
                    )
                    val minuteIndex = AutoCandleScheduler.minuteOf(periodStartMillis + timeframe.triggerOffsetMs)
                    _lastSignal.value = combinedSignal
                    _scanState.value = BubbleScanState.Result(combinedSignal)
                    notifyVoiceIfEnabled(
                        signal = combinedSignal,
                        scheduledMinuteIndex = minuteIndex,
                        periodKey = periodKey,
                    )
                    // Start fresh momentum tracking for the next candle period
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

    private const val MANUAL_GEMINI_TIMEOUT_MS = 10_000L
}
