package com.example.domain

import com.example.data.YahooFinanceClient
import com.example.model.AnalysisSource
import com.example.model.Candle
import com.example.model.IndicatorSnapshot
import com.example.model.SignalDirection
import com.example.model.SignalResult
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

object SignalAnalyzer {
    const val MIN_CLOSED_CANDLES = 55
    private const val SWING_LOOKBACK = 30
    private const val AVG_RANGE_PERIOD = 14
    private const val MAX_CONFIDENCE = 85
    private const val MIN_PASS_CONFIDENCE = 50

    fun unavailableResult(
        detail: String? = null,
        screenFailureReason: String? = null,
        nowMillis: Long = System.currentTimeMillis(),
    ): SignalResult {
        val enterAt = nextMinuteOpenMillis(nowMillis)
        val reasons = buildList {
            add("Live data unavailable")
            if (!detail.isNullOrBlank()) {
                add(detail)
            }
        }
        return SignalResult(
            detectedPairLabel = "${YahooFinanceClient.FIXED_FALLBACK_PAIR_LABEL} (Live Fallback)",
            direction = SignalDirection.WAIT,
            confidencePercent = 0,
            signalTimeMillis = nowMillis,
            enterAtMillis = enterAt,
            endsAtMillis = enterAt + 60_000L,
            isLiveData = false,
            lastCandleTimeSec = null,
            lastCandlePrice = null,
            reasons = emptyList(),
            failedReasons = reasons,
            indicators = null,
            source = AnalysisSource.UNAVAILABLE,
            screenFailureReason = screenFailureReason,
        )
    }

    fun analyze(
        closedCandles: List<Candle>,
        screenFailureReason: String? = null,
        nowMillis: Long = System.currentTimeMillis(),
    ): SignalResult {
        if (closedCandles.size < MIN_CLOSED_CANDLES) {
            return unavailableResult(
                detail = "Insufficient closed 1m candles (${closedCandles.size}/$MIN_CLOSED_CANDLES required)",
                screenFailureReason = screenFailureReason,
                nowMillis = nowMillis,
            )
        }

        val closes = closedCandles.map { it.close }
        val ema9Series = computeEmaSeries(closes, 9)
        val ema20Series = computeEmaSeries(closes, 20)
        val ema50Series = computeEmaSeries(closes, 50)
        val rsiSeries = computeRsiSeries(closes, 14)

        val lastIdx = closedCandles.lastIndex
        val lastCandle = closedCandles[lastIdx]
        val price = lastCandle.close

        val ema9Now = ema9Series[lastIdx]
            ?: return unavailableResult("EMA 9 unavailable", screenFailureReason, nowMillis)
        val ema20Now = ema20Series[lastIdx]
            ?: return unavailableResult("EMA 20 unavailable", screenFailureReason, nowMillis)
        val ema50Now = ema50Series[lastIdx]
            ?: return unavailableResult("EMA 50 unavailable", screenFailureReason, nowMillis)
        val rsiNow = rsiSeries[lastIdx]
            ?: return unavailableResult("RSI(14) unavailable", screenFailureReason, nowMillis)
        val rsiPrev = rsiSeries[lastIdx - 1]
            ?: return unavailableResult("RSI(14) history unavailable", screenFailureReason, nowMillis)

        val avgRange = closedCandles
            .takeLast(AVG_RANGE_PERIOD)
            .map { (it.high - it.low).coerceAtLeast(0.0) }
            .average()
            .coerceAtLeast(price * 0.00002)

        val swingWindow = closedCandles.takeLast(SWING_LOOKBACK)
        val nearestResistance = findNearestResistance(swingWindow, price)
        val nearestSupport = findNearestSupport(swingWindow, price)

        val snapshot = IndicatorSnapshot(
            lastClose = price,
            ema9 = ema9Now,
            ema20 = ema20Now,
            ema50 = ema50Now,
            rsi14 = rsiNow,
            rsiPrev = rsiPrev,
            avgRange = avgRange,
            nearestResistance = nearestResistance,
            nearestSupport = nearestSupport,
        )

        val enterAt = nextMinuteOpenMillis(nowMillis)
        val endsAt = enterAt + 60_000L
        val pairLabel = "${YahooFinanceClient.FIXED_FALLBACK_PAIR_LABEL} (Live Fallback)"

        if (abs(price - ema9Now) < price * 1e-7) {
            return SignalResult(
                detectedPairLabel = pairLabel,
                direction = SignalDirection.WAIT,
                confidencePercent = 40,
                signalTimeMillis = nowMillis,
                enterAtMillis = enterAt,
                endsAtMillis = endsAt,
                isLiveData = true,
                lastCandleTimeSec = lastCandle.timestampSec,
                lastCandlePrice = price,
                reasons = emptyList(),
                failedReasons = listOf(
                    "Price (${formatPrice(price)}) is flat on EMA 9 (${formatPrice(ema9Now)}) — no directional bias",
                ),
                indicators = snapshot,
                source = AnalysisSource.LIVE_DATA,
                screenFailureReason = screenFailureReason,
            )
        }

        val prevClose = closedCandles[lastIdx - 1].close
        val isBullishBias = price > ema9Now
        return if (isBullishBias) {
            evaluateCall(
                pairLabel = pairLabel,
                price = price,
                prevClose = prevClose,
                ema9Now = ema9Now,
                ema20Now = ema20Now,
                ema50Now = ema50Now,
                ema9Series = ema9Series,
                ema20Series = ema20Series,
                ema50Series = ema50Series,
                rsiNow = rsiNow,
                rsiPrev = rsiPrev,
                avgRange = avgRange,
                nearestResistance = nearestResistance,
                lastCandle = lastCandle,
                nowMillis = nowMillis,
                enterAt = enterAt,
                endsAt = endsAt,
                snapshot = snapshot,
                screenFailureReason = screenFailureReason,
            )
        } else {
            evaluatePut(
                pairLabel = pairLabel,
                price = price,
                prevClose = prevClose,
                ema9Now = ema9Now,
                ema20Now = ema20Now,
                ema50Now = ema50Now,
                ema9Series = ema9Series,
                ema20Series = ema20Series,
                ema50Series = ema50Series,
                rsiNow = rsiNow,
                rsiPrev = rsiPrev,
                avgRange = avgRange,
                nearestSupport = nearestSupport,
                lastCandle = lastCandle,
                nowMillis = nowMillis,
                enterAt = enterAt,
                endsAt = endsAt,
                snapshot = snapshot,
                screenFailureReason = screenFailureReason,
            )
        }
    }

