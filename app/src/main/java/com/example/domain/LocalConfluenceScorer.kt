package com.example.domain

import com.example.model.CheckId
import com.example.model.CheckVote
import com.example.model.SignalCheckResult
import com.example.model.SignalDirection
import kotlin.math.roundToInt

enum class ConfluenceVote {
    UP,
    DOWN,
    NONE,
    UNAVAILABLE,
}

data class ConfluenceCheckDetail(
    val name: String,
    val vote: ConfluenceVote,
    val reasonBn: String,
)

/**
 * Pure Kotlin local scoring model implementing the exact 3-factor confluence rules:
 * 1. EMA 9 vs EMA 21:
 *    - EMA9 > EMA21  -> UP   (+1 upScore)
 *    - EMA9 < EMA21  -> DOWN (+1 downScore)
 *    - unavailable/equal -> no score
 * 2. RSI 14:
 *    - > 68             -> forced WAIT (overbought), no score
 *    - < 32             -> forced WAIT (oversold), no score
 *    - 52 <= RSI <= 68  -> UP   (+1 upScore)
 *    - 32 <= RSI <= 48  -> DOWN (+1 downScore)
 *    - 48 < RSI < 52    -> neutral, no score
 * 3. Last CLOSED candle body ratio (body / full high-low range):
 *    - green & bodyRatio > 0.60 -> UP   (+1 upScore)
 *    - red   & bodyRatio > 0.60 -> DOWN (+1 downScore)
 *    - otherwise (<=0.60 or invalid) -> no score
 *
 * Signal output (passed to SignalRuleGate for final RSI/ADX/S/R WAIT gates):
 * - UP (CALL)   when upScore >= 3 (and downScore == 0)
 * - DOWN (PUT)  when downScore >= 3 (and upScore == 0)
 * - WAIT        otherwise
 *
 * Honesty rule:
 * Never invents OHLC or indicator values. Missing EMA/RSI values are always marked
 * 'দেখা যাচ্ছে না' (UNAVAILABLE) and contribute 0 score.
 */
data class LocalConfluenceResult(
    val direction: SignalDirection,
    val upScore: Int,
    val downScore: Int,
    val emaCheck: ConfluenceCheckDetail,
    val rsiCheck: ConfluenceCheckDetail,
    val lastCandleCheck: ConfluenceCheckDetail,
    val bodyRatioPercent: Int?,
    val hasFullIndicatorInputs: Boolean,
    val indicatorCheck: SignalCheckResult,
    val macdCheck: ConfluenceCheckDetail = ConfluenceCheckDetail(
        name = "MACD 12/26/9",
        vote = ConfluenceVote.UNAVAILABLE,
        reasonBn = "MACD: ${SignalRuleGate.MSG_INDICATOR_UNAVAILABLE_BN}",
    ),
    val isFromExtractedCandles: Boolean = false,
)

object LocalConfluenceScorer {
    const val MIN_CONFLUENCE_SCORE = 3
    const val STRONG_BODY_RATIO_THRESHOLD = 0.60
    const val RSI_OVERBOUGHT_WAIT = 68.0
    const val RSI_OVERSOLD_WAIT = 32.0
    const val RSI_UPPER_MIN = 52.0
    const val RSI_UPPER_MAX = 68.0
    const val RSI_LOWER_MIN = 32.0
    const val RSI_LOWER_MAX = 48.0

