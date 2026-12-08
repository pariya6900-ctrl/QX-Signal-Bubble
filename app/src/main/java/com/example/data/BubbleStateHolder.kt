package com.example.data

import android.graphics.Bitmap
import com.example.domain.ScreenChartAnalyzer
import com.example.domain.SignalAnalyzer
import com.example.model.BubbleScanState
import com.example.model.SignalResult
import com.example.model.TradingPair
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

object BubbleStateHolder {
    private val client = YahooFinanceClient()
    private var activeScanJob: Job? = null

    private val _selectedPair = MutableStateFlow(TradingPair.EUR_JPY)
    val selectedPair: StateFlow<TradingPair> = _selectedPair.asStateFlow()

    private val _isServiceRunning = MutableStateFlow(false)
    val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

    private val _isExpanded = MutableStateFlow(false)
    val isExpanded: StateFlow<Boolean> = _isExpanded.asStateFlow()

    private val _scanState = MutableStateFlow<BubbleScanState>(BubbleScanState.Idle)
    val scanState: StateFlow<BubbleScanState> = _scanState.asStateFlow()

    private val _lastSignal = MutableStateFlow<SignalResult?>(null)
    val lastSignal: StateFlow<SignalResult?> = _lastSignal.asStateFlow()

    fun selectPair(pair: TradingPair) {
        if (_selectedPair.value == pair) return
        _selectedPair.value = pair
        if (_scanState.value !is BubbleScanState.Scanning) {
            _scanState.value = BubbleScanState.Idle
        }
    }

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
        captureScreenBitmap: (suspend () -> Bitmap?)? = null,
    ) {
        if (activeScanJob?.isActive == true) return
        val targetPair = _selectedPair.value

        activeScanJob = scope.launch {
            val capturedBitmap = captureScreenBitmap?.invoke()
            val hasCapturedFrame = capturedBitmap != null

            _scanState.value = BubbleScanState.Scanning(
                stepIndex = 0,
                pair = targetPair,
                isScreenMode = hasCapturedFrame,
            )

            val screenAnalysisDeferred = async(Dispatchers.Default) {
                if (capturedBitmap != null) {
                    try {
                        ScreenChartAnalyzer.analyzeBitmap(capturedBitmap, targetPair)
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
            val screenResult = screenAnalysisDeferred.await()

            if (screenResult != null) {
                _scanState.value = BubbleScanState.Scanning(
                    stepIndex = 1,
                    pair = targetPair,
                    isScreenMode = true,
                )
                delay(800L)
                _scanState.value = BubbleScanState.Scanning(
                    stepIndex = 2,
                    pair = targetPair,
                    isScreenMode = true,
                )
                delay(800L)

                _lastSignal.value = screenResult
                _scanState.value = BubbleScanState.Result(screenResult)
            } else {
                // Fallback to live Yahoo Finance 1m candle analysis
                val fetchDeferred = async {
                    client.fetchClosed1mCandles(targetPair)
                }

                _scanState.value = BubbleScanState.Scanning(
                    stepIndex = 1,
                    pair = targetPair,
                    isScreenMode = false,
                )
                delay(800L)
                _scanState.value = BubbleScanState.Scanning(
                    stepIndex = 2,
                    pair = targetPair,
                    isScreenMode = false,
                )
                delay(800L)

                val liveResult = when (val fetchResult = fetchDeferred.await()) {
                    is YahooFetchResult.Success -> {
                        SignalAnalyzer.analyze(targetPair, fetchResult.candles)
                    }
                    is YahooFetchResult.Failure -> {
                        SignalAnalyzer.unavailableResult(targetPair, fetchResult.reason)
                    }
                }

                _lastSignal.value = liveResult
                _scanState.value = BubbleScanState.Result(liveResult)
            }
        }
    }
}
