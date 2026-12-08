package com.example.data

import com.example.domain.SignalAnalyzer
import com.example.model.BubbleScanState
import com.example.model.SignalResult
import com.example.model.TradingPair
import kotlinx.coroutines.CoroutineScope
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
        // If not actively scanning, return card to ready state when switching pairs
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

    fun triggerPredict(scope: CoroutineScope) {
        if (activeScanJob?.isActive == true) return
        val targetPair = _selectedPair.value

        activeScanJob = scope.launch {
            val fetchDeferred = async {
                client.fetchClosed1mCandles(targetPair)
            }

            // 2.4-second staged scanning effect while live candles load in parallel
            _scanState.value = BubbleScanState.Scanning(stepIndex = 0, pair = targetPair)
            delay(800L)
            _scanState.value = BubbleScanState.Scanning(stepIndex = 1, pair = targetPair)
            delay(800L)
            _scanState.value = BubbleScanState.Scanning(stepIndex = 2, pair = targetPair)
            delay(800L)

            val result = when (val fetchResult = fetchDeferred.await()) {
                is YahooFetchResult.Success -> {
                    SignalAnalyzer.analyze(targetPair, fetchResult.candles)
                }
                is YahooFetchResult.Failure -> {
                    SignalAnalyzer.unavailableResult(targetPair, fetchResult.reason)
                }
            }

            _lastSignal.value = result
            _scanState.value = BubbleScanState.Result(result)
        }
    }
}