    fun evaluate(
        ema9: Double?,
        ema21: Double?,
        rsi14: Double?,
        lastClosedIsGreen: Boolean?,
        lastClosedBodyHeightPx: Int,
        lastClosedTotalRangePx: Int,
        macd: MacdResult? = null,
        isFromExtractedCandles: Boolean = false,
        closeCount: Int? = null,
    ): LocalConfluenceResult {
        val emaCheck = evaluateEma9vs21(ema9, ema21, closeCount)
        val rsiCheck = evaluateRsi14(rsi14, closeCount)
        val macdCheck = evaluateMacd(macd, closeCount)
        val bodyEval = evaluateLastClosedCandleBody(
            isGreen = lastClosedIsGreen,
            bodyHeightPx = lastClosedBodyHeightPx,
            totalRangePx = lastClosedTotalRangePx,
        )
        val lastCandleCheck = bodyEval.first
        val bodyPct = bodyEval.second

        var upScore = 0
        var downScore = 0
        when (emaCheck.vote) {
            ConfluenceVote.UP -> upScore++
            ConfluenceVote.DOWN -> downScore++
            else -> Unit
        }
        when (rsiCheck.vote) {
            ConfluenceVote.UP -> upScore++
            ConfluenceVote.DOWN -> downScore++
            else -> Unit
        }
        when (lastCandleCheck.vote) {
            ConfluenceVote.UP -> upScore++
            ConfluenceVote.DOWN -> downScore++
            else -> Unit
        }

        val hasFullIndicators = emaCheck.vote != ConfluenceVote.UNAVAILABLE &&
            rsiCheck.vote != ConfluenceVote.UNAVAILABLE

        val direction = when {
            upScore >= MIN_CONFLUENCE_SCORE && downScore == 0 -> SignalDirection.CALL
            downScore >= MIN_CONFLUENCE_SCORE && upScore == 0 -> SignalDirection.PUT
            else -> SignalDirection.WAIT
        }

        val indicatorCheck = buildIndicatorCheckResult(
            emaCheck = emaCheck,
            rsiCheck = rsiCheck,
            macdCheck = macdCheck,
            isFromExtractedCandles = isFromExtractedCandles,
            closeCount = closeCount,
        )

        return LocalConfluenceResult(
            direction = direction,
            upScore = upScore,
            downScore = downScore,
            emaCheck = emaCheck,
            rsiCheck = rsiCheck,
            lastCandleCheck = lastCandleCheck,
            bodyRatioPercent = bodyPct,
            hasFullIndicatorInputs = hasFullIndicators,
            indicatorCheck = indicatorCheck,
            macdCheck = macdCheck,
            isFromExtractedCandles = isFromExtractedCandles,
        )
    }

    fun evaluateEma9vs21(
        ema9: Double?,
        ema21: Double?,
        closeCount: Int? = null,
    ): ConfluenceCheckDetail {
        if (ema9 == null || ema21 == null || !ema9.isFinite() || !ema21.isFinite()) {
            val suffix = if (closeCount != null && closeCount < IndicatorEngine.EMA_SLOW_PERIOD) {
                " (${SignalRuleGate.toBengaliDigits(closeCount)}/${SignalRuleGate.toBengaliDigits(IndicatorEngine.EMA_SLOW_PERIOD)})"
            } else {
                ""
            }
            return ConfluenceCheckDetail(
                name = "EMA 9/21",
                vote = ConfluenceVote.UNAVAILABLE,
                reasonBn = "EMA9/21: ${SignalRuleGate.MSG_INDICATOR_UNAVAILABLE_BN}$suffix",
            )
        }
        val f9 = formatPriceValue(ema9)
        val f21 = formatPriceValue(ema21)
        return when {
            ema9 > ema21 -> ConfluenceCheckDetail(
                name = "EMA 9/21",
                vote = ConfluenceVote.UP,
                reasonBn = "EMA9 ($f9) > EMA21 ($f21) → UP",
            )
            ema9 < ema21 -> ConfluenceCheckDetail(
                name = "EMA 9/21",
                vote = ConfluenceVote.DOWN,
                reasonBn = "EMA9 ($f9) < EMA21 ($f21) → DOWN",
            )
            else -> ConfluenceCheckDetail(
                name = "EMA 9/21",
                vote = ConfluenceVote.NONE,
                reasonBn = "EMA9 ($f9) = EMA21 ($f21) (সমান, স্কোর নেই)",
            )
        }
    }

    fun evaluateRsi14(
        rsi14: Double?,
        closeCount: Int? = null,
    ): ConfluenceCheckDetail {
        if (rsi14 == null || !rsi14.isFinite()) {
            val suffix = if (closeCount != null && closeCount < IndicatorEngine.RSI_MIN_CLOSES) {
                " (${SignalRuleGate.toBengaliDigits(closeCount)}/${SignalRuleGate.toBengaliDigits(IndicatorEngine.RSI_MIN_CLOSES)})"
            } else {
                ""
            }
            return ConfluenceCheckDetail(
                name = "RSI 14",
                vote = ConfluenceVote.UNAVAILABLE,
                reasonBn = "RSI14: ${SignalRuleGate.MSG_INDICATOR_UNAVAILABLE_BN}$suffix",
            )
        }
        val rsiText = formatOneDecimal(rsi14)
        return when {
            rsi14 > RSI_OVERBOUGHT_WAIT -> ConfluenceCheckDetail(
                name = "RSI 14",
                vote = ConfluenceVote.NONE,
                reasonBn = "RSI14 $rsiText (>68 overbought, WAIT)",
            )
            rsi14 < RSI_OVERSOLD_WAIT -> ConfluenceCheckDetail(
                name = "RSI 14",
                vote = ConfluenceVote.NONE,
                reasonBn = "RSI14 $rsiText (<32 oversold, WAIT)",
            )
            rsi14 >= RSI_UPPER_MIN && rsi14 <= RSI_UPPER_MAX -> ConfluenceCheckDetail(
                name = "RSI 14",
                vote = ConfluenceVote.UP,
                reasonBn = "RSI14 $rsiText (52–68) → UP",
            )
            rsi14 >= RSI_LOWER_MIN && rsi14 <= RSI_LOWER_MAX -> ConfluenceCheckDetail(
                name = "RSI 14",
                vote = ConfluenceVote.DOWN,
                reasonBn = "RSI14 $rsiText (32–48) → DOWN",
            )
            else -> ConfluenceCheckDetail(
                name = "RSI 14",
                vote = ConfluenceVote.NONE,
                reasonBn = "RSI14 $rsiText (48–52 নিরপেক্ষ, স্কোর নেই)",
            )
        }
    }

