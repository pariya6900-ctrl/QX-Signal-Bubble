package com.example.data

import android.graphics.Bitmap
import com.example.domain.PairOcrDetector
import com.example.domain.PriceOcrDetector
import com.example.domain.ScreenChartAnalyzer
import com.example.domain.ScreenChartOutcome
import com.example.domain.SignalAnalyzer
import com.example.model.BubbleScanState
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

sealed interface ScreenCaptureOutcome {
    data class Captured(val bitmap: Bitmap) : ScreenCaptureOutcome
    data class Failed(val reason: String) : ScreenCaptureOutcome
}

object BubbleStateHolder {
    const val AUTO_SCAN_INTERVAL_MS = 5_000L

    private val client = YahooFinanceClient()
    private var activeScanJob: Job? = null
    private var voiceAnnouncementListener: ((SignalResult) -> Unit)? = null

    private val _isServiceRunning = MutableStateFlow(false)
    val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

    private val _isExpanded = MutableStateFlow(false)
    val isExpanded: StateFlow<Boolean> = _isExpanded.asStateFlow()

    private val _isAutoModeEnabled = MutableStateFlow(false)
    val isAutoModeEnabled: StateFlow<Boolean> = _isAutoModeEnabled.asStateFlow()

    private val _isVoiceEnabled = MutableStateFlow(true)
    val isVoiceEnabled: StateFlow<Boolean> = _isVoiceEnabled.asStateFlow()

    private val _isAutoScanning = MutableStateFlow(false)
    val isAutoScanning: StateFlow<Boolean> = _isAutoScanning.asStateFlow()

    private val _scanState = MutableStateFlow<BubbleScanState>(BubbleScanState.Idle)
    val scanState: StateFlow<BubbleScanState> = _scanState.asStateFlow()

    private val _lastSignal = MutableStateFlow<SignalResult?>(null)
    val lastSignal: StateFlow<SignalResult?> = _lastSignal.asStateFlow()

    fun setServiceRunning(running: Boolean) {
        _isServiceRunning.value = running
        if (!running) {
            activeScanJob?.cancel()
            activeScanJob = null
            _isAutoScanning.value = false
            _isExpanded.value = false
            _scanState.value = BubbleScanState.Idle
        }
    }

    fun setExpanded(expanded: Boolean) {
        _isExpanded.value = expanded
    }

    fun setAutoModeEnabled(enabled: Boolean) {
        _isAutoModeEnabled.value = enabled
        if (!enabled) {
            _isAutoScanning.value = false
        }
    }

    fun setVoiceEnabled(enabled: Boolean) {
        _isVoiceEnabled.value = enabled
    }

    fun setVoiceAnnouncementListener(listener: ((SignalResult) -> Unit)?) {
        voiceAnnouncementListener = listener
    }

    private fun notifyVoiceIfEnabled(signal: SignalResult) {
        if (_isVoiceEnabled.value && _isServiceRunning.value) {
            voiceAnnouncementListener?.invoke(signal)
        }
    }

    fun triggerPredict(
        scope: CoroutineScope,
        captureScreenFrame: (suspend () -> ScreenCaptureOutcome)? = null,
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
                            _lastSignal.value = chartOutcome.signal
                            _scanState.value = BubbleScanState.Result(chartOutcome.signal)
                            notifyVoiceIfEnabled(chartOutcome.signal)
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
     * Runs one quiet Auto Mode scan cycle using the persistent MediaProjection.
     * Never triggers permission dialogs, live-data fallback, or the full-screen radar animation.
     */
    suspend fun runAutoScanCycle(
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
            val (pairLabel, chartOutcome) = kotlinx.coroutines.withContext(Dispatchers.Default) {
                analyzeCapturedBitmap(captureOutcome.bitmap)
            }
            if (!_isServiceRunning.value || !_isAutoModeEnabled.value) return
            if (activeScanJob?.isActive == true) return

            when (chartOutcome) {
                is ScreenChartOutcome.Success -> {
                    _lastSignal.value = chartOutcome.signal
                    _scanState.value = BubbleScanState.Result(chartOutcome.signal)
                    notifyVoiceIfEnabled(chartOutcome.signal)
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
        return try {
            val ocrResult = PairOcrDetector.detectPairAndAxis(capturedBitmap)
            val detectedPrice = PriceOcrDetector.detect(capturedBitmap)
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
            ocrResult.pairLabel to pricedOutcome
        } finally {
            if (!capturedBitmap.isRecycled) {
                capturedBitmap.recycle()
            }
        }
    }
}
