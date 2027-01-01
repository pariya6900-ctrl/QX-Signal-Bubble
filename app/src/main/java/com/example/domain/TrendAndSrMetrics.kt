package com.example.domain

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round

/**
 * Relative OHLC bar in price orientation (higher value = higher price).
 * Extracted from closed-candle pixels only; never invents currency quotes.
 */
data class RelativeOhlcBar(
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
)

enum class AdxRegime {
    SIDEWAYS, // ADX < 20 -> forces WAIT
    MEDIUM,   // 20 <= ADX < 25 -> allowed with caution
    STRONG,   // ADX >= 25 -> strong trend
}

sealed interface AdxState {
    val reasonBn: String
    val value: Double?

    data class Available(
        override val value: Double,
        val plusDi: Double,
        val minusDi: Double,
        val barCount: Int,
    ) : AdxState {
        val regime: AdxRegime
            get() = when {
                value < TrendAndSrMetrics.ADX_SIDEWAYS_THRESHOLD -> AdxRegime.SIDEWAYS
                value < TrendAndSrMetrics.ADX_STRONG_THRESHOLD -> AdxRegime.MEDIUM
                else -> AdxRegime.STRONG
            }

        override val reasonBn: String
            get() {
                val formatted = TrendAndSrMetrics.formatOneDecimal(value)
                return when (regime) {
                    AdxRegime.SIDEWAYS ->
                        "ADX(14) $formatted (<20) — সাইডওয়েজ/দুর্বল ট্রেন্ড, তাই WAIT"
                    AdxRegime.MEDIUM ->
                        "ADX(14) $formatted (20–25) — মাঝারি ট্রেন্ড, সতর্ক থাকুন"
                    AdxRegime.STRONG ->
                        "ADX(14) $formatted (≥25) — শক্তিশালী ট্রেন্ড"
                }
            }
    }

    data class InsufficientCandles(
        val barCount: Int,
    ) : AdxState {
        override val value: Double? = null
        override val reasonBn: String =
            "ADX-এর জন্য আরও candle দরকার — কমপক্ষে ${TrendAndSrMetrics.ADX_MIN_BARS}টি closed candle (পাওয়া গেছে: ${barCount}টি)"
    }

    data class Unavailable(
        override val reasonBn: String = TrendAndSrMetrics.MSG_ADX_UNAVAILABLE_BN,
    ) : AdxState {
        override val value: Double? = null
    }
}

data class SrDistanceInfo(
    val atr14: Double?,
    val lastClose: Double?,
    val nearestResistance: Double?,
    val nearestSupport: Double?,
    val resistanceDistanceAtr: Double?,
    val supportDistanceAtr: Double?,
) {
    val isResistanceVeryClose: Boolean
        get() = resistanceDistanceAtr != null &&
            resistanceDistanceAtr <= TrendAndSrMetrics.SR_STRONG_PULLBACK_ATR

    val isSupportVeryClose: Boolean
        get() = supportDistanceAtr != null &&
            supportDistanceAtr <= TrendAndSrMetrics.SR_STRONG_PULLBACK_ATR

    fun resistanceWarningBn(): String? {
        val dist = resistanceDistanceAtr ?: return null
        if (dist > TrendAndSrMetrics.SR_STRONG_PULLBACK_ATR) return null
        val fmt = TrendAndSrMetrics.formatTwoDecimals(dist)
        return "শক্তিশালী pullback সতর্কতা: resistance খুব কাছে ($fmt ATR ≤ 0.25 ATR)"
    }

    fun supportWarningBn(): String? {
        val dist = supportDistanceAtr ?: return null
        if (dist > TrendAndSrMetrics.SR_STRONG_PULLBACK_ATR) return null
        val fmt = TrendAndSrMetrics.formatTwoDecimals(dist)
        return "শক্তিশালী pullback সতর্কতা: support খুব কাছে ($fmt ATR ≤ 0.25 ATR)"
    }

    /**
     * Produces the exact Bengali distance reason matching the active setup direction
     * (UP -> nearest resistance above; DOWN -> nearest support below; WAIT -> neutral nearest levels).
     */
    fun reasonBnForSetup(
        targetDirection: SrTargetDirection,
    ): String {
        if (atr14 == null || !atr14.isFinite() || atr14 <= TrendAndSrMetrics.FLAT_EPSILON) {
            return TrendAndSrMetrics.MSG_ATR_SR_UNAVAILABLE_BN
        }
        return when (targetDirection) {
            SrTargetDirection.UP -> {
                val dist = resistanceDistanceAtr
                when {
                    dist == null -> TrendAndSrMetrics.MSG_NO_RESISTANCE_LEVEL_BN
                    dist <= TrendAndSrMetrics.SR_STRONG_PULLBACK_ATR ->
                        resistanceWarningBn() ?: TrendAndSrMetrics.MSG_NO_RESISTANCE_LEVEL_BN
                    else -> "Resistance দূরত্ব: ${TrendAndSrMetrics.formatTwoDecimals(dist)} ATR"
                }
            }
            SrTargetDirection.DOWN -> {
                val dist = supportDistanceAtr
                when {
                    dist == null -> TrendAndSrMetrics.MSG_NO_SUPPORT_LEVEL_BN
                    dist <= TrendAndSrMetrics.SR_STRONG_PULLBACK_ATR ->
                        supportWarningBn() ?: TrendAndSrMetrics.MSG_NO_SUPPORT_LEVEL_BN
                    else -> "Support দূরত্ব: ${TrendAndSrMetrics.formatTwoDecimals(dist)} ATR"
                }
            }
            SrTargetDirection.NEUTRAL -> {
                val res = resistanceDistanceAtr?.let {
                    "Resistance দূরত্ব: ${TrendAndSrMetrics.formatTwoDecimals(it)} ATR"
                }
                val sup = supportDistanceAtr?.let {
                    "Support দূরত্ব: ${TrendAndSrMetrics.formatTwoDecimals(it)} ATR"
                }
                when {
                    res != null && sup != null -> "$res • $sup"
                    res != null -> res
                    sup != null -> sup
                    else -> TrendAndSrMetrics.MSG_NO_SR_LEVEL_BN
                }
            }
        }
    }

    fun warningBnForSetup(targetDirection: SrTargetDirection): String? = when (targetDirection) {
        SrTargetDirection.UP -> resistanceWarningBn()
        SrTargetDirection.DOWN -> supportWarningBn()
        SrTargetDirection.NEUTRAL -> null
    }
}

