package com.example.domain

import com.example.model.CandleTimeframe
import com.example.model.SignalDirection
import com.example.model.SignalResult
import kotlin.math.abs
import kotlin.math.roundToInt

enum class IndicatorBias {
    BULLISH,
    BEARISH,
    NEUTRAL,
}

data class MacdResult(
    val macd: Double,
    val signal: Double,
    val histogram: Double,
) {
    val bias: IndicatorBias
        get() = when {
            histogram > IndicatorEngine.FLAT_EPSILON -> IndicatorBias.BULLISH
            histogram < -IndicatorEngine.FLAT_EPSILON -> IndicatorBias.BEARISH
            else -> IndicatorBias.NEUTRAL
        }
}

data class LiveIndicatorSnapshot(
    val timeframe: CandleTimeframe,
    val pairLabel: String?,
    val closeCount: Int,
    val ema9: Double? = null,
    val ema21: Double? = null,
    val rsi14: Double? = null,
    val macd: MacdResult? = null,
) {
    val emaBias: IndicatorBias?
        get() {
            val fast = ema9 ?: return null
            val slow = ema21 ?: return null
            return when {
                fast > slow -> IndicatorBias.BULLISH
                fast < slow -> IndicatorBias.BEARISH
                else -> IndicatorBias.NEUTRAL
            }
        }

    val hasAnyIndicator: Boolean
        get() = (ema9 != null && ema21 != null) || rsi14 != null || macd != null

    /**
     * Compact, honest single-line summary for the floating bubble overlay.
     * Never invents placeholder values during warm-up.
     */
    fun formatSummary(): String {
        if (!hasAnyIndicator) {
            return "Indicators: collecting $closeCount/${IndicatorEngine.RSI_MIN_CLOSES}"
        }
        val parts = mutableListOf<String>()
        emaBias?.let { bias ->
            parts.add("EMA ${arrowFor(bias)}")
        }
        rsi14?.let { rsi ->
            parts.add("RSI ${rsi.roundToInt()}")
        }
        macd?.let { m ->
            parts.add("MACD ${arrowFor(m.bias)}")
        }
        if (emaBias == null && rsi14 != null) {
            parts.add("EMA $closeCount/${IndicatorEngine.EMA_SLOW_PERIOD}")
        } else if (macd == null) {
            parts.add("MACD $closeCount/${IndicatorEngine.MACD_MIN_CLOSES}")
        }
        return parts.joinToString(" • ")
    }

    private fun arrowFor(bias: IndicatorBias): String = when (bias) {
        IndicatorBias.BULLISH -> "↑"
        IndicatorBias.BEARISH -> "↓"
        IndicatorBias.NEUTRAL -> "→"
    }
}

/**
 * Pure Kotlin, unit-testable on-device indicator engine computing EMA 9/21, Wilder RSI 14,
 * and MACD 12/26/9 from per-timeframe OCR candle closes collected during Auto Mode watching.
 *
 * Rules:
 * - One deduplicated close per completed candle period (`periodStartMillis`).
 * - Resets series on detected pair change (when both known) or large time gap (`> periodMs * 2`).
 * - In-memory only; never invents/pads values during warm-up.
 * - Bias application strictly respects the WAIT-less policy (never turns CALL/PUT into WAIT).
 */
class IndicatorEngine {

    private class TimeframeSeries {
        var pairLabel: String? = null
        val closes: MutableList<Pair<Long, Double>> = mutableListOf()
        var pendingPeriodStart: Long? = null
        var pendingClose: Double? = null
        var lastObservedAtMillis: Long? = null

        fun reset() {
            pairLabel = null
            closes.clear()
            pendingPeriodStart = null
            pendingClose = null
            lastObservedAtMillis = null
        }
    }

    private val seriesByTimeframe = mutableMapOf<CandleTimeframe, TimeframeSeries>()