    private fun evaluateCall(
        pairLabel: String,
        price: Double,
        prevClose: Double,
        ema9Now: Double,
        ema20Now: Double,
        ema50Now: Double,
        ema9Series: List<Double?>,
        ema20Series: List<Double?>,
        ema50Series: List<Double?>,
        rsiNow: Double,
        rsiPrev: Double,
        avgRange: Double,
        nearestResistance: Double?,
        lastCandle: Candle,
        nowMillis: Long,
        enterAt: Long,
        endsAt: Long,
        snapshot: IndicatorSnapshot,
        screenFailureReason: String?,
    ): SignalResult {
        val recentBullishCross = hasRecentBullishCross(ema9Series, ema20Series, ema50Series)
        val c1Trend = ema20Now > ema50Now || recentBullishCross
        val c2Rsi = rsiNow > 50.0 && rsiNow > rsiPrev

        val roomToResistance = if (nearestResistance != null) {
            (nearestResistance - price).coerceAtLeast(0.0)
        } else {
            Double.POSITIVE_INFINITY
        }
        val roomMultiple = if (roomToResistance.isInfinite()) 99.0 else roomToResistance / avgRange
        val c3Room = roomToResistance >= 0.8 * avgRange
        val strongBreakout = isStrongBullishBreakout(lastCandle, avgRange, nearestResistance)
        val isNearResistance = nearestResistance != null && roomMultiple < 0.8
        val blockedByResistance = nearestResistance != null && (
            (roomMultiple < 0.35 && !strongBreakout) ||
                (roomMultiple < 1.0 && !c1Trend && (lastCandle.close <= lastCandle.open || lastCandle.close < prevClose))
            )

        val passedReasons = mutableListOf<String>()
        val failedReasons = mutableListOf<String>()

        passedReasons += "Close > EMA9"

        if (c1Trend) {
            passedReasons += when {
                ema20Now > ema50Now && recentBullishCross -> "EMA20>50 bullish cross"
                ema20Now > ema50Now -> "Bullish EMA20>50 trend"
                else -> "Recent bullish EMA cross"
            }
        } else {
            failedReasons += "EMA20 <= EMA50"
        }

        if (c2Rsi) {
            passedReasons += "RSI ${formatNum(rsiNow)} rising"
        } else {
            failedReasons += "RSI ${formatNum(rsiNow)} weak"
        }

        if (c3Room) {
            passedReasons += if (nearestResistance == null) {
                "Above swing high"
            } else {
                "Room to res (${formatNum(roomMultiple)}x)"
            }
        } else if (strongBreakout) {
            passedReasons += "Strong resistance breakout"
        } else {
            failedReasons += "Near res (${formatNum(roomMultiple)}x range)"
        }

        val passCount = listOf(c1Trend, c2Rsi, c3Room).count { it }
        if (blockedByResistance) {
            return SignalResult(
                detectedPairLabel = pairLabel,
                direction = SignalDirection.WAIT,
                confidencePercent = 44,
                signalTimeMillis = nowMillis,
                enterAtMillis = enterAt,
                endsAtMillis = endsAt,
                isLiveData = true,
                lastCandleTimeSec = lastCandle.timestampSec,
                lastCandlePrice = price,
                reasons = passedReasons,
                failedReasons = listOf("Near resistance — no clear breakout") + failedReasons.take(1),
                indicators = snapshot,
                source = AnalysisSource.LIVE_DATA,
                screenFailureReason = screenFailureReason,
                proximityWarning = "Near resistance - pullback may come",
            )
        }

        if (passCount == 0 && !strongBreakout) {
            return SignalResult(
                detectedPairLabel = pairLabel,
                direction = SignalDirection.WAIT,
                confidencePercent = 40,
                signalTimeMillis = nowMillis,
                enterAtMillis = enterAt,
                endsAtMillis = endsAt,
                isLiveData = true,
                lastCandleTimeSec = lastCandle.timestampSec,
                lastCandlePrice = price,
                reasons = passedReasons,
                failedReasons = listOf("Weak/mixed bullish setup") + failedReasons.take(1),
                indicators = snapshot,
                source = AnalysisSource.LIVE_DATA,
                screenFailureReason = screenFailureReason,
                proximityWarning = if (isNearResistance) "Near resistance - pullback may come" else null,
            )
        }

        var confidence = when (passCount) {
            3 -> 72
            2 -> 61
            else -> 51
        }
        if (ema20Now > ema50Now && ema9Now > ema20Now) {
            confidence += 4
        } else if (c1Trend) {
            confidence += 2
        }
        if (c2Rsi) {
            confidence += when {
                rsiNow > 76.0 -> 0
                rsiNow in 54.0..70.0 && (rsiNow - rsiPrev) >= 1.2 -> 5
                else -> 3
            }
        }
        if (c3Room) {
            confidence += when {
                nearestResistance == null -> 4
                roomMultiple >= 1.5 -> 4
                roomMultiple >= 1.0 -> 2
                else -> 1
            }
        } else if (strongBreakout) {
            confidence += 2
        }
        if (passCount == 1) {
            failedReasons.add(0, "Mixed signals — lower conf")
            confidence = confidence.coerceIn(MIN_PASS_CONFIDENCE, 59)
        }
        confidence = confidence.coerceIn(MIN_PASS_CONFIDENCE, MAX_CONFIDENCE)
        val proximityWarning = if (isNearResistance || (strongBreakout && nearestResistance != null && roomMultiple < 1.0)) {
            "Near resistance - pullback may come"
        } else {
            null
        }

        return SignalResult(
            detectedPairLabel = pairLabel,
            direction = SignalDirection.CALL,
            confidencePercent = confidence,
            signalTimeMillis = nowMillis,
            enterAtMillis = enterAt,
            endsAtMillis = endsAt,
            isLiveData = true,
            lastCandleTimeSec = lastCandle.timestampSec,
            lastCandlePrice = price,
            reasons = passedReasons.take(3),
            failedReasons = failedReasons.take(2),
            indicators = snapshot,
            source = AnalysisSource.LIVE_DATA,
            screenFailureReason = screenFailureReason,
            proximityWarning = proximityWarning,
        )
    }

