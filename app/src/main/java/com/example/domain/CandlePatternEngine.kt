package com.example.domain

import com.example.model.SignalDirection
import kotlin.math.abs

enum class ExtractedCandleColor(val code: String) {
    GREEN("G"),
    RED("R"),
}

enum class RelativeBodySize {
    SMALL,
    NORMAL,
    BIG,
}

data class RichChartCandle(
    val index: Int,
    val centerX: Int,
    val color: ExtractedCandleColor,
    val wickTopY: Int,       // High price extreme (smaller Y is higher price)
    val wickBottomY: Int,    // Low price extreme (larger Y is lower price)
    val bodyTopY: Int,       // Top of body
    val bodyBottomY: Int,    // Bottom of body
    val bodyHeight: Int,
    val totalHeight: Int,
    val upperWick: Int,
    val lowerWick: Int,
    val relativeBodySize: RelativeBodySize,
    val isMarubozu: Boolean,     // Big body with tiny or no wicks
    val isDoji: Boolean,         // Tiny body
    val isPinBarHammer: Boolean, // Small body + long lower wick
    val isShootingStar: Boolean, // Small body + long upper wick
    val isSpinningTop: Boolean,  // Small body + both wicks
    val hasGapUp: Boolean,       // Opens higher than previous candle close
    val hasGapDown: Boolean,     // Opens lower than previous candle close
    val isEngulfing: Boolean,    // Body engulfs previous candle body
) {
    val openY: Int get() = if (color == ExtractedCandleColor.GREEN) bodyBottomY else bodyTopY
    val closeY: Int get() = if (color == ExtractedCandleColor.GREEN) bodyTopY else bodyBottomY
    val highY: Int get() = wickTopY
    val lowY: Int get() = wickBottomY
}

data class ChartContext(
    val candles: List<RichChartCandle>,
    val trend: ScreenChartAnalyzer.ChartTrend,
    val zone: ScreenChartAnalyzer.ChartZone,
    val posFromTop: Double,
    val isNearResistance: Boolean,
    val isNearSupport: Boolean,
    val recentSwingHighY: Int,
    val recentSwingLowY: Int,
    val isOtc: Boolean,
    val hasRoundNumberLevel: Boolean = false,
    val priorSwingHighY: Int = recentSwingHighY,
    val priorSwingLowY: Int = recentSwingLowY,
    val isLastCandleForming: Boolean = false,
    val formingCandle: RichChartCandle? = null,
)

data class PatternMatchResult(
    val patternName: String,
    val direction: SignalDirection,
    val confidence: Int,
    val reason: String,
    val conflictReason: String? = null,
    val proximityWarning: String? = null,
    val priority: Int,
)

object CandlePatternEngine {

    fun buildRichCandles(rawCandles: List<ScreenChartAnalyzer.DetectedCandle>): List<RichChartCandle> {
        if (rawCandles.isEmpty()) return emptyList()

        val sorted = rawCandles.sortedBy { it.centerX }
        val medianBody = sorted.map { it.bodyHeight.toDouble() }
            .sorted()
            .let { it[it.size / 2] }
            .coerceAtLeast(1.0)

        return sorted.mapIndexed { idx, raw ->
            val prev = if (idx > 0) sorted[idx - 1] else null
            val color = if (raw.color == ScreenChartAnalyzer.CandleColor.GREEN) {
                ExtractedCandleColor.GREEN
            } else {
                ExtractedCandleColor.RED
            }
            val bHeight = raw.bodyHeight
            val tHeight = raw.totalHeight
            val uWick = raw.upperWick
            val lWick = raw.lowerWick

            val relSize = when {
                bHeight < medianBody * 0.58 -> RelativeBodySize.SMALL
                bHeight > medianBody * 1.35 -> RelativeBodySize.BIG
                else -> RelativeBodySize.NORMAL
            }

            val isDoji = bHeight <= 2 || bHeight <= (tHeight * 0.16).toInt()
            val isMarubozu = (relSize == RelativeBodySize.BIG || bHeight >= medianBody * 1.25) &&
                uWick <= (tHeight * 0.12).toInt() && lWick <= (tHeight * 0.12).toInt()
            val isPinBarHammer = (relSize == RelativeBodySize.SMALL || bHeight <= medianBody * 0.85) &&
                lWick >= (bHeight * 1.5).toInt() && uWick <= (bHeight * 0.8).toInt()
            val isShootingStar = (relSize == RelativeBodySize.SMALL || bHeight <= medianBody * 0.85) &&
                uWick >= (bHeight * 1.5).toInt() && lWick <= (bHeight * 0.8).toInt()
            val isSpinningTop = (relSize == RelativeBodySize.SMALL || bHeight <= medianBody * 0.85) &&
                uWick >= (bHeight * 0.65).toInt() && lWick >= (bHeight * 0.65).toInt()

            val openY = if (color == ExtractedCandleColor.GREEN) raw.bodyBottomY else raw.bodyTopY
            val prevCloseY = prev?.let {
                if (it.color == ScreenChartAnalyzer.CandleColor.GREEN) it.bodyTopY else it.bodyBottomY
            }
            val hasGapUp = prevCloseY != null && openY < prevCloseY - 2
            val hasGapDown = prevCloseY != null && openY > prevCloseY + 2

            val isEngulfing = prev != null &&
                raw.bodyTopY <= prev.bodyTopY &&
                raw.bodyBottomY >= prev.bodyBottomY &&
                bHeight > prev.bodyHeight

            RichChartCandle(
                index = idx,
                centerX = raw.centerX,
                color = color,
                wickTopY = raw.wickTopY,
                wickBottomY = raw.wickBottomY,
                bodyTopY = raw.bodyTopY,
                bodyBottomY = raw.bodyBottomY,
                bodyHeight = bHeight,
                totalHeight = tHeight,
                upperWick = uWick,
                lowerWick = lWick,
                relativeBodySize = relSize,
                isMarubozu = isMarubozu,
                isDoji = isDoji,
                isPinBarHammer = isPinBarHammer,
                isShootingStar = isShootingStar,
                isSpinningTop = isSpinningTop,
                hasGapUp = hasGapUp,
                hasGapDown = hasGapDown,
                isEngulfing = isEngulfing,
            )
        }
    }

