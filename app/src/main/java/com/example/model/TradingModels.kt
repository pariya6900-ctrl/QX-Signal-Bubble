package com.example.model

enum class TradingPair(
    val displayName: String,
    val yahooSymbol: String,
    val decimals: Int,
) {
    EUR_JPY("EUR/JPY", "EURJPY=X", 3),
    EUR_USD("EUR/USD", "EURUSD=X", 5),
    GBP_USD("GBP/USD", "GBPUSD=X", 5),
    USD_JPY("USD/JPY", "USDJPY=X", 3),
    GBP_JPY("GBP/JPY", "GBPJPY=X", 3),
    AUD_CAD("AUD/CAD", "AUDCAD=X", 5);

    fun formatPrice(price: Double): String = String.format(java.util.Locale.US, "%.${decimals}f", price)
}

data class Candle(
    val timestampSec: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
)

enum class SignalDirection {
    CALL,
    PUT,
    WAIT,
}

enum class AnalysisSource {
    SCREEN_ANALYSIS,
    LIVE_DATA,
    UNAVAILABLE,
}

data class IndicatorSnapshot(
    val lastClose: Double,
    val ema9: Double,
    val ema20: Double,
    val ema50: Double,
    val rsi14: Double,
    val rsiPrev: Double,
    val avgRange: Double,
    val nearestResistance: Double?,
    val nearestSupport: Double?,
)

data class SignalResult(
    val pair: TradingPair,
    val direction: SignalDirection,
    val confidencePercent: Int,
    val signalTimeMillis: Long,
    val enterAtMillis: Long,
    val endsAtMillis: Long,
    val expiryLabel: String = "1 minute",
    val isLiveData: Boolean,
    val lastCandleTimeSec: Long?,
    val lastCandlePrice: Double?,
    val reasons: List<String>,
    val failedReasons: List<String>,
    val indicators: IndicatorSnapshot? = null,
    val source: AnalysisSource = if (isLiveData) AnalysisSource.LIVE_DATA else AnalysisSource.UNAVAILABLE,
    val detectedCandleSequence: String? = null,
    val chartZoneSummary: String? = null,
)

sealed interface BubbleScanState {
    data object Idle : BubbleScanState
    data class Scanning(val stepIndex: Int, val pair: TradingPair, val isScreenMode: Boolean = false) : BubbleScanState
    data class Result(val signal: SignalResult) : BubbleScanState
}