enum class SrTargetDirection {
    UP,
    DOWN,
    NEUTRAL,
}

/**
 * Pure Kotlin, unit-testable engine for:
 * - Wilder ADX(14) from extracted closed-candle relative OHLC (requires >= 28 bars)
 * - Wilder ATR(14) from the same extracted OHLC (requires >= 15 bars)
 * - Deterministic swing-level support/resistance distance in scale-independent ATR(14) units
 *
 * Honesty rules:
 * - Never invents ADX, ATR, currency prices, or S/R levels.
 * - Handles screen-coordinate Y inversion explicitly in [extractRelativeOhlcSeries].
 * - Missing/degenerate data always returns explicit unavailable states with Bengali notes.
 */
object TrendAndSrMetrics {
    const val PERIOD = 14
    const val ATR_MIN_BARS = PERIOD + 1 // 15
    const val ADX_MIN_BARS = PERIOD * 2 // 28
    const val ADX_SIDEWAYS_THRESHOLD = 20.0
    const val ADX_STRONG_THRESHOLD = 25.0
    const val SR_STRONG_PULLBACK_ATR = 0.25
    const val SR_CLUSTER_ATR_TOLERANCE = 0.35
    const val FLAT_EPSILON = 1e-9

    const val MSG_ADX_UNAVAILABLE_BN =
        "ADX হিসাব করা যায়নি (অপর্যাপ্ত/ফ্ল্যাট ডেটা)"
    const val MSG_ATR_SR_UNAVAILABLE_BN =
        "ATR/S/R দূরত্ব: হিসাব করা যায়নি (নির্ভরযোগ্য ATR নেই)"
    const val MSG_NO_RESISTANCE_LEVEL_BN =
        "উপরে নির্ভরযোগ্য resistance লেভেল নেই"
    const val MSG_NO_SUPPORT_LEVEL_BN =
        "নিচে নির্ভরযোগ্য support লেভেল নেই"
    const val MSG_NO_SR_LEVEL_BN =
        "নির্ভরযোগ্য S/R লেভেল নেই"