    private fun evaluatePut(
        pairLabel: String,
        price: Double,
        prevClose: Double,
        ema9Now: Double,
        ema20Now: Double,
        ema50Now: Double,
        ema9Series: List<Double?>,
        ema20Series: List<Double?>,
        ema50Series: List<Double?>,
        rsiNow: Double,
        rsiPrev: Double,
        avgRange: Double,
        nearestSupport: Double?,
        lastCandle: Candle,
        nowMillis: Long,
        enterAt: Long,
        endsAt: Long,
        snapshot: IndicatorSnapshot,
        screenFailureReason: String?,
    ): SignalResult {
        val recentBearishCross = hasRecentBearishCross(ema9Series, ema20Series, ema50Series)
        val c1Trend = ema20Now < ema50Now || recentBearishCross
        val c2Rsi = rsiNow < 50.0 && rsiNow < rsiPrev

        val roomToSupport = if (nearestSupport != null) {
            (price - nearestSupport).coerceAtLeast(0.0)
        } else {
            Double.POSITIVE_INFINITY
        }
        val roomMultiple = if (roomToSupport.isInfinite()) 99.0 else roomToSupport / avgRange
        val c3Room = roomToSupport >= 0.8 * avgRange
        val strongBreakdown = isStrongBearishBreakdown(lastCandle, avgRange, nearestSupport)
        val isNearSupport = nearestSupport != null && roomMultiple < 0.8
        val blockedBySupport = nearestSupport != null && (
            (roomMultiple < 0.35 && !strongBreakdown) ||
                (roomMultiple < 1.0 && !c1Trend && (lastCandle.close >= lastCandle.open || lastCandle.close > prevClose))
            )

        val passedReasons = mutableListOf<String>()
        val failedReasons = mutableListOf<String>()

        passedReasons += "Close < EMA9"

        if (c1Trend) {
            passedReasons += when {
                ema20Now < ema50Now && recentBearishCross -> "EMA20<50 bearish cross"
                ema20Now < ema50Now -> "Bearish EMA20<50 trend"
                else -> "Recent bearish EMA cross"
            }
        } else {
            failedReasons += "EMA20 >= EMA50"
        }

        if (c2Rsi) {
            passedReasons += "RSI ${formatNum(rsiNow)} falling"
        } else {
            failedReasons += "RSI ${formatNum(rsiNow)} weak"
        }

        if (c3Room) {
            passedReasons += if (nearestSupport == null) {
                "Below swing low"
            } else {
                "Room to sup (${formatNum(roomMultiple)}x)"
            }
        } else if (strongBreakdown) {
            passedReasons += "Strong support breakdown"
        } else {
            failedReasons += "Near sup (${formatNum(roomMultiple)}x range)"
        }

        val passCount = listOf(c1Trend, c2Rsi, c3Room).count { it }
        if (blockedBySupport) {
            return SignalResult(
                detectedPairLabel = pairLabel,
                direction = SignalDirection.WAIT,
                confidencePercent = 44,
                signalTimeMillis = nowMillis,
                enterAtMillis = enterAt,
                endsAtMillis = endsAt,
                isLiveData = true,
                lastCandleTimeSec = lastCandle.timestampSec,
                lastCandlePrice = price,
                reasons = passedReasons,
                failedReasons = listOf("Near support — no clear breakdown") + failedReasons.take(1),
                indicators = snapshot,
                source = AnalysisSource.LIVE_DATA,
                screenFailureReason = screenFailureReason,
                proximityWarning = "Near support - pullback may come",
            )
        }

        if (passCount == 0 && !strongBreakdown) {
            return SignalResult(
                detectedPairLabel = pairLabel,
                direction = SignalDirection.WAIT,
                confidencePercent = 40,
                signalTimeMillis = nowMillis,
                enterAtMillis = enterAt,
                endsAtMillis = endsAt,
                isLiveData = true,
                lastCandleTimeSec = lastCandle.timestampSec,
                lastCandlePrice = price,
                reasons = passedReasons,
                failedReasons = listOf("Weak/mixed bearish setup") + failedReasons.take(1),
                indicators = snapshot,
                source = AnalysisSource.LIVE_DATA,
                screenFailureReason = screenFailureReason,
                proximityWarning = if (isNearSupport) "Near support - pullback may come" else null,
            )
        }

        var confidence = when (passCount) {
            3 -> 72
            2 -> 61
            else -> 51
        }
        if (ema20Now < ema50Now && ema9Now < ema20Now) {
            confidence += 4
        } else if (c1Trend) {
            confidence += 2
        }
        if (c2Rsi) {
            confidence += when {
                rsiNow < 24.0 -> 0
                rsiNow in 30.0..46.0 && (rsiPrev - rsiNow) >= 1.2 -> 5
                else -> 3
            }
        }
        if (c3Room) {
            confidence += when {
                nearestSupport == null -> 4
                roomMultiple >= 1.5 -> 4
                roomMultiple >= 1.0 -> 2
                else -> 1
            }
        } else if (strongBreakdown) {
            confidence += 2
        }
        if (passCount == 1) {
            failedReasons.add(0, "Mixed signals — lower conf")
            confidence = confidence.coerceIn(MIN_PASS_CONFIDENCE, 59)
        }
        confidence = confidence.coerceIn(MIN_PASS_CONFIDENCE, MAX_CONFIDENCE)
        val proximityWarning = if (isNearSupport || (strongBreakdown && nearestSupport != null && roomMultiple < 1.0)) {
            "Near support - pullback may come"
        } else {
            null
        }

        return SignalResult(
            detectedPairLabel = pairLabel,
            direction = SignalDirection.PUT,
            confidencePercent = confidence,
            signalTimeMillis = nowMillis,
            enterAtMillis = enterAt,
            endsAtMillis = endsAt,
            isLiveData = true,
            lastCandleTimeSec = lastCandle.timestampSec,
            lastCandlePrice = price,
            reasons = passedReasons.take(3),
            failedReasons = failedReasons.take(2),
            indicators = snapshot,
            source = AnalysisSource.LIVE_DATA,
            screenFailureReason = screenFailureReason,
            proximityWarning = proximityWarning,
        )
    }