    fun buildContext(
        candles: List<RichChartCandle>,
        trend: ScreenChartAnalyzer.ChartTrend,
        zone: ScreenChartAnalyzer.ChartZone,
        posFromTop: Double,
        isOtc: Boolean,
        hasRoundNumberLevel: Boolean = false,
        isLastCandleForming: Boolean = false,
        formingCandle: RichChartCandle? = null,
    ): ChartContext {
        val swingHigh = if (candles.isNotEmpty()) candles.minOf { it.wickTopY } else 0
        val swingLow = if (candles.isNotEmpty()) candles.maxOf { it.wickBottomY } else 100
        val priorCandles = if (candles.size >= 2) candles.dropLast(1) else candles
        val priorSwingHigh = if (priorCandles.isNotEmpty()) priorCandles.minOf { it.wickTopY } else swingHigh
        val priorSwingLow = if (priorCandles.isNotEmpty()) priorCandles.maxOf { it.wickBottomY } else swingLow
        val isNearResistance = posFromTop <= 0.22
        val isNearSupport = posFromTop >= 0.78

        return ChartContext(
            candles = candles,
            trend = trend,
            zone = zone,
            posFromTop = posFromTop,
            isNearResistance = isNearResistance,
            isNearSupport = isNearSupport,
            recentSwingHighY = swingHigh,
            recentSwingLowY = swingLow,
            isOtc = isOtc,
            hasRoundNumberLevel = hasRoundNumberLevel,
            priorSwingHighY = priorSwingHigh,
            priorSwingLowY = priorSwingLow,
            isLastCandleForming = isLastCandleForming,
            formingCandle = formingCandle,
        )
    }

    fun isStrongBullishBreakout(
        closedCandle: RichChartCandle,
        priorSwingHighY: Int,
        candles: List<RichChartCandle>,
    ): Boolean {
        if (closedCandle.color != ExtractedCandleColor.GREEN) return false
        val medianBody = medianBodyHeight(candles)
        val strongBody = closedCandle.isMarubozu ||
            closedCandle.relativeBodySize == RelativeBodySize.BIG ||
            closedCandle.bodyHeight >= medianBody * 1.15
        val cleanTop = closedCandle.upperWick <= (closedCandle.bodyHeight * 0.45).toInt()
        val brokeAbove = closedCandle.bodyTopY <= priorSwingHighY + 3
        return strongBody && cleanTop && brokeAbove
    }

    fun isStrongBearishBreakdown(
        closedCandle: RichChartCandle,
        priorSwingLowY: Int,
        candles: List<RichChartCandle>,
    ): Boolean {
        if (closedCandle.color != ExtractedCandleColor.RED) return false
        val medianBody = medianBodyHeight(candles)
        val strongBody = closedCandle.isMarubozu ||
            closedCandle.relativeBodySize == RelativeBodySize.BIG ||
            closedCandle.bodyHeight >= medianBody * 1.15
        val cleanBottom = closedCandle.lowerWick <= (closedCandle.bodyHeight * 0.45).toInt()
        val brokeBelow = closedCandle.bodyBottomY >= priorSwingLowY - 3
        return strongBody && cleanBottom && brokeBelow
    }

    private fun medianBodyHeight(candles: List<RichChartCandle>): Double {
        if (candles.isEmpty()) return 1.0
        val sorted = candles.map { it.bodyHeight.toDouble() }.sorted()
        return sorted[sorted.size / 2].coerceAtLeast(1.0)
    }

