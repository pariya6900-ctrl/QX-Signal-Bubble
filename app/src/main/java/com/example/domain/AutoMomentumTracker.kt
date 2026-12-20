package com.example.domain

import com.example.model.SignalDirection
import com.example.model.SignalResult
import kotlin.math.abs

enum class MomentumVerdict {
    NEUTRAL,
    BUY_WINNING,
    SELL_WINNING,
    FIGHT_BALANCED,
}

data class LiveCandleSnapshot(
    val pairLabel: String,
    val color: ScreenChartAnalyzer.CandleColor,
    val bodyHeight: Int,
    val totalHeight: Int,
    val upperWick: Int,
    val lowerWick: Int,
    val bodyCenterY: Double,
    val wickTopY: Int,
    val wickBottomY: Int,
    val timestampMillis: Long,
)

data class MomentumAssessment(
    val verdict: MomentumVerdict,
    val netScore: Double,
    val colorFlips: Int,
    val hasBothSideWicks: Boolean,
    val shortReason: String,
)

/**
 * Tracks live 1-minute candle evolution across consecutive Auto Mode frames (~5s apart)
 * to tell who is winning the buyer-vs-seller fight:
 * - BUY_WINNING: green body growth / upward push / strong lower-wick rejection
 * - SELL_WINNING: red body growth / downward push / strong upper-wick rejection
 * - FIGHT_BALANCED: frequent color flips with wicks on both sides or flat push strength
 */