    @Synchronized
    fun recordPrice(
        timeframe: CandleTimeframe,
        pairLabel: String?,
        price: Double,
        timestampMillis: Long,
    ) {
        if (!price.isFinite() || price <= 0.0) return

        val series = seriesByTimeframe.getOrPut(timeframe) { TimeframeSeries() }
        val normalizedPair = normalizePairLabel(pairLabel)

        val lastSeen = series.lastObservedAtMillis
        val gapTooLarge = lastSeen != null && (timestampMillis - lastSeen) > timeframe.periodMs * GAP_RESET_MULTIPLIER
        val pairChanged = normalizedPair != null && series.pairLabel != null && normalizedPair != series.pairLabel
        if (gapTooLarge || pairChanged) {
            series.reset()
        }

        if (normalizedPair != null) {
            series.pairLabel = normalizedPair
        }
        series.lastObservedAtMillis = timestampMillis

        val periodStart = Math.floorDiv(timestampMillis, timeframe.periodMs) * timeframe.periodMs
        val pendingStart = series.pendingPeriodStart
        when {
            pendingStart == null -> {
                series.pendingPeriodStart = periodStart
                series.pendingClose = price
            }
            periodStart == pendingStart -> {
                series.pendingClose = price
            }
            periodStart > pendingStart -> {
                series.pendingClose?.let { prevClose ->
                    appendDedupedClose(series, pendingStart, prevClose)
                }
                series.pendingPeriodStart = periodStart
                series.pendingClose = price
            }
            else -> {
                // Ignore out-of-order older timestamps
            }
        }
    }

    /**
     * Records the current candle's final observed price (e.g. at T-5s) and immediately commits
     * it once for [periodStartMillis] so indicator math reflects the closing candle.
     */
    @Synchronized
    fun commitPeriodClose(
        timeframe: CandleTimeframe,
        pairLabel: String?,
        price: Double,
        periodStartMillis: Long,
        timestampMillis: Long,
    ) {
        if (!price.isFinite() || price <= 0.0) return
        recordPrice(
            timeframe = timeframe,
            pairLabel = pairLabel,
            price = price,
            timestampMillis = timestampMillis,
        )
        val series = seriesByTimeframe.getOrPut(timeframe) { TimeframeSeries() }
        appendDedupedClose(series, periodStartMillis, price)
        if (series.pendingPeriodStart == periodStartMillis) {
            series.pendingPeriodStart = null
            series.pendingClose = null
        }
    }

    @Synchronized
    fun snapshot(
        timeframe: CandleTimeframe,
        includePending: Boolean = false,
    ): LiveIndicatorSnapshot {
        val series = seriesByTimeframe[timeframe] ?: return LiveIndicatorSnapshot(
            timeframe = timeframe,
            pairLabel = null,
            closeCount = 0,
        )
        val values = series.closes.map { it.second }.toMutableList()
        if (includePending) {
            val pendingStart = series.pendingPeriodStart
            val pendingPrice = series.pendingClose
            val lastCommittedStart = series.closes.lastOrNull()?.first
            if (pendingStart != null && pendingPrice != null && pendingStart != lastCommittedStart) {
                values.add(pendingPrice)
            }
        }
        return LiveIndicatorSnapshot(
            timeframe = timeframe,
            pairLabel = series.pairLabel,
            closeCount = values.size,
            ema9 = computeEma(values, EMA_FAST_PERIOD),
            ema21 = computeEma(values, EMA_SLOW_PERIOD),
            rsi14 = computeRsi14(values),
            macd = computeMacd(values),
        )
    }

    @Synchronized
    fun reset(timeframe: CandleTimeframe? = null) {
        if (timeframe == null) {
            seriesByTimeframe.clear()
        } else {
            seriesByTimeframe.remove(timeframe)
        }
    }

    private fun appendDedupedClose(series: TimeframeSeries, periodStart: Long, close: Double) {
        val last = series.closes.lastOrNull()
        when {
            last == null || periodStart > last.first -> {
                series.closes.add(periodStart to close)
                if (series.closes.size > MAX_CLOSES) {
                    series.closes.removeAt(0)
                }
            }
            periodStart == last.first -> {
                // Dedupe: keep latest price for the same candle period
                series.closes[series.closes.lastIndex] = periodStart to close
            }
            else -> {
                // Ignore stale older period
            }
        }
    }

    private fun normalizePairLabel(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (trimmed.startsWith("Unknown", ignoreCase = true)) null else trimmed
    }