    private fun isStrongBullishBreakout(
        candle: Candle,
        avgRange: Double,
        resistance: Double?,
    ): Boolean {
        val body = candle.close - candle.open
        if (body <= 0.0) return false
        val upperWick = (candle.high - candle.close).coerceAtLeast(0.0)
        val strongBody = body >= 0.55 * avgRange
        val strongClose = upperWick <= body * 0.45
        val clearsLevel = resistance == null || candle.close >= resistance
        return strongBody && strongClose && clearsLevel
    }

    private fun isStrongBearishBreakdown(
        candle: Candle,
        avgRange: Double,
        support: Double?,
    ): Boolean {
        val body = candle.open - candle.close
        if (body <= 0.0) return false
        val lowerWick = (candle.close - candle.low).coerceAtLeast(0.0)
        val strongBody = body >= 0.55 * avgRange
        val strongClose = lowerWick <= body * 0.45
        val clearsLevel = support == null || candle.close <= support
        return strongBody && strongClose && clearsLevel
    }

    fun nextMinuteOpenMillis(nowMillis: Long): Long = ((nowMillis / 60_000L) + 1L) * 60_000L

    fun formatPrice(price: Double): String = String.format(Locale.US, "%.3f", price)

    fun computeEmaSeries(values: List<Double>, period: Int): List<Double?> {
        val result = MutableList<Double?>(values.size) { null }
        if (values.size < period || period <= 0) return result

        var sum = 0.0
        for (i in 0 until period) {
            sum += values[i]
        }
        var prevEma = sum / period
        result[period - 1] = prevEma

        val k = 2.0 / (period + 1.0)
        for (i in period until values.size) {
            prevEma = values[i] * k + prevEma * (1.0 - k)
            result[i] = prevEma
        }
        return result
    }