    /**
     * Converts extracted closed-candle pixels into positive price-oriented OHLC bars.
     * In Android screen coordinates smaller Y = higher price:
     * - high  -> wickTopY
     * - low   -> wickBottomY
     * - GREEN -> open=bodyBottomY, close=bodyTopY
     * - RED   -> open=bodyTopY, close=bodyBottomY
     */
    fun extractRelativeOhlcSeries(
        closedCandles: List<ScreenChartAnalyzer.DetectedCandle>,
        maxBars: Int = IndicatorEngine.MAX_CLOSES,
    ): List<RelativeOhlcBar> {
        if (closedCandles.size < 2) return emptyList()
        val window = closedCandles.takeLast(maxBars)
        val minY = window.minOf { it.wickTopY }.toDouble()
        val maxY = window.maxOf { it.wickBottomY }.toDouble()
        val span = maxY - minY
        if (!span.isFinite() || span < 3.0) return emptyList()

        fun toPrice(y: Int): Double = (maxY - y.toDouble() + 1.0).coerceAtLeast(1.0)

        val bars = window.map { c ->
            val high = toPrice(c.wickTopY)
            val low = toPrice(c.wickBottomY)
            val rawOpen = if (c.color == ScreenChartAnalyzer.CandleColor.GREEN) {
                toPrice(c.bodyBottomY)
            } else {
                toPrice(c.bodyTopY)
            }
            val rawClose = if (c.color == ScreenChartAnalyzer.CandleColor.GREEN) {
                toPrice(c.bodyTopY)
            } else {
                toPrice(c.bodyBottomY)
            }
            val open = rawOpen.coerceIn(low, high)
            val close = rawClose.coerceIn(low, high)
            RelativeOhlcBar(
                open = open,
                high = high,
                low = low,
                close = close,
            )
        }
        if (bars.any { !it.open.isFinite() || !it.high.isFinite() || !it.low.isFinite() || !it.close.isFinite() }) {
            return emptyList()
        }
        val highSpread = bars.maxOf { it.high } - bars.minOf { it.low }
        if (highSpread < 1.0) return emptyList()
        return bars
    }

    /**
     * Wilder-smoothed ATR(14). Requires at least 15 OHLC bars (14 true ranges).
     * Returns null when data is insufficient, non-finite, or degenerate (zero TR).
     */
    fun computeAtr14(bars: List<RelativeOhlcBar>): Double? {
        if (bars.size < ATR_MIN_BARS) return null
        if (bars.any { !isValidBar(it) }) return null

        var trSum = 0.0
        for (i in 1..PERIOD) {
            trSum += trueRange(bars[i], bars[i - 1])
        }
        var atr = trSum / PERIOD.toDouble()
        for (i in (PERIOD + 1) until bars.size) {
            val tr = trueRange(bars[i], bars[i - 1])
            atr = ((atr * (PERIOD - 1)) + tr) / PERIOD.toDouble()
        }
        return if (atr.isFinite() && atr > FLAT_EPSILON) atr else null
    }

    /**
     * Wilder-smoothed ADX(14) using standard +DM, -DM, TR, +DI, -DI, DX smoothing.
     * Requires at least 28 closed OHLC bars (14 bars for initial smoothed TR/DM + 13 more bars
     * to yield 14 DX values for the initial ADX average).
     */
    fun computeAdx14(bars: List<RelativeOhlcBar>): AdxState {
        if (bars.size < ADX_MIN_BARS) {
            return AdxState.InsufficientCandles(barCount = bars.size)
        }
        if (bars.any { !isValidBar(it) }) {
            return AdxState.Unavailable()
        }

        // Initial Wilder sums over i = 1..14
        var smTr = 0.0
        var smPlusDm = 0.0
        var smMinusDm = 0.0
        for (i in 1..PERIOD) {
            val tr = trueRange(bars[i], bars[i - 1])
            val (pDm, mDm) = directionalMoves(bars[i], bars[i - 1])
            smTr += tr
            smPlusDm += pDm
            smMinusDm += mDm
        }
        if (!smTr.isFinite() || smTr <= FLAT_EPSILON) {
            return AdxState.Unavailable()
        }

        val dxValues = ArrayList<Double>(bars.size - PERIOD)
        val firstDi = computeDiAndDx(smTr, smPlusDm, smMinusDm)
        var lastPlusDi = firstDi.first
        var lastMinusDi = firstDi.second
        dxValues.add(firstDi.third)

        // Continue Wilder smoothing through bar 27 (yields 14 DX values total) and beyond
        for (i in (PERIOD + 1) until bars.size) {
            val tr = trueRange(bars[i], bars[i - 1])
            val (pDm, mDm) = directionalMoves(bars[i], bars[i - 1])
            smTr = smTr - (smTr / PERIOD.toDouble()) + tr
            smPlusDm = smPlusDm - (smPlusDm / PERIOD.toDouble()) + pDm
            smMinusDm = smMinusDm - (smMinusDm / PERIOD.toDouble()) + mDm
            if (!smTr.isFinite() || smTr <= FLAT_EPSILON) {
                return AdxState.Unavailable()
            }
            val di = computeDiAndDx(smTr, smPlusDm, smMinusDm)
            lastPlusDi = di.first
            lastMinusDi = di.second
            dxValues.add(di.third)
        }

        if (dxValues.size < PERIOD) {
            return AdxState.InsufficientCandles(barCount = bars.size)
        }

        var adx = dxValues.take(PERIOD).average()
        for (i in PERIOD until dxValues.size) {
            adx = ((adx * (PERIOD - 1)) + dxValues[i]) / PERIOD.toDouble()
        }

        if (!adx.isFinite() || !lastPlusDi.isFinite() || !lastMinusDi.isFinite()) {
            return AdxState.Unavailable()
        }
        return AdxState.Available(
            value = adx.coerceIn(0.0, 100.0),
            plusDi = lastPlusDi.coerceIn(0.0, 100.0),
            minusDi = lastMinusDi.coerceIn(0.0, 100.0),
            barCount = bars.size,
        )
    }