class AutoMomentumTracker(
    private val maxHistory: Int = MAX_HISTORY_FRAMES,
    private val maxFrameAgeMs: Long = MAX_FRAME_AGE_MS,
) {
    private val history = ArrayDeque<LiveCandleSnapshot>()

    @Synchronized
    fun reset() {
        history.clear()
    }

    @Synchronized
    fun recordAndAssess(
        snapshot: LiveCandleSnapshot,
    ): MomentumAssessment {
        // Reset when user switches pairs or when the previous snapshot is stale
        val last = history.lastOrNull()
        if (last != null &&
            (last.pairLabel != snapshot.pairLabel || snapshot.timestampMillis - last.timestampMillis > maxFrameAgeMs)
        ) {
            history.clear()
        }

        // Drop expired frames before appending
        while (history.isNotEmpty() && snapshot.timestampMillis - history.first().timestampMillis > maxFrameAgeMs) {
            history.removeFirst()
        }

        history.addLast(snapshot)
        while (history.size > maxHistory) {
            history.removeFirst()
        }

        return evaluateWindow(history.toList())
    }

    /**
     * Combines the live momentum verdict with the closed-candle base signal produced by
     * [ScreenChartAnalyzer], preserving S/R breakout/breakdown blocks and keeping reasons short.
     */
    fun applyToSignal(
        baseSignal: SignalResult,
        assessment: MomentumAssessment,
    ): SignalResult {
        val isSrBlockedWait = baseSignal.direction == SignalDirection.WAIT &&
            baseSignal.failedReasons.any {
                it.contains("resistance", ignoreCase = true) ||
                    it.contains("support", ignoreCase = true) ||
                    it.contains("breakout", ignoreCase = true) ||
                    it.contains("breakdown", ignoreCase = true)
            }

        var direction = baseSignal.direction
        var confidence = baseSignal.confidencePercent
        val reasons = baseSignal.reasons.toMutableList()
        val failedReasons = baseSignal.failedReasons.toMutableList()

        when (assessment.verdict) {
            MomentumVerdict.BUY_WINNING -> {
                if (direction == SignalDirection.CALL) {
                    confidence = (confidence + 5).coerceIn(MIN_DIR_CONF, MAX_DIR_CONF)
                } else if (!isSrBlockedWait && confidence <= SHIFT_BASE_CONF_LIMIT) {
                    direction = SignalDirection.CALL
                    confidence = (58 + ((assessment.netScore - WIN_SCORE_THRESHOLD) * 18).toInt())
                        .coerceIn(56, 68)
                    failedReasons.add(0, "Live buyers winning fight")
                }
                if (reasons.none { it.equals("buy momentum strong", ignoreCase = true) }) {
                    reasons.add(0, "buy momentum strong")
                }
            }

            MomentumVerdict.SELL_WINNING -> {
                if (direction == SignalDirection.PUT) {
                    confidence = (confidence + 5).coerceIn(MIN_DIR_CONF, MAX_DIR_CONF)
                } else if (!isSrBlockedWait && confidence <= SHIFT_BASE_CONF_LIMIT) {
                    direction = SignalDirection.PUT
                    confidence = (58 + ((abs(assessment.netScore) - WIN_SCORE_THRESHOLD) * 18).toInt())
                        .coerceIn(56, 68)
                    failedReasons.add(0, "Live sellers winning fight")
                }
                if (reasons.none { it.equals("sell momentum strong", ignoreCase = true) }) {
                    reasons.add(0, "sell momentum strong")
                }
            }

            MomentumVerdict.FIGHT_BALANCED -> {
                if (direction != SignalDirection.WAIT) {
                    val severeChop = assessment.colorFlips >= 3 && assessment.hasBothSideWicks
                    if (severeChop || confidence <= 54) {
                        direction = SignalDirection.WAIT
                        confidence = 44
                        failedReasons.add(0, "buyers sellers fighting")
                    } else {
                        confidence = (confidence - 8).coerceIn(MIN_DIR_CONF, MAX_DIR_CONF)
                        failedReasons.add(0, "buyers sellers fighting")
                    }
                } else if (failedReasons.none { it.contains("fighting", ignoreCase = true) }) {
                    failedReasons.add(0, "buyers sellers fighting")
                }
            }

            MomentumVerdict.NEUTRAL -> Unit
        }

        val shortReason = deriveShortReason(
            signal = baseSignal.copy(direction = direction, confidencePercent = confidence),
            assessment = assessment,
        )

        return baseSignal.copy(
            direction = direction,
            confidencePercent = confidence,
            reasons = reasons.take(3),
            failedReasons = failedReasons.take(2),
            shortReason = shortReason,
        )
    }

    private fun evaluateWindow(window: List<LiveCandleSnapshot>): MomentumAssessment {
        if (window.size < 2) {
            return MomentumAssessment(
                verdict = MomentumVerdict.NEUTRAL,
                netScore = 0.0,
                colorFlips = 0,
                hasBothSideWicks = false,
                shortReason = "",
            )
        }

        val latest = window.last()
        val prev = window[window.lastIndex - 1]
        val oldest = window.first()

        val flips = (1 until window.size).count { window[it].color != window[it - 1].color }
        val maxTotal = window.maxOf { it.totalHeight }.coerceAtLeast(6).toDouble()

        val latestBothWicks = isDoubleSidedWick(latest)
        val windowBothWicksCount = window.count { isDoubleSidedWick(it) }
        val hasBothSideWicks = latestBothWicks || windowBothWicksCount >= (window.size + 1) / 2

        // 1. Color balance across recent frames (-1..+1)
        val colorBalance = window.map {
            if (it.color == ScreenChartAnalyzer.CandleColor.GREEN) 1.0 else -1.0
        }.average()

        // 2. Signed body growth between previous/oldest and latest frame (-1..+1)
        val latestSignedBody = latest.bodyHeight *
            if (latest.color == ScreenChartAnalyzer.CandleColor.GREEN) 1.0 else -1.0
        val prevSignedBody = prev.bodyHeight *
            if (prev.color == ScreenChartAnalyzer.CandleColor.GREEN) 1.0 else -1.0
        val bodyGrowthScore = ((latestSignedBody - prevSignedBody) / maxTotal).coerceIn(-1.0, 1.0)

        // 3. Up/down push of the body center on screen (smaller Y = higher price = positive)
        val centerPushScore = ((oldest.bodyCenterY - latest.bodyCenterY) / (maxTotal * 0.65)).coerceIn(-1.0, 1.0)

        // 4. Wick rejection balance (long lower wick = buyer push +, long upper wick = seller push -)
        val wickPushScore = ((latest.lowerWick - latest.upperWick) / maxTotal).coerceIn(-1.0, 1.0)

        val rawScore = (colorBalance * 0.40) +
            (bodyGrowthScore * 0.30) +
            (centerPushScore * 0.20) +
            (wickPushScore * 0.10)
        val netScore = rawScore.coerceIn(-1.0, 1.0)

        // Dampen verdict if the candle is rapidly flipping back and forth with double-sided wicks
        val latestBodyDominates = latest.bodyHeight >= maxTotal * 0.48 &&
            abs(bodyGrowthScore) >= 0.18
        val fightBalanced = (flips >= 2 && hasBothSideWicks && !latestBodyDominates) ||
            (flips >= 2 && abs(netScore) < WIN_SCORE_THRESHOLD) ||
            (hasBothSideWicks && abs(netScore) < FIGHT_SCORE_LIMIT && latest.bodyHeight <= maxTotal * 0.45)

        val verdict = when {
            netScore >= WIN_SCORE_THRESHOLD &&
                latest.color == ScreenChartAnalyzer.CandleColor.GREEN &&
                (!fightBalanced || latestBodyDominates) -> MomentumVerdict.BUY_WINNING

            netScore <= -WIN_SCORE_THRESHOLD &&
                latest.color == ScreenChartAnalyzer.CandleColor.RED &&
                (!fightBalanced || latestBodyDominates) -> MomentumVerdict.SELL_WINNING

            fightBalanced -> MomentumVerdict.FIGHT_BALANCED

            else -> MomentumVerdict.NEUTRAL
        }

        val reason = when (verdict) {
            MomentumVerdict.BUY_WINNING -> "buy momentum strong"
            MomentumVerdict.SELL_WINNING -> "sell momentum strong"
            MomentumVerdict.FIGHT_BALANCED -> "buyers sellers fighting"
            MomentumVerdict.NEUTRAL -> ""
        }

        return MomentumAssessment(
            verdict = verdict,
            netScore = netScore,
            colorFlips = flips,
            hasBothSideWicks = hasBothSideWicks,
            shortReason = reason,
        )
    }

    private fun isDoubleSidedWick(candle: LiveCandleSnapshot): Boolean {
        val bodyRef = candle.bodyHeight.coerceAtLeast(1)
        val wickThreshold = (bodyRef * 0.40).coerceAtLeast(2.0)
        return candle.upperWick >= wickThreshold && candle.lowerWick >= wickThreshold
    }

    companion object {
        const val MAX_HISTORY_FRAMES = 6
        const val MAX_FRAME_AGE_MS = 45_000L
        const val WIN_SCORE_THRESHOLD = 0.42
        private const val FIGHT_SCORE_LIMIT = 0.32
        private const val SHIFT_BASE_CONF_LIMIT = 62
        private const val MIN_DIR_CONF = 50
        private const val MAX_DIR_CONF = 85

        /**
         * Returns a concise 2–4 word reason suitable for both the bubble UI and TextToSpeech.
         */
        fun deriveShortReason(
            signal: SignalResult,
            assessment: MomentumAssessment? = null,
        ): String {
            if (assessment != null && assessment.shortReason.isNotBlank()) {
                return assessment.shortReason
            }

            val allReasons = (signal.reasons + signal.failedReasons).joinToString(" ").lowercase()
            val zone = signal.chartZoneSummary.orEmpty().lowercase()

            return when (signal.direction) {
                SignalDirection.WAIT -> when {
                    allReasons.contains("fighting") -> "buyers sellers fighting"
                    allReasons.contains("resistance") && allReasons.contains("breakout") -> "near resistance"
                    allReasons.contains("support") && allReasons.contains("breakdown") -> "near support"
                    allReasons.contains("choppy") -> "choppy market"
                    else -> "setup unclear"
                }

                SignalDirection.CALL -> when {
                    allReasons.contains("buy momentum") -> "buy momentum strong"
                    allReasons.contains("breakout") -> "resistance breakout"
                    allReasons.contains("bounce") || zone.contains("support") -> "bounce from support"
                    zone.contains("uptrend") || allReasons.contains("uptrend") -> "trend up"
                    allReasons.contains("bullish") -> "bullish setup"
                    else -> "trend up"
                }

                SignalDirection.PUT -> when {
                    allReasons.contains("sell momentum") -> "sell momentum strong"
                    allReasons.contains("breakdown") -> "support breakdown"
                    allReasons.contains("rejection") || zone.contains("resistance") -> "rejection from resistance"
                    zone.contains("downtrend") || allReasons.contains("downtrend") -> "trend down"
                    allReasons.contains("bearish") -> "bearish setup"
                    else -> "trend down"
                }
            }
        }
    }
}