    fun evaluateLastClosedCandleBody(
        isGreen: Boolean?,
        bodyHeightPx: Int,
        totalRangePx: Int,
    ): Pair<ConfluenceCheckDetail, Int?> {
        if (isGreen == null || totalRangePx <= 0 || bodyHeightPx <= 0) {
            return ConfluenceCheckDetail(
                name = "Last Closed Candle",
                vote = ConfluenceVote.UNAVAILABLE,
                reasonBn = "শেষ বন্ধ ক্যান্ডেল বডি পড়া যায়নি",
            ) to null
        }
        val clampedBody = bodyHeightPx.coerceAtMost(totalRangePx)
        val ratio = clampedBody.toDouble() / totalRangePx.toDouble()
        val pct = (ratio * 100.0).roundToInt().coerceIn(0, 100)
        val pctBn = SignalRuleGate.toBengaliDigits(pct)
        return when {
            ratio > STRONG_BODY_RATIO_THRESHOLD && isGreen -> ConfluenceCheckDetail(
                name = "Last Closed Candle",
                vote = ConfluenceVote.UP,
                reasonBn = "শেষ বন্ধ সবুজ বডি $pctBn% (>৬০%) → UP",
            ) to pct
            ratio > STRONG_BODY_RATIO_THRESHOLD && !isGreen -> ConfluenceCheckDetail(
                name = "Last Closed Candle",
                vote = ConfluenceVote.DOWN,
                reasonBn = "শেষ বন্ধ লাল বডি $pctBn% (>৬০%) → DOWN",
            ) to pct
            else -> ConfluenceCheckDetail(
                name = "Last Closed Candle",
                vote = ConfluenceVote.NONE,
                reasonBn = "শেষ বন্ধ বডি $pctBn% (≤৬০%, স্কোর নেই)",
            ) to pct
        }
    }

    fun evaluateMacd(
        macd: MacdResult?,
        closeCount: Int? = null,
    ): ConfluenceCheckDetail {
        if (macd == null || !macd.histogram.isFinite() || !macd.macd.isFinite() || !macd.signal.isFinite()) {
            val suffix = if (closeCount != null && closeCount < IndicatorEngine.MACD_MIN_CLOSES) {
                " (${SignalRuleGate.toBengaliDigits(closeCount)}/${SignalRuleGate.toBengaliDigits(IndicatorEngine.MACD_MIN_CLOSES)})"
            } else {
                ""
            }
            return ConfluenceCheckDetail(
                name = "MACD 12/26/9",
                vote = ConfluenceVote.UNAVAILABLE,
                reasonBn = "MACD: ${SignalRuleGate.MSG_INDICATOR_UNAVAILABLE_BN}$suffix",
            )
        }
        val histText = formatSignedValue(macd.histogram)
        return when {
            macd.histogram > IndicatorEngine.FLAT_EPSILON -> ConfluenceCheckDetail(
                name = "MACD 12/26/9",
                vote = ConfluenceVote.UP,
                reasonBn = "MACD hist $histText (>০) → UP",
            )
            macd.histogram < -IndicatorEngine.FLAT_EPSILON -> ConfluenceCheckDetail(
                name = "MACD 12/26/9",
                vote = ConfluenceVote.DOWN,
                reasonBn = "MACD hist $histText (<০) → DOWN",
            )
            else -> ConfluenceCheckDetail(
                name = "MACD 12/26/9",
                vote = ConfluenceVote.NONE,
                reasonBn = "MACD hist $histText (=০, সমান)",
            )
        }
    }