    /**
     * Deterministically finds nearest swing-high resistance at/above last close and nearest
     * swing-low support at/below last close from prior closed bars, expressed in ATR(14) units.
     */
    fun computeSrDistance(bars: List<RelativeOhlcBar>): SrDistanceInfo {
        val atr = computeAtr14(bars)
        val lastClose = bars.lastOrNull()?.close?.takeIf { it.isFinite() }
        if (atr == null || lastClose == null || bars.size < 4) {
            return SrDistanceInfo(
                atr14 = atr,
                lastClose = lastClose,
                nearestResistance = null,
                nearestSupport = null,
                resistanceDistanceAtr = null,
                supportDistanceAtr = null,
            )
        }

        val priorCount = bars.size - 1
        val clusterTol = atr * SR_CLUSTER_ATR_TOLERANCE

        val fractalRes = clusterLevels(findFractalSwingHighs(bars, priorCount), clusterTol)
            .filter { it >= lastClose - FLAT_EPSILON }
        val resCandidates = fractalRes.ifEmpty {
            clusterLevels(findLocalSwingHighs(bars, priorCount), clusterTol)
                .filter { it >= lastClose - FLAT_EPSILON }
        }

        val fractalSup = clusterLevels(findFractalSwingLows(bars, priorCount), clusterTol)
            .filter { it <= lastClose + FLAT_EPSILON }
        val supCandidates = fractalSup.ifEmpty {
            clusterLevels(findLocalSwingLows(bars, priorCount), clusterTol)
                .filter { it <= lastClose + FLAT_EPSILON }
        }

        val nearestRes = resCandidates.minByOrNull { abs(it - lastClose) }
        val nearestSup = supCandidates.minByOrNull { abs(lastClose - it) }

        val resDistAtr = nearestRes?.let { ((it - lastClose).coerceAtLeast(0.0)) / atr }
            ?.takeIf { it.isFinite() }
        val supDistAtr = nearestSup?.let { ((lastClose - it).coerceAtLeast(0.0)) / atr }
            ?.takeIf { it.isFinite() }

        return SrDistanceInfo(
            atr14 = atr,
            lastClose = lastClose,
            nearestResistance = nearestRes,
            nearestSupport = nearestSup,
            resistanceDistanceAtr = resDistAtr,
            supportDistanceAtr = supDistAtr,
        )
    }

    private fun findFractalSwingHighs(bars: List<RelativeOhlcBar>, priorCount: Int): List<Double> {
        val fractal = mutableListOf<Double>()
        if (priorCount >= 5) {
            for (i in 2 until priorCount - 2) {
                val h = bars[i].high
                val isPeak = h >= bars[i - 2].high &&
                    h >= bars[i - 1].high &&
                    h >= bars[i + 1].high &&
                    h >= bars[i + 2].high
                val strictlyHigher = h > bars[i - 2].high ||
                    h > bars[i - 1].high ||
                    h > bars[i + 1].high ||
                    h > bars[i + 2].high
                if (isPeak && strictlyHigher) {
                    fractal.add(h)
                }
            }
        }
        return fractal
    }

    private fun findLocalSwingHighs(bars: List<RelativeOhlcBar>, priorCount: Int): List<Double> {
        val local = mutableListOf<Double>()
        if (priorCount >= 2 && bars[0].high > bars[1].high) {
            local.add(bars[0].high)
        }
        for (i in 1 until priorCount - 1) {
            val h = bars[i].high
            if (h >= bars[i - 1].high && h >= bars[i + 1].high &&
                (h > bars[i - 1].high || h > bars[i + 1].high)
            ) {
                local.add(h)
            }
        }
        if (priorCount >= 2 && bars[priorCount - 1].high > bars[priorCount - 2].high &&
            bars[priorCount - 1].high > bars.last().high
        ) {
            local.add(bars[priorCount - 1].high)
        }
        return local
    }