    /**
     * Matches the user's memorized patterns against the extracted candles and chart context.
     * Evaluates Trading Aura, Jilani Trader, Baba Trader, TR Hamim, and Nafisa Quotex Stage setups.
     * If multiple match, picks the strongest/most specific/highest-priority pattern.
     */
    fun matchPatterns(context: ChartContext): PatternMatchResult? {
        val candles = context.candles
        if (candles.size < 2) return null

        val matches = mutableListOf<PatternMatchResult>()

        val c0 = candles.last()
        val c1 = candles[candles.size - 2]
        val c2 = if (candles.size >= 3) candles[candles.size - 3] else null
        val c3 = if (candles.size >= 4) candles[candles.size - 4] else null
        val c4 = if (candles.size >= 5) candles[candles.size - 5] else null
        val c5 = if (candles.size >= 6) candles[candles.size - 6] else null

        // ------------------ Trading Aura ------------------
        // (a) Trading Aura Gap-Up Shooting Star
        if (c2 != null && c2.color == ExtractedCandleColor.GREEN &&
            c1.color == ExtractedCandleColor.GREEN && c1.hasGapUp &&
            (c0.color == ExtractedCandleColor.RED || c0.isShootingStar)
        ) {
            matches += createMatch(
                name = "Trading Aura Gap-Up Shooting Star",
                rawDirection = SignalDirection.CALL,
                baseConfidence = 74,
                reason = "Trading Aura setup: consecutive green candles with gap-up followed by shooting-star/red expects bullish continuation",
                priority = 87,
                context = context,
            )
        }

        // Part-19 Resistance Rejection
        if (context.isNearResistance || context.zone == ScreenChartAnalyzer.ChartZone.TOP_RESISTANCE) {
            val rejectedResistance = c1.upperWick >= (c1.bodyHeight * 0.5).toInt() || c1.wickTopY <= context.recentSwingHighY + 4
            if (rejectedResistance && c0.color == ExtractedCandleColor.RED && c0.wickBottomY > c1.wickBottomY) {
                matches += createMatch(
                    name = "Part-19 Resistance Rejection",
                    rawDirection = SignalDirection.PUT,
                    baseConfidence = 76,
                    reason = "Part-19 setup: resistance rejection candle followed by bearish candle breaking previous low",
                    priority = 88,
                    context = context,
                )
            }
        }

        // Part-20 Round Number Rejection
        if (context.hasRoundNumberLevel) {
            val rejectedRound = c0.wickTopY <= context.recentSwingHighY + 4 || c0.upperWick >= (c0.bodyHeight * 0.5).toInt()
            if (c0.color == ExtractedCandleColor.RED && rejectedRound) {
                matches += createMatch(
                    name = "Part-20 Round Number Rejection",
                    rawDirection = SignalDirection.PUT,
                    baseConfidence = 75,
                    reason = "Part-20 setup: round-number level rejection with candle closing below level",
                    priority = 82,
                    context = context,
                )
            }
        }

        // Part-21 OTC Uptrend Red Candle
        if (context.isOtc && context.trend == ScreenChartAnalyzer.ChartTrend.RISING && c0.color == ExtractedCandleColor.RED) {
            val hadGreenRun = c1.color == ExtractedCandleColor.GREEN && (c2?.color == ExtractedCandleColor.GREEN || candles.takeLast(4).count { it.color == ExtractedCandleColor.GREEN } >= 2)
            if (hadGreenRun) {
                matches += createMatch(
                    name = "Part-21 OTC Uptrend Red Candle",
                    rawDirection = SignalDirection.CALL,
                    baseConfidence = 75,
                    reason = "Part-21 setup: OTC strong uptrend continuation after solitary red pullback candle",
                    priority = 84,
                    context = context,
                )
            }
        }

        // Part-22 Support Hammer
        if (context.isNearSupport || context.zone == ScreenChartAnalyzer.ChartZone.BOTTOM_SUPPORT) {
            val hammerSeen = c1.isPinBarHammer || c1.lowerWick >= (c1.bodyHeight * 1.5).toInt()
            if (hammerSeen && c0.color == ExtractedCandleColor.GREEN) {
                matches += createMatch(
                    name = "Part-22 Support Hammer",
                    rawDirection = SignalDirection.CALL,
                baseConfidence = 72,
                reason = "Part-22 setup: support hammer + green close",
                priority = 89,
                context = context,
            )
        }
    }

        // Part-23 Resistance Rejection Confirmation
        if ((context.isNearResistance || context.zone == ScreenChartAnalyzer.ChartZone.TOP_RESISTANCE) && c2 != null) {
            val upperRejection = c2.upperWick >= (c2.bodyHeight * 0.5).toInt() || c1.upperWick >= (c1.bodyHeight * 0.5).toInt()
            if (upperRejection && c1.color == ExtractedCandleColor.RED && c0.color == ExtractedCandleColor.RED) {
                matches += createMatch(
                    name = "Part-23 Resistance Rejection Confirmation",
                    rawDirection = SignalDirection.PUT,
                    baseConfidence = 75,
                    reason = "Part-23 setup: resistance rejection confirmed by consecutive red candles",
                    priority = 85,
                    context = context,
                )
            }
        }

        // Part-24 Resistance F-F-L-C
        if (c2 != null && (context.isNearResistance || context.zone == ScreenChartAnalyzer.ChartZone.TOP_RESISTANCE)) {
            if (c2.color == ExtractedCandleColor.GREEN && c1.color == ExtractedCandleColor.RED && c0.color == ExtractedCandleColor.GREEN) {
                matches += createMatch(
                    name = "Part-24 Resistance F-F-L-C",
                    rawDirection = SignalDirection.PUT,
                    baseConfidence = 72,
                    reason = "Part-24: F-F-L-C (G-R-G) at resistance",
                    priority = 87,
                    context = context,
                )
            }
        }

        // Part-25 Support F-F-L-C
        if (c2 != null && (context.isNearSupport || context.zone == ScreenChartAnalyzer.ChartZone.BOTTOM_SUPPORT)) {
            if (c2.color == ExtractedCandleColor.RED && c1.color == ExtractedCandleColor.GREEN && c0.color == ExtractedCandleColor.RED) {
                matches += createMatch(
                    name = "Part-25 Support F-F-L-C",
                    rawDirection = SignalDirection.CALL,
                    baseConfidence = 72,
                    reason = "Part-25: F-F-L-C (R-G-R) at support",
                    priority = 87,
                    context = context,
                )
            }
        }

        // Part-26 Fractal 4th Candle
        if (c5 != null && c4 != null && c3 != null) {
            val isSwingHighFractal = c4.highY < c5.highY && c4.highY < c3.highY
            val isSwingLowFractal = c4.lowY > c5.lowY && c4.lowY > c3.lowY
            if (isSwingHighFractal || isSwingLowFractal) {
                val dir = if (c0.color == ExtractedCandleColor.GREEN) SignalDirection.CALL else SignalDirection.PUT
                matches += createMatch(
                    name = "Part-26 Fractal 4th Candle",
                    rawDirection = dir,
                    baseConfidence = 72,
                    reason = "Part-26 setup: after swing fractal, 4th candle color (${c0.color.name}) projects 5th candle",
                    priority = 78,
                    context = context,
                )
            }
        }

        // Part-27 Marubozu After Big Wick
        val hadBigWick = c1.lowerWick >= (c1.bodyHeight * 1.2).toInt() || c1.upperWick >= (c1.bodyHeight * 1.2).toInt()
        val isDecisiveMarubozu = c0.isMarubozu || (c0.relativeBodySize == RelativeBodySize.BIG && c0.upperWick <= c0.bodyHeight * 0.25 && c0.lowerWick <= c0.bodyHeight * 0.25)
        if (hadBigWick && isDecisiveMarubozu) {
            val dir = if (c0.color == ExtractedCandleColor.GREEN) SignalDirection.CALL else SignalDirection.PUT
            matches += createMatch(
                name = "Part-27 Marubozu After Big Wick",
                rawDirection = dir,
                baseConfidence = 76,
                reason = "Part-27 setup: decisive marubozu candle breaks out after big wick candle",
                priority = 86,
                context = context,
            )
        }

        // Part-28 Pin Bar Green-Green
        if (c2 != null && c2.color == ExtractedCandleColor.RED) {
            val firstGreenPin = c1.color == ExtractedCandleColor.GREEN && (c1.isPinBarHammer || c1.lowerWick >= (c1.bodyHeight * 1.4).toInt())
            if (firstGreenPin && c0.color == ExtractedCandleColor.GREEN) {
                matches += createMatch(
                    name = "Part-28 Pin Bar Green-Green",
                    rawDirection = SignalDirection.CALL,
                    baseConfidence = 75,
                    reason = "Part-28 setup: Red, Green pin bar, Green sequence expects 3rd candle UP",
                    priority = 85,
                    context = context,
                )
            }
        }

        // ------------------ Jilani Trader ------------------
        // Jilani #1 SNR Reclaim Buy
        if (context.trend == ScreenChartAnalyzer.ChartTrend.RISING && c1.color == ExtractedCandleColor.RED) {
            if (c0.color == ExtractedCandleColor.GREEN && c0.bodyTopY < c1.bodyTopY) {
                matches += createMatch(
                    name = "Jilani #1 SNR Reclaim Buy",
                    rawDirection = SignalDirection.CALL,
                    baseConfidence = 76,
                    reason = "Jilani #1 setup: uptrend SNR reclaim with green candle closing above pullback level",
                    priority = 85,
                    context = context,
                )
            }
        }

        // Jilani #6 Doji SNR Sell
        if ((context.isNearResistance || context.zone == ScreenChartAnalyzer.ChartZone.TOP_RESISTANCE) &&
            (c0.isDoji || (c0.relativeBodySize == RelativeBodySize.SMALL && c0.upperWick >= c0.bodyHeight))
        ) {
            matches += createMatch(
                name = "Jilani #6 Doji SNR Sell",
                rawDirection = SignalDirection.PUT,
                baseConfidence = 74,
                reason = "Jilani #6 setup: uptrend doji candle touching resistance SNR zone",
                priority = 84,
                context = context,
            )
        }

        // Jilani #8 SNR Sell
        if (c2 != null && context.trend == ScreenChartAnalyzer.ChartTrend.FALLING) {
            if (c1.color == ExtractedCandleColor.GREEN && c1.isEngulfing && c0.color == ExtractedCandleColor.RED && c0.closeY > c1.closeY) {
                matches += createMatch(
                    name = "Jilani #8 SNR Sell",
                    rawDirection = SignalDirection.PUT,
                    baseConfidence = 76,
                    reason = "Jilani #8 setup: downtrend Green engulfing retested SNR and closed below level",
                    priority = 84,
                    context = context,
                )
            }
        }

        // Jilani #11 Upper Shadow Green-Red-Green
        if (c2 != null && c2.color == ExtractedCandleColor.GREEN && c2.upperWick >= (c2.bodyHeight * 0.5).toInt()) {
            if (c1.color == ExtractedCandleColor.RED && c0.color == ExtractedCandleColor.GREEN) {
                matches += createMatch(
                    name = "Jilani #11 Upper Shadow Green-Red-Green",
                    rawDirection = SignalDirection.CALL,
                    baseConfidence = 74,
                    reason = "Jilani #11 setup: Green with upper shadow, Red pullback, Green confirmation",
                    priority = 83,
                    context = context,
                )
            }
        }

        // Jilani #19 Green-Red-Green Buy
        if (c2 != null && context.trend == ScreenChartAnalyzer.ChartTrend.RISING) {
            if (c2.color == ExtractedCandleColor.GREEN && c1.color == ExtractedCandleColor.RED && c0.color == ExtractedCandleColor.GREEN) {
                if (c0.wickBottomY <= c1.wickBottomY + 2) {
                    matches += createMatch(
                        name = "Jilani #19 Green-Red-Green Buy",
                        rawDirection = SignalDirection.CALL,
                        baseConfidence = 77,
                        reason = "Jilani #19 setup: uptrend Green-Red-Green holding above pullback low",
                        priority = 87,
                        context = context,
                    )
                }
            }
        }

        // Jilani #20 Red-Green-Red Sell
        if (c2 != null && context.trend == ScreenChartAnalyzer.ChartTrend.FALLING) {
            if (c2.color == ExtractedCandleColor.RED && c1.color == ExtractedCandleColor.GREEN && c0.color == ExtractedCandleColor.RED) {
                if (c0.wickTopY >= c1.wickTopY - 2) {
                    matches += createMatch(
                        name = "Jilani #20 Red-Green-Red Sell",
                        rawDirection = SignalDirection.PUT,
                        baseConfidence = 77,
                        reason = "Jilani #20 setup: downtrend Red-Green-Red holding below pullback high",
                        priority = 87,
                        context = context,
                    )
                }
            }
        }

        // Jilani #25 Engulfing Buy
        if (c2 != null && c2.color == ExtractedCandleColor.RED && c1.color == ExtractedCandleColor.GREEN && c1.isEngulfing) {
            if (c0.color == ExtractedCandleColor.RED && c0.closeY < c2.openY + 2) {
                matches += createMatch(
                    name = "Jilani #25 Engulfing Buy",
                    rawDirection = SignalDirection.CALL,
                    baseConfidence = 75,
                    reason = "Jilani #25 setup: green engulfing followed by red holding above open line",
                    priority = 85,
                    context = context,
                )
            }
        }

        // Jilani SNR Buying
        if (context.trend == ScreenChartAnalyzer.ChartTrend.RISING && c1.color == ExtractedCandleColor.RED) {
            if (c0.color == ExtractedCandleColor.GREEN && (c0.lowerWick >= (c0.bodyHeight * 0.4).toInt() || c0.hasGapUp)) {
                matches += createMatch(
                    name = "Jilani SNR Buying",
                    rawDirection = SignalDirection.CALL,
                    baseConfidence = 75,
                    reason = "Jilani SNR Buying setup: uptrend SNR retest holding above level",
                    priority = 83,
                    context = context,
                )
            }
        }

        // Jilani Bullish Sequences: GRRG, RGRG, GGGRG
        val codes = candles.map { it.color.code }
        val seqStr = codes.joinToString("")
        when {
            seqStr.endsWith("GRRG") -> {
                matches += createMatch(
                    name = "Jilani Bullish Sequence GRRG",
                    rawDirection = SignalDirection.CALL,
                    baseConfidence = 74,
                    reason = "Jilani sequence: GRRG pattern completed with bullish reversal confirmation",
                    priority = 81,
                    context = context,
                )
            }
            seqStr.endsWith("RGRG") -> {
                matches += createMatch(
                    name = "Jilani Bullish Sequence RGRG",
                    rawDirection = SignalDirection.CALL,
                    baseConfidence = 74,
                    reason = "Jilani sequence: RGRG alternation completed with bullish reversal confirmation",
                    priority = 81,
                    context = context,
                )
            }
            seqStr.endsWith("GGGRG") -> {
                matches += createMatch(
                    name = "Jilani Bullish Sequence GGGRG",
                    rawDirection = SignalDirection.CALL,
                    baseConfidence = 75,
                    reason = "Jilani sequence: GGGRG trend continuation confirmed",
                    priority = 82,
                    context = context,
                )
            }
        }

        // ------------------ Baba Trader ------------------
        // Baba 3 Green Then Red
        if (c3 != null && c3.color == ExtractedCandleColor.GREEN &&
            c2 != null && c2.color == ExtractedCandleColor.GREEN &&
            c1.color == ExtractedCandleColor.GREEN && c0.color == ExtractedCandleColor.RED
        ) {
            matches += createMatch(
                name = "Baba 3 Green Then Red",
                rawDirection = SignalDirection.PUT,
                baseConfidence = 74,
                reason = "Baba Trader setup: 3 consecutive green candles followed by red exhaustion candle",
                priority = 82,
                context = context,
            )
        }

        // Baba Red-Green-Red Then Green
        if (c3 != null && c3.color == ExtractedCandleColor.RED &&
            c2 != null && c2.color == ExtractedCandleColor.GREEN &&
            c1.color == ExtractedCandleColor.RED && c0.color == ExtractedCandleColor.GREEN
        ) {
            matches += createMatch(
                name = "Baba Red-Green-Red Then Green",
                rawDirection = SignalDirection.CALL,
                baseConfidence = 74,
                reason = "Baba Trader setup: Red-Green-Red oscillation followed by green confirmation",
                priority = 82,
                context = context,
            )
        }

        // ------------------ TR Hamim ------------------
        // TR Hamim Setup-20
        if (c3 != null && c2 != null && context.trend == ScreenChartAnalyzer.ChartTrend.RISING &&
            c3.color == ExtractedCandleColor.GREEN && c2.color == ExtractedCandleColor.GREEN && c1.color == ExtractedCandleColor.GREEN
        ) {
            val total3GreenHeight = c3.bodyHeight + c2.bodyHeight + c1.bodyHeight
            if (c0.color == ExtractedCandleColor.RED && (c0.bodyHeight >= (total3GreenHeight * 0.75).toInt() || c0.closeY >= c3.openY - 2)) {
                matches += createMatch(
                    name = "TR Hamim Setup-20",
                    rawDirection = SignalDirection.CALL,
                    baseConfidence = 77,
                    reason = "TR Hamim Setup-20: uptrend 3 green candles covered by sudden red exhaustion expects bounce",
                    priority = 88,
                    context = context,
                )
            }
        }

        // TR Hamim Setup-8
        if (context.trend == ScreenChartAnalyzer.ChartTrend.FALLING && c1.color == ExtractedCandleColor.RED) {
            if (c0.color == ExtractedCandleColor.GREEN && (c0.upperWick >= (c0.bodyHeight * 0.4).toInt() || context.isNearResistance)) {
                matches += createMatch(
                    name = "TR Hamim Setup-8",
                    rawDirection = SignalDirection.PUT,
                    baseConfidence = 75,
                    reason = "TR Hamim Setup-8: downtrend support break followed by green retrace to SNR expects continuation down",
                    priority = 84,
                    context = context,
                )
            }
        }

        // ------------------ Nafisa Quotex Stage ------------------
        // 67: resistance touch, green rejection candle closing below resistance
        if (context.isNearResistance || context.zone == ScreenChartAnalyzer.ChartZone.TOP_RESISTANCE) {
            if (c0.color == ExtractedCandleColor.GREEN && c0.upperWick >= (c0.bodyHeight * 0.75).toInt()) {
                matches += createMatch(
                    name = "Nafisa Stage 67 Resistance Rejection",
                    rawDirection = SignalDirection.PUT,
                    baseConfidence = 75,
                    reason = "Nafisa Stage 67: green resistance rejection candle with long upper shadow closing below resistance",
                    priority = 85,
                    context = context,
                )
            }
        }

        // 70: uptrend green hammer
        if (context.trend == ScreenChartAnalyzer.ChartTrend.RISING && c0.color == ExtractedCandleColor.GREEN) {
            if (c0.isPinBarHammer || c0.lowerWick >= (c0.bodyHeight * 1.5).toInt()) {
                matches += createMatch(
                    name = "Nafisa Stage 70 Green Hammer",
                    rawDirection = SignalDirection.CALL,
                    baseConfidence = 77,
                    reason = "Nafisa Stage 70: uptrend green hammer showing strong buyer push from lows",
                    priority = 86,
                    context = context,
                )
            }
        }

        // 72: uptrend, two reds break previous green body+wick
        if (c2 != null && context.trend == ScreenChartAnalyzer.ChartTrend.RISING && c2.color == ExtractedCandleColor.GREEN) {
            if (c1.color == ExtractedCandleColor.RED && c0.color == ExtractedCandleColor.RED && c0.wickBottomY > c2.wickBottomY) {
                matches += createMatch(
                    name = "Nafisa Stage 72 Two Reds Break Green",
                    rawDirection = SignalDirection.PUT,
                    baseConfidence = 76,
                    reason = "Nafisa Stage 72: uptrend broken by two consecutive red candles taking out previous green low",
                    priority = 86,
                    context = context,
                )
            }
        }

        // 75: round-number level touch, close below
        if (context.hasRoundNumberLevel && c0.color == ExtractedCandleColor.RED && c0.upperWick >= (c0.bodyHeight * 0.4).toInt()) {
            matches += createMatch(
                name = "Nafisa Stage 75 Round Number",
                rawDirection = SignalDirection.PUT,
                baseConfidence = 74,
                reason = "Nafisa Stage 75: round-number level touch and rejection closing below level",
                priority = 81,
                context = context,
            )
        }

        // 76: resistance spinning top, then strong bearish break
        if (context.isNearResistance || context.zone == ScreenChartAnalyzer.ChartZone.TOP_RESISTANCE) {
            val prevSpinning = c1.isSpinningTop || (c1.relativeBodySize == RelativeBodySize.SMALL && c1.upperWick >= (c1.bodyHeight * 0.5).toInt() && c1.lowerWick >= (c1.bodyHeight * 0.5).toInt())
            val currBearishBreak = c0.color == ExtractedCandleColor.RED && (c0.relativeBodySize == RelativeBodySize.BIG || c0.bodyHeight >= (c1.bodyHeight * 1.3).toInt())
            if (prevSpinning && currBearishBreak) {
                matches += createMatch(
                    name = "Nafisa Stage 76 Spinning Top Break",
                    rawDirection = SignalDirection.PUT,
                    baseConfidence = 77,
                    reason = "Nafisa Stage 76: resistance spinning top hesitation broken by strong bearish impulse",
                    priority = 87,
                    context = context,
                )
            }
        }

        // 77: trendline break in one candle reaching resistance zone
        if ((context.isNearResistance || context.zone == ScreenChartAnalyzer.ChartZone.TOP_RESISTANCE) &&
            c0.color == ExtractedCandleColor.GREEN && (c0.relativeBodySize == RelativeBodySize.BIG || c0.bodyHeight >= (c0.totalHeight * 0.7).toInt())
        ) {
            matches += createMatch(
                name = "Nafisa Stage 77 Trendline Break",
                rawDirection = SignalDirection.PUT,
                baseConfidence = 73,
                reason = "Nafisa Stage 77: single-candle exhaustive surge reaching resistance zone expects rejection",
                priority = 83,
                context = context,
            )
        }

        // 78: bullish harami at a level (small green inside previous big red body at support/level)
        if (context.isNearSupport || context.zone == ScreenChartAnalyzer.ChartZone.BOTTOM_SUPPORT) {
            val prevBigRed = c1.color == ExtractedCandleColor.RED && c1.relativeBodySize == RelativeBodySize.BIG
            val currSmallGreen = c0.color == ExtractedCandleColor.GREEN && c0.relativeBodySize == RelativeBodySize.SMALL &&
                c0.bodyTopY >= c1.bodyTopY && c0.bodyBottomY <= c1.bodyBottomY
            if (prevBigRed && currSmallGreen) {
                matches += createMatch(
                    name = "Nafisa Stage 78 Bullish Harami",
                    rawDirection = SignalDirection.CALL,
                    baseConfidence = 78,
                    reason = "Nafisa Stage 78: bullish harami inside previous big red body at support level",
                    priority = 88,
                    context = context,
                )
            }
        }

        // 79: strong bullish break closing above resistance
        if (c0.color == ExtractedCandleColor.GREEN && (c0.relativeBodySize == RelativeBodySize.BIG || c0.isMarubozu)) {
            if (c0.bodyTopY <= context.recentSwingHighY + 3) {
                matches += createMatch(
                    name = "Nafisa Stage 79 Resistance Break",
                    rawDirection = SignalDirection.CALL,
                    baseConfidence = 78,
                    reason = "Nafisa Stage 79: strong bullish breakout candle closing above resistance level",
                    priority = 88,
                    context = context,
                )
            }
        }

        // 81: tweezer top at resistance (two candles with matching highs at resistance)
        if (context.isNearResistance || context.zone == ScreenChartAnalyzer.ChartZone.TOP_RESISTANCE) {
            if (abs(c1.wickTopY - c0.wickTopY) <= 3 && c0.color == ExtractedCandleColor.RED) {
                matches += createMatch(
                    name = "Nafisa Stage 81 Tweezer Top",
                    rawDirection = SignalDirection.PUT,
                    baseConfidence = 78,
                    reason = "Nafisa Stage 81: tweezer top matching highs at resistance with red reversal candle",
                    priority = 89,
                    context = context,
                )
            }
        }

        if (matches.isEmpty()) return null

        // Pick highest priority match; keep reason concise
        val best = matches.maxByOrNull { it.priority } ?: return null
        val confirmingCount = matches.count { it.direction == best.direction && it.patternName != best.patternName }
        val finalReason = if (confirmingCount > 0) {
            "${best.reason} (+$confirmingCount confirming)"
        } else {
            best.reason
        }

        return best.copy(reason = finalReason)
    }