    private fun buildIndicatorCheckResult(
        emaCheck: ConfluenceCheckDetail,
        rsiCheck: ConfluenceCheckDetail,
        macdCheck: ConfluenceCheckDetail,
        isFromExtractedCandles: Boolean,
        closeCount: Int?,
    ): SignalCheckResult {
        val emaAvailable = emaCheck.vote != ConfluenceVote.UNAVAILABLE
        val rsiAvailable = rsiCheck.vote != ConfluenceVote.UNAVAILABLE
        val macdAvailable = macdCheck.vote != ConfluenceVote.UNAVAILABLE
        if (!emaAvailable && !rsiAvailable && !macdAvailable) {
            val countReason = if (closeCount != null && closeCount < SignalRuleGate.MIN_CLOSED_CANDLES) {
                "২০টির কম বন্ধ ক্যান্ডেল (${SignalRuleGate.toBengaliDigits(closeCount)}টি) — ${SignalRuleGate.MSG_INDICATOR_UNAVAILABLE_BN}"
            } else {
                SignalRuleGate.MSG_INDICATOR_UNAVAILABLE_BN
            }
            return SignalCheckResult(
                id = CheckId.INDICATORS,
                vote = CheckVote.UNAVAILABLE,
                strongDisagree = false,
                reasonBn = countReason,
            )
        }

        val parts = buildList {
            if (emaAvailable) add(emaCheck.reasonBn)
            if (rsiAvailable) add(rsiCheck.reasonBn)
            if (macdAvailable) add(macdCheck.reasonBn)
        }
        val sourceTag = if (isFromExtractedCandles) {
            val cnt = closeCount?.let { "${SignalRuleGate.toBengaliDigits(it)}টি বন্ধ ক্যান্ডেল থেকে " }.orEmpty()
            " [${cnt}স্থানীয় হিসাব]"
        } else {
            ""
        }
        val combinedReason = parts.joinToString(" • ") + sourceTag

        val allVotes = listOf(emaCheck.vote, rsiCheck.vote, macdCheck.vote)
        val upVotes = allVotes.count { it == ConfluenceVote.UP }
        val downVotes = allVotes.count { it == ConfluenceVote.DOWN }

        return when {
            upVotes > 0 && downVotes > 0 -> SignalCheckResult(
                id = CheckId.INDICATORS,
                vote = CheckVote.NEUTRAL,
                strongDisagree = false,
                reasonBn = "$combinedReason (মিশ্র)",
            )
            upVotes >= 2 -> SignalCheckResult(
                id = CheckId.INDICATORS,
                vote = CheckVote.CALL,
                strongDisagree = true,
                reasonBn = combinedReason,
            )
            downVotes >= 2 -> SignalCheckResult(
                id = CheckId.INDICATORS,
                vote = CheckVote.PUT,
                strongDisagree = true,
                reasonBn = combinedReason,
            )
            upVotes == 1 -> SignalCheckResult(
                id = CheckId.INDICATORS,
                vote = CheckVote.CALL,
                strongDisagree = false,
                reasonBn = combinedReason,
            )
            downVotes == 1 -> SignalCheckResult(
                id = CheckId.INDICATORS,
                vote = CheckVote.PUT,
                strongDisagree = false,
                reasonBn = combinedReason,
            )
            else -> SignalCheckResult(
                id = CheckId.INDICATORS,
                vote = CheckVote.NEUTRAL,
                strongDisagree = false,
                reasonBn = combinedReason,
            )
        }
    }

    private fun formatOneDecimal(value: Double): String {
        val scaled = (value * 10.0).roundToInt()
        val whole = scaled / 10
        val frac = kotlin.math.abs(scaled % 10)
        return "$whole.$frac"
    }

    private fun formatPriceValue(value: Double): String {
        val absVal = kotlin.math.abs(value)
        val decimals = when {
            absVal >= 1000.0 -> 2
            absVal >= 10.0 -> 3
            else -> 4
        }
        var scale = 1L
        repeat(decimals) { scale *= 10L }
        val scaled = kotlin.math.round(value * scale).toLong()
        val sign = if (scaled < 0L) "-" else ""
        val mag = kotlin.math.abs(scaled)
        val whole = mag / scale
        val frac = (mag % scale).toString().padStart(decimals, '0')
        return "$sign$whole.$frac"
    }

    private fun formatSignedValue(value: Double): String {
        val formatted = formatPriceValue(value)
        return if (value > 0.0 && !formatted.startsWith("+") && !formatted.startsWith("-")) {
            "+$formatted"
        } else {
            formatted
        }
    }
}
