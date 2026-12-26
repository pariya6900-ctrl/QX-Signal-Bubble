package com.example.model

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

enum class CheckId(val orderNumberBn: String, val labelBn: String) {
    TREND("১", "ট্রেন্ড"),
    SUPPORT_RESISTANCE("২", "S/R"),
    PATTERN_3_CANDLE("৩", "প্যাটার্ন"),
    INDICATORS("৪", "RSI/EMA/MACD"),
}

enum class CheckVote {
    CALL,
    PUT,
    NEUTRAL,
    UNAVAILABLE,
}

data class SignalCheckResult(
    val id: CheckId,
    val vote: CheckVote,
    val strongDisagree: Boolean = false,
    val reasonBn: String,
) {
    fun formatLineBn(): String = "${id.orderNumberBn}) ${id.labelBn}: $reasonBn"
}

enum class CandleTimeframe(
    val minutes: Int,
    val shortLabel: String,
    val expiryLabel: String,
    val scheduleHint: String,
) {
    M1(minutes = 1, shortLabel = "1m", expiryLabel = "1 minute", scheduleHint = ":55"),
    M2(minutes = 2, shortLabel = "2m", expiryLabel = "2 minutes", scheduleHint = "1:55 / 3:55"),
    M5(minutes = 5, shortLabel = "5m", expiryLabel = "5 minutes", scheduleHint = "4:55 / 9:55");

    val periodMs: Long get() = minutes.toLong() * 60_000L
    val triggerOffsetMs: Long get() = periodMs - 5_000L
    val aiStartBeforeCloseMs: Long
        get() = when (this) {
            M1 -> 40_000L
            M2 -> 80_000L
            M5 -> 150_000L
        }
    val aiDeadlineBeforeCloseMs: Long get() = 6_000L
    val geminiOffsetMs: Long get() = (periodMs - aiStartBeforeCloseMs).coerceAtLeast(0L)

    companion object {
        val DEFAULT: CandleTimeframe = M1

        fun fromMinutes(minutes: Int): CandleTimeframe =
            entries.firstOrNull { it.minutes == minutes } ?: DEFAULT
    }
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
    val detectedPairLabel: String,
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
    val screenFailureReason: String? = null,
    val matchedPatternName: String? = null,
    val proximityWarning: String? = null,
    val currentPriceLabel: String? = null,
    val shortReason: String? = null,
    val checkReasonsBn: List<String> = emptyList(),
    val checkResults: List<SignalCheckResult> = emptyList(),
    val visibleClosedCandleCount: Int? = null,
    val isChartClear: Boolean = true,
    val nearResistance: Boolean = false,
    val nearSupport: Boolean = false,
    val timeframeLabel: String? = null,
)

sealed interface BubbleScanState {
    data object Idle : BubbleScanState
    data class Scanning(val stepIndex: Int, val isScreenMode: Boolean = false) : BubbleScanState
    data class Result(val signal: SignalResult) : BubbleScanState
    data class NoChart(
        val title: String = "NO CHART FOUND",
        val messageBn: String = "কোনো চার্ট দেখতে পাচ্ছি না — Quotex chart খুলে আবার চাপুন",
        val messageEn: String = "No chart visible — open a Quotex chart and tap again.",
        val detectedPairLabel: String? = null,
    ) : BubbleScanState
}