    private fun findFractalSwingLows(bars: List<RelativeOhlcBar>, priorCount: Int): List<Double> {
        val fractal = mutableListOf<Double>()
        if (priorCount >= 5) {
            for (i in 2 until priorCount - 2) {
                val l = bars[i].low
                val isTrough = l <= bars[i - 2].low &&
                    l <= bars[i - 1].low &&
                    l <= bars[i + 1].low &&
                    l <= bars[i + 2].low
                val strictlyLower = l < bars[i - 2].low ||
                    l < bars[i - 1].low ||
                    l < bars[i + 1].low ||
                    l < bars[i + 2].low
                if (isTrough && strictlyLower) {
                    fractal.add(l)
                }
            }
        }
        return fractal
    }

    private fun findLocalSwingLows(bars: List<RelativeOhlcBar>, priorCount: Int): List<Double> {
        val local = mutableListOf<Double>()
        if (priorCount >= 2 && bars[0].low < bars[1].low) {
            local.add(bars[0].low)
        }
        for (i in 1 until priorCount - 1) {
            val l = bars[i].low
            if (l <= bars[i - 1].low && l <= bars[i + 1].low &&
                (l < bars[i - 1].low || l < bars[i + 1].low)
            ) {
                local.add(l)
            }
        }
        if (priorCount >= 2 && bars[priorCount - 1].low < bars[priorCount - 2].low &&
            bars[priorCount - 1].low < bars.last().low
        ) {
            local.add(bars[priorCount - 1].low)
        }
        return local
    }

    private fun clusterLevels(rawLevels: List<Double>, tolerance: Double): List<Double> {
        if (rawLevels.isEmpty()) return emptyList()
        val sorted = rawLevels.sorted()
        val clusters = mutableListOf<MutableList<Double>>()
        for (lvl in sorted) {
            val lastCluster = clusters.lastOrNull()
            if (lastCluster == null || lvl - lastCluster.average() > tolerance) {
                clusters.add(mutableListOf(lvl))
            } else {
                lastCluster.add(lvl)
            }
        }
        return clusters.map { it.average() }
    }

    private fun isValidBar(bar: RelativeOhlcBar): Boolean =
        bar.open.isFinite() &&
            bar.high.isFinite() &&
            bar.low.isFinite() &&
            bar.close.isFinite() &&
            bar.high >= bar.low

    private fun trueRange(current: RelativeOhlcBar, previous: RelativeOhlcBar): Double =
        max(
            current.high - current.low,
            max(abs(current.high - previous.close), abs(current.low - previous.close)),
        )

    private fun directionalMoves(current: RelativeOhlcBar, previous: RelativeOhlcBar): Pair<Double, Double> {
        val upMove = current.high - previous.high
        val downMove = previous.low - current.low
        val plusDm = if (upMove > downMove && upMove > 0.0) upMove else 0.0
        val minusDm = if (downMove > upMove && downMove > 0.0) downMove else 0.0
        return plusDm to minusDm
    }

    private fun computeDiAndDx(smTr: Double, smPlusDm: Double, smMinusDm: Double): Triple<Double, Double, Double> {
        val plusDi = if (smTr > FLAT_EPSILON) (100.0 * smPlusDm / smTr) else 0.0
        val minusDi = if (smTr > FLAT_EPSILON) (100.0 * smMinusDm / smTr) else 0.0
        val sumDi = plusDi + minusDi
        val dx = if (sumDi > FLAT_EPSILON) (100.0 * abs(plusDi - minusDi) / sumDi) else 0.0
        return Triple(plusDi, minusDi, dx)
    }

    fun formatOneDecimal(value: Double): String {
        val scaled = round(value * 10.0).toLong()
        val sign = if (scaled < 0L) "-" else ""
        val mag = abs(scaled)
        return "$sign${mag / 10L}.${mag % 10L}"
    }

    fun formatTwoDecimals(value: Double): String {
        val scaled = round(value * 100.0).toLong()
        val sign = if (scaled < 0L) "-" else ""
        val mag = abs(scaled)
        val frac = (mag % 100L).toString().padStart(2, '0')
        return "$sign${mag / 100L}.$frac"
    }
}