    fun computeRsiSeries(closes: List<Double>, period: Int = 14): List<Double?> {
        val result = MutableList<Double?>(closes.size) { null }
        if (closes.size <= period) return result

        var gainSum = 0.0
        var lossSum = 0.0
        for (i in 1..period) {
            val delta = closes[i] - closes[i - 1]
            if (delta >= 0) gainSum += delta else lossSum += -delta
        }

        var avgGain = gainSum / period
        var avgLoss = lossSum / period
        result[period] = calcRsi(avgGain, avgLoss)

        for (i in (period + 1) until closes.size) {
            val delta = closes[i] - closes[i - 1]
            val gain = if (delta > 0) delta else 0.0
            val loss = if (delta < 0) -delta else 0.0
            avgGain = ((avgGain * (period - 1)) + gain) / period
            avgLoss = ((avgLoss * (period - 1)) + loss) / period
            result[i] = calcRsi(avgGain, avgLoss)
        }
        return result
    }

    private fun calcRsi(avgGain: Double, avgLoss: Double): Double {
        if (avgLoss == 0.0) {
            return if (avgGain == 0.0) 50.0 else 100.0
        }
        val rs = avgGain / avgLoss
        return 100.0 - (100.0 / (1.0 + rs))
    }

    private fun hasRecentBullishCross(
        ema9: List<Double?>,
        ema20: List<Double?>,
        ema50: List<Double?>,
        lookbackBars: Int = 4,
    ): Boolean {
        val n = ema9.size
        val start = max(1, n - lookbackBars)
        val e9Last = ema9.lastOrNull() ?: return false
        val e20Last = ema20.lastOrNull() ?: return false
        val e50Last = ema50.lastOrNull() ?: return false

        for (i in start until n) {
            val e9Prev = ema9[i - 1]
            val e9Cur = ema9[i]
            val e20Prev = ema20[i - 1]
            val e20Cur = ema20[i]
            val e50Prev = ema50[i - 1]
            val e50Cur = ema50[i]

            if (e9Prev != null && e9Cur != null && e20Prev != null && e20Cur != null) {
                if (e9Prev <= e20Prev && e9Cur > e20Cur && e9Last > e20Last) return true
            }
            if (e20Prev != null && e20Cur != null && e50Prev != null && e50Cur != null) {
                if (e20Prev <= e50Prev && e20Cur > e50Cur && e20Last > e50Last) return true
            }
        }
        return false
    }

