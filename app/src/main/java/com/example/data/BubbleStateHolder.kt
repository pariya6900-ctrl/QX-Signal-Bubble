package com.example.data

import android.graphics.Bitmap
import com.example.domain.PairOcrDetector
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
    private val client = YahooFinanceClient()
    private var activeScanJob: Job? = null

    private val _isServiceRunning = MutableStateFlow(false)
    val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

    private val _isExpanded = MutableStateFlow(false)
    val isExpanded: StateFlow<Boolean> = _isExpanded.asStateFlow()

    private val _scanState = MutableStateFlow<BubbleScanState>(BubbleScanState.Idle)
    val scanState: StateFlow<BubbleScanState> = _scanState.asStateFlow()

    private val _lastSignal = MutableStateFlow<SignalResult?>(null)
    val lastSignal: StateFlow<SignalResult?> = _lastSignal.asStateFlow()

    fun setServiceRunning(running: Boolean) {
        _isServiceRunning.value = running
        if (!running) {
            activeScanJob?.cancel()
            activeScanJob = null
            _isExpanded.value = false
            _scanState.value = BubbleScanState.Idle
        }
    }

    fun setExpanded(expanded: Boolean) {
        _isExpanded.value = expanded
    }

    fun triggerPredict(
        scope: CoroutineScope,
        captureScreenFrame: (suspend () -> ScreenCaptureOutcome)? = null,
    ) {
        if (activeScanJob?.isActive == true) return

        activeScanJob = scope.launch {
            val captureOutcome = captureScreenFrame?.invoke()
                ?: ScreenCaptureOutcome.Failed("capture service unavailable")

            val capturedBitmap = (captureOutcome as? ScreenCaptureOutcome.Captured)?.bitmap
            val initialFailureReason = (captureOutcome as? ScreenCaptureOutcome.Failed)?.reason

            _scanState.value = BubbleScanState.Scanning(
                stepIndex = 0,
                isScreenMode = capturedBitmap != null,
            )

            var screenFailureReason = initialFailureReason
            val screenSignalDeferred = async(Dispatchers.Default) {
                if (capturedBitmap != null) {
                    try {
                        val ocrJob = async { PairOcrDetector.detectPairLabel(capturedBitmap) }
                        val pairLabel = ocrJob.await()
                        when (val chartOutcome = ScreenChartAnalyzer.analyzeBitmap(capturedBitmap, pairLabel)) {
                            is ScreenChartOutcome.Success -> chartOutcome.signal
                            is ScreenChartOutcome.Failure -> {
                                screenFailureReason = chartOutcome.reason
                                null
                            }
                        }
                    } finally {
                        if (!capturedBitmap.isRecycled) {
                            capturedBitmap.recycle()
                        }
                    }
                } else {
                    null
                }
            }

            delay(800L)
            val screenResult = screenSignalDeferred.await()

            if (screenResult != null) {
                _scanState.value = BubbleScanState.Scanning(stepIndex = 1, isScreenMode = true)
                delay(800L)
                _scanState.value = BubbleScanState.Scanning(stepIndex = 2, isScreenMode = true)
                delay(800L)

                _lastSignal.value = screenResult
                _scanState.value = BubbleScanState.Result(screenResult)
            } else {
                // Fallback to fixed EUR/JPY Yahoo Finance live data with explicit screen failure reason
                val fetchDeferred = async {
                    client.fetchClosed1mCandles(YahooFinanceClient.FIXED_FALLBACK_SYMBOL)
                }

                _scanState.value = BubbleScanState.Scanning(stepIndex = 1, isScreenMode = false)
                delay(800L)
                _scanState.value = BubbleScanState.Scanning(stepIndex = 2, isScreenMode = false)
                delay(800L)

                val formattedScreenError = "Screen পড়া যায়নি: ${screenFailureReason ?: "chart not found"}"
                val liveResult = when (val fetchResult = fetchDeferred.await()) {
                    is YahooFetchResult.Success -> {
                        SignalAnalyzer.analyze(
                            closedCandles = fetchResult.candles,
                            screenFailureReason = formattedScreenError,
                        )
                    }
                    is YahooFetchResult.Failure -> {
                        SignalAnalyzer.unavailableResult(
                            detail = fetchResult.reason,
                            screenFailureReason = formattedScreenError,
                        )
                    }
                }

                _lastSignal.value = liveResult
                _scanState.value = BubbleScanState.Result(liveResult)
            }
        }
    }
}