    companion object {
        const val EMA_FAST_PERIOD = 9
        const val EMA_SLOW_PERIOD = 21
        const val RSI_PERIOD = 14
        const val RSI_MIN_CLOSES = RSI_PERIOD + 1 // 15
        const val MACD_FAST_PERIOD = 12
        const val MACD_SLOW_PERIOD = 26
        const val MACD_SIGNAL_PERIOD = 9
        const val MACD_MIN_CLOSES = MACD_SLOW_PERIOD + MACD_SIGNAL_PERIOD // 35
        const val MAX_CLOSES = 100
        const val GAP_RESET_MULTIPLIER = 2L
        const val FLAT_EPSILON = 1e-9

        const val MAX_CONFIDENCE_BOOST = 8
        const val MAX_CONFIDENCE_PENALTY = 10
        const val MIN_DIRECTIONAL_CONF = 50
        const val MAX_CONF = 85

        const val OVERBOUGHT_PULLBACK_WARNING = "RSI overbought near resistance — pullback risk"
        const val OVERSOLD_PULLBACK_WARNING = "RSI oversold near support — pullback risk"

        fun computeEmaSeries(values: List<Double>, period: Int): List<Double> {
            if (period <= 0 || values.size < period) return emptyList()
            val multiplier = 2.0 / (period + 1).toDouble()
            var ema = values.take(period).average()
            val out = ArrayList<Double>(values.size - period + 1)
            out.add(ema)
            for (i in period until values.size) {
                ema = (values[i] - ema) * multiplier + ema
                out.add(ema)
            }
            return out
        }

        fun computeEma(values: List<Double>, period: Int): Double? =
            computeEmaSeries(values, period).lastOrNull()

        /**
         * Wilder-smoothed RSI(14). Requires at least 15 closes (14 price changes).
         */
        fun computeRsi14(values: List<Double>): Double? {
            if (values.size < RSI_MIN_CLOSES) return null
            var gainSum = 0.0
            var lossSum = 0.0
            for (i in 1..RSI_PERIOD) {
                val delta = values[i] - values[i - 1]
                if (delta > 0.0) gainSum += delta else lossSum += -delta
            }
            var avgGain = gainSum / RSI_PERIOD
            var avgLoss = lossSum / RSI_PERIOD

            for (i in (RSI_PERIOD + 1) until values.size) {
                val delta = values[i] - values[i - 1]
                val gain = if (delta > 0.0) delta else 0.0
                val loss = if (delta < 0.0) -delta else 0.0
                avgGain = ((avgGain * (RSI_PERIOD - 1)) + gain) / RSI_PERIOD
                avgLoss = ((avgLoss * (RSI_PERIOD - 1)) + loss) / RSI_PERIOD
            }

            return when {
                abs(avgLoss) < FLAT_EPSILON && abs(avgGain) < FLAT_EPSILON -> 50.0
                abs(avgLoss) < FLAT_EPSILON -> 100.0
                abs(avgGain) < FLAT_EPSILON -> 0.0
                else -> {
                    val rs = avgGain / avgLoss
                    100.0 - (100.0 / (1.0 + rs))
                }
            }
        }

        /**
         * Standard MACD(12, 26, 9). Requires at least 35 closes (26 + 9).
         */
        fun computeMacd(values: List<Double>): MacdResult? {
            if (values.size < MACD_MIN_CLOSES) return null
            val fastSeries = computeEmaSeries(values, MACD_FAST_PERIOD)
            val slowSeries = computeEmaSeries(values, MACD_SLOW_PERIOD)
            // Align fast EMA (starts at index 11) to slow EMA (starts at index 25)
            val offset = MACD_SLOW_PERIOD - MACD_FAST_PERIOD
            val macdLine = slowSeries.indices.map { idx ->
                fastSeries[idx + offset] - slowSeries[idx]
            }
            val signalSeries = computeEmaSeries(macdLine, MACD_SIGNAL_PERIOD)
            if (signalSeries.isEmpty()) return null
            val macdVal = macdLine.last()
            val signalVal = signalSeries.last()
            return MacdResult(
                macd = macdVal,
                signal = signalVal,
                histogram = macdVal - signalVal,
            )
        }

        /**
         * Combines indicator bias into a local CALL/PUT signal with capped confidence adjustments.
         * Never turns CALL/PUT into WAIT (WAIT-less policy) and does nothing while warming up.
         */
        fun applyToSignal(
            signal: SignalResult,
            snapshot: LiveIndicatorSnapshot,
        ): SignalResult {
            if (!snapshot.hasAnyIndicator) return signal
            if (signal.direction != SignalDirection.CALL && signal.direction != SignalDirection.PUT) {
                return signal
            }

            val isCall = signal.direction == SignalDirection.CALL
            var delta = 0
            val supportiveTags = mutableListOf<String>()
            val opposingTags = mutableListOf<String>()
            var extraWarning: String? = null

            val nearResistance = signal.proximityWarning?.contains("resistance", ignoreCase = true) == true ||
                signal.chartZoneSummary?.contains("resistance", ignoreCase = true) == true
            val nearSupport = signal.proximityWarning?.contains("support", ignoreCase = true) == true ||
                signal.chartZoneSummary?.contains("support", ignoreCase = true) == true

            // EMA 9/21 cross bias
            snapshot.emaBias?.let { bias ->
                when (bias) {
                    IndicatorBias.BULLISH -> {
                        if (isCall) {
                            delta += 3
                            supportiveTags.add("EMA ↑")
                        } else {
                            delta -= 3
                            opposingTags.add("EMA ↑")
                        }
                    }
                    IndicatorBias.BEARISH -> {
                        if (!isCall) {
                            delta += 3
                            supportiveTags.add("EMA ↓")
                        } else {
                            delta -= 3
                            opposingTags.add("EMA ↓")
                        }
                    }
                    IndicatorBias.NEUTRAL -> Unit
                }
            }

            // MACD 12/26/9 histogram bias
            snapshot.macd?.bias?.let { bias ->
                when (bias) {
                    IndicatorBias.BULLISH -> {
                        if (isCall) {
                            delta += 3
                            supportiveTags.add("MACD ↑")
                        } else {
                            delta -= 3
                            opposingTags.add("MACD ↑")
                        }
                    }
                    IndicatorBias.BEARISH -> {
                        if (!isCall) {
                            delta += 3
                            supportiveTags.add("MACD ↓")
                        } else {
                            delta -= 3
                            opposingTags.add("MACD ↓")
                        }
                    }
                    IndicatorBias.NEUTRAL -> Unit
                }
            }

            // Wilder RSI(14) momentum & extreme pullback warnings
            snapshot.rsi14?.let { rsi ->
                val rsiInt = rsi.roundToInt()
                when {
                    rsi >= 70.0 && nearResistance -> {
                        if (isCall) {
                            delta -= 5
                            opposingTags.add("RSI $rsiInt OB")
                        }
                        extraWarning = OVERBOUGHT_PULLBACK_WARNING
                    }
                    rsi <= 30.0 && nearSupport -> {
                        if (!isCall) {
                            delta -= 5
                            opposingTags.add("RSI $rsiInt OS")
                        }
                        extraWarning = OVERSOLD_PULLBACK_WARNING
                    }
                    rsi >= 55.0 && rsi < 70.0 -> {
                        if (isCall) {
                            delta += 2
                            supportiveTags.add("RSI $rsiInt")
                        } else {
                            delta -= 2
                            opposingTags.add("RSI $rsiInt")
                        }
                    }
                    rsi > 30.0 && rsi <= 45.0 -> {
                        if (!isCall) {
                            delta += 2
                            supportiveTags.add("RSI $rsiInt")
                        } else {
                            delta -= 2
                            opposingTags.add("RSI $rsiInt")
                        }
                    }
                    else -> Unit
                }
            }

            if (supportiveTags.isEmpty() && opposingTags.isEmpty() && extraWarning == null) {
                return signal
            }

            val cappedDelta = delta.coerceIn(-MAX_CONFIDENCE_PENALTY, MAX_CONFIDENCE_BOOST)
            val newConf = (signal.confidencePercent + cappedDelta)
                .coerceIn(MIN_DIRECTIONAL_CONF, MAX_CONF)

            val reasons = signal.reasons.toMutableList()
            val failedReasons = signal.failedReasons.toMutableList()
            if (supportiveTags.isNotEmpty()) {
                reasons.add(0, "Indicators agree: ${supportiveTags.joinToString(", ")}")
            }
            if (opposingTags.isNotEmpty()) {
                failedReasons.add(0, "Indicators mixed: ${opposingTags.joinToString(", ")}")
            }

            val warningText = extraWarning
            val mergedWarning = when {
                warningText == null -> signal.proximityWarning
                signal.proximityWarning.isNullOrBlank() -> warningText
                signal.proximityWarning.contains(warningText, ignoreCase = true) -> signal.proximityWarning
                else -> "${signal.proximityWarning} • $warningText"
            }

            val baseShort = signal.shortReason?.trim().orEmpty()
            val indicatorShort = when {
                supportiveTags.isNotEmpty() -> supportiveTags.take(2).joinToString(" ")
                opposingTags.isNotEmpty() -> opposingTags.first()
                else -> ""
            }
            val updatedShort = when {
                indicatorShort.isEmpty() -> signal.shortReason
                baseShort.isEmpty() -> indicatorShort
                baseShort.contains("EMA") || baseShort.contains("RSI") || baseShort.contains("MACD") -> baseShort
                else -> "$baseShort • $indicatorShort"
            }

            return signal.copy(
                confidencePercent = newConf,
                shortReason = updatedShort,
                reasons = reasons.take(3),
                failedReasons = failedReasons.take(2),
                proximityWarning = mergedWarning,
            )
        }
    }
}