    private fun hasRecentBearishCross(
        ema9: List<Double?>,
        ema20: List<Double?>,
        ema50: List<Double?>,
        lookbackBars: Int = 4,
    ): Boolean {
        val n = ema9.size
        val start = max(1, n - lookbackBars)
        val e9Last = ema9.lastOrNull() ?: return false
        val e20Last = ema20.lastOrNull() ?: return false
        val e50Last = ema50.lastOrNull() ?: return false

        for (i in start until n) {
            val e9Prev = ema9[i - 1]
            val e9Cur = ema9[i]
            val e20Prev = ema20[i - 1]
            val e20Cur = ema20[i]
            val e50Prev = ema50[i - 1]
            val e50Cur = ema50[i]

            if (e9Prev != null && e9Cur != null && e20Prev != null && e20Cur != null) {
                if (e9Prev >= e20Prev && e9Cur < e20Cur && e9Last < e20Last) return true
            }
            if (e20Prev != null && e20Cur != null && e50Prev != null && e50Cur != null) {
                if (e20Prev >= e50Prev && e20Cur < e50Cur && e20Last < e50Last) return true
            }
        }
        return false
    }

    private fun findNearestResistance(window: List<Candle>, price: Double): Double? {
        if (window.size < 3) return null
        val prior = window.dropLast(1)
        val pivots = mutableListOf<Double>()
        for (i in 1 until prior.lastIndex) {
            if (prior[i].high >= prior[i - 1].high && prior[i].high >= prior[i + 1].high) {
                pivots += prior[i].high
            }
        }
        val abovePivots = pivots.filter { it >= price }
        if (abovePivots.isNotEmpty()) return abovePivots.minOrNull()

        val maxPriorHigh = prior.maxOfOrNull { it.high }
        return if (maxPriorHigh != null && maxPriorHigh >= price) maxPriorHigh else null
    }

    private fun findNearestSupport(window: List<Candle>, price: Double): Double? {
        if (window.size < 3) return null
        val prior = window.dropLast(1)
        val pivots = mutableListOf<Double>()
        for (i in 1 until prior.lastIndex) {
            if (prior[i].low <= prior[i - 1].low && prior[i].low <= prior[i + 1].low) {
                pivots += prior[i].low
            }
        }
        val belowPivots = pivots.filter { it <= price }
        if (belowPivots.isNotEmpty()) return belowPivots.maxOrNull()

        val minPriorLow = prior.minOfOrNull { it.low }
        return if (minPriorLow != null && minPriorLow <= price) minPriorLow else null
    }

    private fun formatNum(value: Double): String = String.format(Locale.US, "%.1f", value)
}