    private fun createMatch(
        name: String,
        rawDirection: SignalDirection,
        baseConfidence: Int,
        reason: String,
        priority: Int,
        context: ChartContext,
    ): PatternMatchResult {
        var conf = baseConfidence
        var finalDirection = rawDirection
        var conflictReason: String? = null
        var proximityWarning: String? = null
        val lastClosed = context.candles.lastOrNull()

        // Agreement / confluence adjustments
        if (rawDirection == SignalDirection.CALL) {
            if (context.trend == ScreenChartAnalyzer.ChartTrend.RISING) conf += 5
            if (context.zone == ScreenChartAnalyzer.ChartZone.BOTTOM_SUPPORT) conf += 4
            if (context.zone == ScreenChartAnalyzer.ChartZone.MID_RANGE && !context.isNearResistance) conf += 2
            if (lastClosed != null && lastClosed.color == ExtractedCandleColor.GREEN && lastClosed.relativeBodySize != RelativeBodySize.SMALL) {
                conf += 2
            }
            if (context.trend == ScreenChartAnalyzer.ChartTrend.RISING &&
                (context.zone == ScreenChartAnalyzer.ChartZone.BOTTOM_SUPPORT ||
                    (context.zone == ScreenChartAnalyzer.ChartZone.MID_RANGE && !context.isNearResistance)) &&
                lastClosed?.color == ExtractedCandleColor.GREEN
            ) {
                conf += 2
            }
        } else if (rawDirection == SignalDirection.PUT) {
            if (context.trend == ScreenChartAnalyzer.ChartTrend.FALLING) conf += 5
            if (context.zone == ScreenChartAnalyzer.ChartZone.TOP_RESISTANCE) conf += 4
            if (context.zone == ScreenChartAnalyzer.ChartZone.MID_RANGE && !context.isNearSupport) conf += 2
            if (lastClosed != null && lastClosed.color == ExtractedCandleColor.RED && lastClosed.relativeBodySize != RelativeBodySize.SMALL) {
                conf += 2
            }
            if (context.trend == ScreenChartAnalyzer.ChartTrend.FALLING &&
                (context.zone == ScreenChartAnalyzer.ChartZone.TOP_RESISTANCE ||
                    (context.zone == ScreenChartAnalyzer.ChartZone.MID_RANGE && !context.isNearSupport)) &&
                lastClosed?.color == ExtractedCandleColor.RED
            ) {
                conf += 2
            }
        }

        // Strict S/R breakout/breakdown gate:
        // Near resistance, block CALL unless clear strong closed breakout.
        // Near support, block PUT unless clear strong closed breakdown.
        if (rawDirection == SignalDirection.CALL && context.isNearResistance) {
            proximityWarning = "Near resistance - pullback may come"
            val clearBreakout = lastClosed != null &&
                isStrongBullishBreakout(lastClosed, context.priorSwingHighY, context.candles)
            if (!clearBreakout) {
                finalDirection = SignalDirection.WAIT
                conf = 44
                conflictReason = "At resistance — no clear breakout"
            } else {
                conf = (conf - 4).coerceAtMost(78)
                conflictReason = "Resistance breakout — watch retest"
            }
        } else if (rawDirection == SignalDirection.PUT && context.isNearSupport) {
            proximityWarning = "Near support - pullback may come"
            val clearBreakdown = lastClosed != null &&
                isStrongBearishBreakdown(lastClosed, context.priorSwingLowY, context.candles)
            if (!clearBreakdown) {
                finalDirection = SignalDirection.WAIT
                conf = 44
                conflictReason = "At support — no clear breakdown"
            } else {
                conf = (conf - 4).coerceAtMost(78)
                conflictReason = "Support breakdown — watch retest"
            }
        }

        // Partial conflicts: prefer directional signal with honest lower confidence instead of WAIT
        if (finalDirection == SignalDirection.CALL) {
            if (context.trend == ScreenChartAnalyzer.ChartTrend.FALLING && !context.isNearSupport) {
                conf = (conf - 16).coerceIn(50, 62)
                if (conflictReason == null) conflictReason = "Against downtrend — lower conf"
            } else if (context.trend == ScreenChartAnalyzer.ChartTrend.FLAT) {
                conf = (conf - 7).coerceIn(52, 72)
                if (conflictReason == null) conflictReason = "Sideways range — lower conf"
            }
        } else if (finalDirection == SignalDirection.PUT) {
            if (context.trend == ScreenChartAnalyzer.ChartTrend.RISING && !context.isNearResistance) {
                conf = (conf - 16).coerceIn(50, 62)
                if (conflictReason == null) conflictReason = "Against uptrend — lower conf"
            } else if (context.trend == ScreenChartAnalyzer.ChartTrend.FLAT) {
                conf = (conf - 7).coerceIn(52, 72)
                if (conflictReason == null) conflictReason = "Sideways range — lower conf"
            }
        }

        // Forming-candle caution (still prefers directional signal when closed setup holds)
        if (context.isLastCandleForming && finalDirection != SignalDirection.WAIT) {
            val forming = context.formingCandle
            val opposes = (finalDirection == SignalDirection.CALL && forming?.color == ExtractedCandleColor.RED) ||
                (finalDirection == SignalDirection.PUT && forming?.color == ExtractedCandleColor.GREEN)
            conf -= if (opposes) 6 else 3
            val formingNote = if (opposes) {
                "Forming candle opposes — lower conf"
            } else {
                "Live candle forming — used closed"
            }
            conflictReason = conflictReason?.let { "$it • $formingNote" } ?: formingNote
        }

        val clampedConfidence = if (finalDirection == SignalDirection.WAIT) {
            conf.coerceIn(38, 49)
        } else {
            conf.coerceIn(50, MAX_CONFIDENCE)
        }
        val finalWarning = proximityWarning ?: evaluateProximityWarning(
            finalDirection,
            context.isNearResistance,
            context.isNearSupport,
        )

        return PatternMatchResult(
            patternName = name,
            direction = finalDirection,
            confidence = clampedConfidence,
            reason = reason,
            conflictReason = conflictReason,
            proximityWarning = finalWarning,
            priority = priority,
        )
    }

    private const val MAX_CONFIDENCE = 85

    fun evaluateProximityWarning(
        direction: SignalDirection,
        isNearResistance: Boolean,
        isNearSupport: Boolean,
    ): String? {
        return when {
            direction == SignalDirection.CALL && isNearResistance -> "Near resistance - pullback may come"
            direction == SignalDirection.PUT && isNearSupport -> "Near support - pullback may come"
            else -> null
        }
    }
}
