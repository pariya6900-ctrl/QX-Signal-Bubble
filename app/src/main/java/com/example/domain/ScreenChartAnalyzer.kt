package com.example.domain

import android.graphics.Bitmap
import com.example.model.AnalysisSource
import com.example.model.SignalDirection
import com.example.model.SignalResult
import kotlin.math.max
import kotlin.math.min

sealed interface ScreenChartOutcome {
    data class Success(val signal: SignalResult) : ScreenChartOutcome
    data class NoChart(val reason: String) : ScreenChartOutcome
    data class Failure(val reason: String) : ScreenChartOutcome
}

object ScreenChartAnalyzer {

    private const val MIN_CLUSTERS = 3
    private const val MIN_TOTAL_CANDLE_PIXELS = 36
    private const val MAX_SCREEN_CONFIDENCE = 85
    private const val MIN_SCREEN_CONFIDENCE = 50

    enum class CandleColor(val shortCode: String) {
        GREEN("G"),
        RED("R"),
    }

    enum class ChartTrend(val label: String) {
        RISING("Uptrend"),
        FALLING("Downtrend"),
        FLAT("Sideways"),
    }

    enum class ChartZone(val label: String) {
        TOP_RESISTANCE("Near top (resistance zone)"),
        BOTTOM_SUPPORT("Near bottom (support zone)"),
        MID_RANGE("Mid-range"),
    }

    data class DetectedCandle(
        val centerX: Int,
        val color: CandleColor,
        val wickTopY: Int,
        val wickBottomY: Int,
        val bodyTopY: Int,
        val bodyBottomY: Int,
        val pixelCount: Int,
    ) {
        val bodyCenterY: Double get() = (bodyTopY + bodyBottomY) / 2.0
        val bodyHeight: Int get() = (bodyBottomY - bodyTopY + 1).coerceAtLeast(1)
        val totalHeight: Int get() = (wickBottomY - wickTopY + 1).coerceAtLeast(1)
        val upperWick: Int get() = (bodyTopY - wickTopY).coerceAtLeast(0)
        val lowerWick: Int get() = (wickBottomY - bodyBottomY).coerceAtLeast(0)
    }

    fun analyzeBitmap(
        bitmap: Bitmap,
        detectedPairLabel: String,
        hasRoundNumberLevel: Boolean = false,
        nowMillis: Long = System.currentTimeMillis(),
    ): ScreenChartOutcome {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 80 || h < 80) {
            return ScreenChartOutcome.Failure("captured frame too small (${w}x$h)")
        }

        // Generous chart crop: middle 68% of height (14%..82%) and 1%..95% width
        val leftX = (w * 0.01f).toInt().coerceIn(0, w - 1)
        val rightX = (w * 0.95f).toInt().coerceIn(leftX + 1, w)
        val topY = (h * 0.14f).toInt().coerceIn(0, h - 1)
        val bottomY = (h * 0.82f).toInt().coerceIn(topY + 1, h)

        val cropW = rightX - leftX
        val cropH = bottomY - topY
        if (cropW < 40 || cropH < 40) {
            return ScreenChartOutcome.Failure("chart crop invalid")
        }

        val pixels = IntArray(cropW * cropH)
        bitmap.getPixels(pixels, 0, cropW, leftX, topY, cropW, cropH)
        val secondInMinute = ((nowMillis / 1000L) % 60L).toInt()
        val assumeForming = secondInMinute < 54
        return analyzeCroppedPixels(
            pixels = pixels,
            cropW = cropW,
            cropH = cropH,
            detectedPairLabel = detectedPairLabel,
            hasRoundNumberLevel = hasRoundNumberLevel,
            nowMillis = nowMillis,
            assumeLastCandleForming = assumeForming,
        )
    }

    /**
     * Read-only extraction of the rightmost live candle on screen for Auto Mode
     * momentum tracking across consecutive frames.
     */
    fun extractRightmostCandleSnapshot(
        bitmap: Bitmap,
        pairLabel: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): LiveCandleSnapshot? {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 80 || h < 80) return null

        val leftX = (w * 0.01f).toInt().coerceIn(0, w - 1)
        val rightX = (w * 0.95f).toInt().coerceIn(leftX + 1, w)
        val topY = (h * 0.14f).toInt().coerceIn(0, h - 1)
        val bottomY = (h * 0.82f).toInt().coerceIn(topY + 1, h)
        val cropW = rightX - leftX
        val cropH = bottomY - topY
        if (cropW < 40 || cropH < 40) return null

        val pixels = IntArray(cropW * cropH)
        bitmap.getPixels(pixels, 0, cropW, leftX, topY, cropW, cropH)

        val greenCounts = IntArray(cropW)
        val redCounts = IntArray(cropW)
        for (y in 0 until cropH) {
            val rowOffset = y * cropW
            for (x in 0 until cropW) {
                when (classifyCandlePixel(pixels[rowOffset + x])) {
                    CandleColor.GREEN -> greenCounts[x]++
                    CandleColor.RED -> redCounts[x]++
                    null -> Unit
                }
            }
        }

        val minPixelsPerCol = 2
        val colColors = arrayOfNulls<CandleColor>(cropW)
        for (x in 0 until cropW) {
            val g = greenCounts[x]
            val r = redCounts[x]
            colColors[x] = when {
                g >= minPixelsPerCol && g > r * 1.2 -> CandleColor.GREEN
                r >= minPixelsPerCol && r > g * 1.2 -> CandleColor.RED
                else -> null
            }
        }

        val maxCandleWidth = max(16, (cropW * 0.11f).toInt())
        var lastCluster: DetectedCandle? = null
        var x = 0
        while (x < cropW) {
            val color = colColors[x]
            if (color == null) {
                x++
                continue
            }
            val startX = x
            var endX = x
            var scan = x + 1
            while (scan < cropW) {
                if (colColors[scan] == color) {
                    endX = scan
                    scan++
                } else if (scan + 1 < cropW && colColors[scan] == null && colColors[scan + 1] == color) {
                    endX = scan + 1
                    scan += 2
                } else {
                    break
                }
            }
            x = scan

            val clusterWidth = endX - startX + 1
            if (clusterWidth < 2 || clusterWidth > maxCandleWidth) continue
            val cluster = extractClusterMetrics(pixels, cropW, cropH, startX, endX, color)
            if (cluster != null) {
                lastCluster = cluster
            }
        }

        val candle = lastCluster ?: return null
        return LiveCandleSnapshot(
            pairLabel = pairLabel,
            color = candle.color,
            bodyHeight = candle.bodyHeight,
            totalHeight = candle.totalHeight,
            upperWick = candle.upperWick,
            lowerWick = candle.lowerWick,
            bodyCenterY = candle.bodyCenterY,
            wickTopY = candle.wickTopY,
            wickBottomY = candle.wickBottomY,
            timestampMillis = nowMillis,
        )
    }

    fun analyzeCroppedPixels(
        pixels: IntArray,
        cropW: Int,
        cropH: Int,
        detectedPairLabel: String,
        hasRoundNumberLevel: Boolean = false,
        nowMillis: Long = System.currentTimeMillis(),
        assumeLastCandleForming: Boolean = false,
    ): ScreenChartOutcome {
        if (pixels.size < cropW * cropH || cropW < 20 || cropH < 20) {
            return ScreenChartOutcome.Failure("invalid pixel buffer")
        }

        val greenCounts = IntArray(cropW)
        val redCounts = IntArray(cropW)
        var totalCandlePixels = 0

        // Pass 1: count green/teal and red candle pixels per x column
        for (y in 0 until cropH) {
            val rowOffset = y * cropW
            for (x in 0 until cropW) {
                when (classifyCandlePixel(pixels[rowOffset + x])) {
                    CandleColor.GREEN -> {
                        greenCounts[x]++
                        totalCandlePixels++
                    }
                    CandleColor.RED -> {
                        redCounts[x]++
                        totalCandlePixels++
                    }
                    null -> Unit
                }
            }
        }

        if (totalCandlePixels < MIN_TOTAL_CANDLE_PIXELS) {
            return ScreenChartOutcome.NoChart("No chart candle pixels detected ($totalCandlePixels candle px found)")
        }

        // Tolerant per-column threshold so zoomed-out Quotex candles are kept
        val minPixelsPerCol = 2
        val colColors = arrayOfNulls<CandleColor>(cropW)
        for (x in 0 until cropW) {
            val g = greenCounts[x]
            val r = redCounts[x]
            colColors[x] = when {
                g >= minPixelsPerCol && g > r * 1.2 -> CandleColor.GREEN
                r >= minPixelsPerCol && r > g * 1.2 -> CandleColor.RED
                else -> null
            }
        }

        // Pass 2: cluster adjacent active columns of the same color (allowing 1px AA gap)
        val maxCandleWidth = max(16, (cropW * 0.11f).toInt())
        val clusters = mutableListOf<DetectedCandle>()
        var x = 0
        while (x < cropW) {
            val color = colColors[x]
            if (color == null) {
                x++
                continue
            }
            val startX = x
            var endX = x
            var scan = x + 1
            while (scan < cropW) {
                if (colColors[scan] == color) {
                    endX = scan
                    scan++
                } else if (scan + 1 < cropW && colColors[scan] == null && colColors[scan + 1] == color) {
                    endX = scan + 1
                    scan += 2
                } else {
                    break
                }
            }
            x = scan

            val clusterWidth = endX - startX + 1
            if (clusterWidth < 2 || clusterWidth > maxCandleWidth) continue

            val cluster = extractClusterMetrics(pixels, cropW, cropH, startX, endX, color)
            if (cluster != null) {
                clusters += cluster
            }
        }

        if (clusters.size < MIN_CLUSTERS) {
            return ScreenChartOutcome.NoChart(
                "Too few candle columns (${clusters.size} candles detected, need $MIN_CLUSTERS+)",
            )
        }

        val recent = clusters.takeLast(12)
        val isFormingLast = recent.size >= 4 &&
            (assumeLastCandleForming || isRightmostCandleVisuallyForming(recent))
        val closedRaw = if (isFormingLast) recent.dropLast(1) else recent
        val closedAll = if (isFormingLast && clusters.size >= 4) clusters.dropLast(1) else clusters
        val formingRaw = if (isFormingLast) recent.last() else null

        val sequence = recent.joinToString(" ") { it.color.shortCode }
        val trend = computeTrend(closedRaw)
        val zoneInfo = computeZone(closedAll, closedRaw.last())

        val isOtc = detectedPairLabel.contains("OTC", ignoreCase = true)
        val richAll = CandlePatternEngine.buildRichCandles(recent)
        val richClosed = if (isFormingLast) richAll.dropLast(1) else richAll
        val richForming = if (isFormingLast) richAll.last() else null

        val patternContext = CandlePatternEngine.buildContext(
            candles = richClosed,
            trend = trend,
            zone = zoneInfo.first,
            posFromTop = zoneInfo.second,
            isOtc = isOtc,
            hasRoundNumberLevel = hasRoundNumberLevel,
            isLastCandleForming = isFormingLast,
            formingCandle = richForming,
        )
        val patternMatch = CandlePatternEngine.matchPatterns(patternContext)

        val signal = buildScreenSignal(
            detectedPairLabel = detectedPairLabel,
            closedRecent = closedRaw,
            formingRaw = formingRaw,
            isFormingLast = isFormingLast,
            sequence = sequence,
            trend = trend,
            zone = zoneInfo.first,
            posFromTop = zoneInfo.second,
            patternMatch = patternMatch,
            patternContext = patternContext,
            nowMillis = nowMillis,
        )
        return ScreenChartOutcome.Success(signal)
    }

    private fun isRightmostCandleVisuallyForming(candles: List<DetectedCandle>): Boolean {
        if (candles.size < 4) return false
        val last = candles.last()
        val prior = candles.dropLast(1)
        val medianBody = prior.map { it.bodyHeight.toDouble() }.sorted().let { it[it.size / 2] }.coerceAtLeast(1.0)
        val medianTotal = prior.map { it.totalHeight.toDouble() }.sorted().let { it[it.size / 2] }.coerceAtLeast(1.0)
        val tinyBody = last.bodyHeight <= 2 || last.bodyHeight <= (last.totalHeight * 0.16).toInt()
        val muchSmaller = last.bodyHeight < medianBody * 0.72 || last.totalHeight < medianTotal * 0.65
        return tinyBody || muchSmaller
    }

    private fun extractClusterMetrics(
        pixels: IntArray,
        cropW: Int,
        cropH: Int,
        startX: Int,
        endX: Int,
        color: CandleColor,
    ): DetectedCandle? {
        var wickTop = Int.MAX_VALUE
        var wickBottom = -1
        var totalMatching = 0
        var maxRowWidth = 0
        val rowWidths = IntArray(cropH)

        for (y in 0 until cropH) {
            val rowOffset = y * cropW
            var rowCount = 0
            for (x in startX..endX) {
                if (classifyCandlePixel(pixels[rowOffset + x]) == color) {
                    rowCount++
                }
            }
            if (rowCount > 0) {
                rowWidths[y] = rowCount
                totalMatching += rowCount
                if (y < wickTop) wickTop = y
                if (y > wickBottom) wickBottom = y
                if (rowCount > maxRowWidth) maxRowWidth = rowCount
            }
        }

        if (totalMatching < 4 || wickBottom <= wickTop || (wickBottom - wickTop + 1) < 3) {
            return null
        }

        val bodyThreshold = max(1, (maxRowWidth * 0.55f).toInt())
        var bodyTop = Int.MAX_VALUE
        var bodyBottom = -1
        for (y in wickTop..wickBottom) {
            if (rowWidths[y] >= bodyThreshold) {
                if (y < bodyTop) bodyTop = y
                if (y > bodyBottom) bodyBottom = y
            }
        }
        if (bodyBottom < bodyTop) {
            bodyTop = wickTop
            bodyBottom = wickBottom
        }

        return DetectedCandle(
            centerX = (startX + endX) / 2,
            color = color,
            wickTopY = wickTop,
            wickBottomY = wickBottom,
            bodyTopY = bodyTop,
            bodyBottomY = bodyBottom,
            pixelCount = totalMatching,
        )
    }

    private fun computeTrend(recent: List<DetectedCandle>): ChartTrend {
        if (recent.size < 3) return ChartTrend.FLAT
        val mid = recent.size / 2
        val firstHalfAvgY = recent.take(mid).map { it.bodyCenterY }.average()
        val secondHalfAvgY = recent.drop(mid).map { it.bodyCenterY }.average()

        val spanY = (recent.maxOf { it.wickBottomY } - recent.minOf { it.wickTopY })
            .coerceAtLeast(12)
            .toDouble()
        val riseOnScreen = firstHalfAvgY - secondHalfAvgY

        return when {
            riseOnScreen > spanY * 0.08 -> ChartTrend.RISING
            riseOnScreen < -spanY * 0.08 -> ChartTrend.FALLING
            else -> ChartTrend.FLAT
        }
    }

    private fun computeZone(
        allCandles: List<DetectedCandle>,
        last: DetectedCandle,
    ): Pair<ChartZone, Double> {
        val minY = allCandles.minOf { it.wickTopY }.toDouble()
        val maxY = allCandles.maxOf { it.wickBottomY }.toDouble()
        val range = (maxY - minY).coerceAtLeast(10.0)
        val posFromTop = ((last.bodyCenterY - minY) / range).coerceIn(0.0, 1.0)
        val zone = when {
            posFromTop <= 0.24 -> ChartZone.TOP_RESISTANCE
            posFromTop >= 0.76 -> ChartZone.BOTTOM_SUPPORT
            else -> ChartZone.MID_RANGE
        }
        return zone to posFromTop
    }

    private fun buildScreenSignal(
        detectedPairLabel: String,
        closedRecent: List<DetectedCandle>,
        formingRaw: DetectedCandle?,
        isFormingLast: Boolean,
        sequence: String,
        trend: ChartTrend,
        zone: ChartZone,
        posFromTop: Double,
        patternMatch: PatternMatchResult?,
        patternContext: ChartContext,
        nowMillis: Long,
    ): SignalResult {
        val enterAt = SignalAnalyzer.nextMinuteOpenMillis(nowMillis)
        val endsAt = enterAt + 60_000L
        val zoneSummary = "${trend.label} • ${zone.label}"

        if (patternMatch != null) {
            val reasons = buildList {
                add(patternMatch.reason)
                add(zoneSummary)
            }
            val failedReasons = patternMatch.conflictReason?.let { listOf(it) } ?: emptyList()
            return SignalResult(
                detectedPairLabel = detectedPairLabel,
                direction = patternMatch.direction,
                confidencePercent = patternMatch.confidence.coerceIn(
                    if (patternMatch.direction == SignalDirection.WAIT) 38 else MIN_SCREEN_CONFIDENCE,
                    if (patternMatch.direction == SignalDirection.WAIT) 49 else MAX_SCREEN_CONFIDENCE,
                ),
                signalTimeMillis = nowMillis,
                enterAtMillis = enterAt,
                endsAtMillis = endsAt,
                isLiveData = false,
                lastCandleTimeSec = null,
                lastCandlePrice = null,
                reasons = reasons,
                failedReasons = failedReasons,
                source = AnalysisSource.SCREEN_ANALYSIS,
                detectedCandleSequence = sequence,
                chartZoneSummary = zoneSummary,
                matchedPatternName = patternMatch.patternName,
                proximityWarning = patternMatch.proximityWarning,
            )
        }

        val last = closedRecent.last()
        val prev = if (closedRecent.size >= 2) closedRecent[closedRecent.lastIndex - 1] else last
        val lastClosedRich = patternContext.candles.lastOrNull()
        val medianBody = closedRecent.map { it.bodyHeight.toDouble() }
            .sorted()
            .let { it[it.size / 2] }
            .coerceAtLeast(1.0)
        val lastBodyRel = last.bodyHeight / medianBody
        val hasUpperRejection = last.upperWick > last.bodyHeight * 0.85
        val hasLowerRejection = last.lowerWick > last.bodyHeight * 0.85
        val lastTwoGreen = closedRecent.size >= 2 && last.color == CandleColor.GREEN && prev.color == CandleColor.GREEN
        val lastTwoRed = closedRecent.size >= 2 && last.color == CandleColor.RED && prev.color == CandleColor.RED
        val lastWindow = closedRecent.takeLast(5)
        val flips = if (lastWindow.size >= 2) {
            (1 until lastWindow.size).count { lastWindow[it].color != lastWindow[it - 1].color }
        } else {
            0
        }
        val chartSpanY = (closedRecent.maxOf { it.wickBottomY } - closedRecent.minOf { it.wickTopY })
            .coerceAtLeast(12)
            .toDouble()
        val smallCount = lastWindow.count {
            it.bodyHeight <= medianBody * 0.72 ||
                it.bodyHeight <= chartSpanY * 0.14 ||
                it.bodyHeight <= 4
        }
        val lastIsIndecisive = last.bodyHeight <= (last.totalHeight * 0.24).toInt() &&
            last.upperWick >= last.bodyHeight && last.lowerWick >= last.bodyHeight

        val trulyChoppy = trend == ChartTrend.FLAT &&
            (lastIsIndecisive || (lastWindow.size >= 4 && flips >= lastWindow.size - 2 && smallCount >= (lastWindow.size + 1) / 2 && !lastTwoGreen && !lastTwoRed))

        if (trulyChoppy) {
            return SignalResult(
                detectedPairLabel = detectedPairLabel,
                direction = SignalDirection.WAIT,
                confidencePercent = 42,
                signalTimeMillis = nowMillis,
                enterAtMillis = enterAt,
                endsAtMillis = endsAt,
                isLiveData = false,
                lastCandleTimeSec = null,
                lastCandlePrice = null,
                reasons = emptyList(),
                failedReasons = listOf("Sideways choppy small candles — unclear"),
                source = AnalysisSource.SCREEN_ANALYSIS,
                detectedCandleSequence = sequence,
                chartZoneSummary = zoneSummary,
                matchedPatternName = "None matched",
                proximityWarning = null,
            )
        }

        // Determine directional lean from the LAST CLOSED candle, trend, and S/R zone.
        val greenCount = lastWindow.count { it.color == CandleColor.GREEN }
        val redCount = lastWindow.count { it.color == CandleColor.RED }

        val chosenDirection: SignalDirection
        val reasons = mutableListOf<String>()
        val failedReasons = mutableListOf<String>()
        var conf = 54

        when (trend) {
            ChartTrend.RISING -> {
                if (last.color == CandleColor.GREEN) {
                    chosenDirection = SignalDirection.CALL
                    conf = 68
                    reasons += "Uptrend + closed green candle"
                    if (lastTwoGreen) {
                        conf += 5
                        reasons += "2 green closes in a row"
                    }
                    if (lastBodyRel >= 1.0) conf += 3
                    if (hasUpperRejection) {
                        conf -= 6
                        failedReasons += "Upper wick caution"
                    }
                } else if (lastTwoRed && lastBodyRel >= 1.0) {
                    chosenDirection = SignalDirection.PUT
                    conf = 56
                    reasons += "2 red closes reversing uptrend"
                    failedReasons += "Against uptrend — lower conf"
                } else {
                    chosenDirection = SignalDirection.CALL
                    conf = 55
                    reasons += "Uptrend after minor red pullback"
                    failedReasons += "Last closed red — lower conf"
                }
            }
            ChartTrend.FALLING -> {
                if (last.color == CandleColor.RED) {
                    chosenDirection = SignalDirection.PUT
                    conf = 68
                    reasons += "Downtrend + closed red candle"
                    if (lastTwoRed) {
                        conf += 5
                        reasons += "2 red closes in a row"
                    }
                    if (lastBodyRel >= 1.0) conf += 3
                    if (hasLowerRejection) {
                        conf -= 6
                        failedReasons += "Lower wick caution"
                    }
                } else if (lastTwoGreen && lastBodyRel >= 1.0) {
                    chosenDirection = SignalDirection.CALL
                    conf = 56
                    reasons += "2 green closes reversing downtrend"
                    failedReasons += "Against downtrend — lower conf"
                } else {
                    chosenDirection = SignalDirection.PUT
                    conf = 55
                    reasons += "Downtrend after minor green bounce"
                    failedReasons += "Last closed green — lower conf"
                }
            }
            ChartTrend.FLAT -> {
                val bullLean = lastTwoGreen ||
                    (last.color == CandleColor.GREEN && (greenCount > redCount || hasLowerRejection || lastBodyRel >= 0.95))
                val bearLean = lastTwoRed ||
                    (last.color == CandleColor.RED && (redCount > greenCount || hasUpperRejection || lastBodyRel >= 0.95))
                chosenDirection = when {
                    bullLean && !bearLean -> SignalDirection.CALL
                    bearLean && !bullLean -> SignalDirection.PUT
                    last.color == CandleColor.GREEN -> SignalDirection.CALL
                    else -> SignalDirection.PUT
                }
                conf = if (lastTwoGreen || lastTwoRed) 59 else 53
                val leanWord = if (chosenDirection == SignalDirection.CALL) "bullish" else "bearish"
                reasons += "Sideways range, slight $leanWord lean"
                failedReasons += "Flat trend — lower conf"
            }
        }

        // Zone agreement bonus / strict S/R breakout-breakdown gate
        var proximityWarning: String? = null
        if (chosenDirection == SignalDirection.CALL) {
            if (zone == ChartZone.BOTTOM_SUPPORT) {
                conf += 5
                reasons += "Bounce near support"
            } else if (zone == ChartZone.MID_RANGE && !patternContext.isNearResistance) {
                conf += 3
            }
            if (patternContext.isNearResistance || posFromTop <= 0.22) {
                proximityWarning = "Near resistance - pullback may come"
                val clearBreakout = lastClosedRich != null &&
                    CandlePatternEngine.isStrongBullishBreakout(
                        closedCandle = lastClosedRich,
                        priorSwingHighY = patternContext.priorSwingHighY,
                        candles = patternContext.candles,
                    )
                if (!clearBreakout) {
                    return SignalResult(
                        detectedPairLabel = detectedPairLabel,
                        direction = SignalDirection.WAIT,
                        confidencePercent = 44,
                        signalTimeMillis = nowMillis,
                        enterAtMillis = enterAt,
                        endsAtMillis = endsAt,
                        isLiveData = false,
                        lastCandleTimeSec = null,
                        lastCandlePrice = null,
                        reasons = emptyList(),
                        failedReasons = listOf("At resistance — no clear breakout"),
                        source = AnalysisSource.SCREEN_ANALYSIS,
                        detectedCandleSequence = sequence,
                        chartZoneSummary = zoneSummary,
                        matchedPatternName = "None matched",
                        proximityWarning = proximityWarning,
                    )
                }
                conf = (conf - 4).coerceAtMost(76)
                failedReasons += "Breakout at resistance — watch retest"
            }
        } else {
            if (zone == ChartZone.TOP_RESISTANCE) {
                conf += 5
                reasons += "Rejection near resistance"
            } else if (zone == ChartZone.MID_RANGE && !patternContext.isNearSupport) {
                conf += 3
            }
            if (patternContext.isNearSupport || posFromTop >= 0.78) {
                proximityWarning = "Near support - pullback may come"
                val clearBreakdown = lastClosedRich != null &&
                    CandlePatternEngine.isStrongBearishBreakdown(
                        closedCandle = lastClosedRich,
                        priorSwingLowY = patternContext.priorSwingLowY,
                        candles = patternContext.candles,
                    )
                if (!clearBreakdown) {
                    return SignalResult(
                        detectedPairLabel = detectedPairLabel,
                        direction = SignalDirection.WAIT,
                        confidencePercent = 44,
                        signalTimeMillis = nowMillis,
                        enterAtMillis = enterAt,
                        endsAtMillis = endsAt,
                        isLiveData = false,
                        lastCandleTimeSec = null,
                        lastCandlePrice = null,
                        reasons = emptyList(),
                        failedReasons = listOf("At support — no clear breakdown"),
                        source = AnalysisSource.SCREEN_ANALYSIS,
                        detectedCandleSequence = sequence,
                        chartZoneSummary = zoneSummary,
                        matchedPatternName = "None matched",
                        proximityWarning = proximityWarning,
                    )
                }
                conf = (conf - 4).coerceAtMost(76)
                failedReasons += "Breakdown at support — watch retest"
            }
        }

        // Forming-candle caution (keeps directional signal with lower confidence)
        if (isFormingLast) {
            val opposes = (chosenDirection == SignalDirection.CALL && formingRaw?.color == CandleColor.RED) ||
                (chosenDirection == SignalDirection.PUT && formingRaw?.color == CandleColor.GREEN)
            conf -= if (opposes) 6 else 3
            failedReasons += if (opposes) {
                "Forming candle opposes — lower conf"
            } else {
                "Live candle forming — used closed"
            }
        }

        val finalConf = conf.coerceIn(MIN_SCREEN_CONFIDENCE, MAX_SCREEN_CONFIDENCE)
        val finalWarning = proximityWarning ?: CandlePatternEngine.evaluateProximityWarning(
            direction = chosenDirection,
            isNearResistance = patternContext.isNearResistance,
            isNearSupport = patternContext.isNearSupport,
        )

        return SignalResult(
            detectedPairLabel = detectedPairLabel,
            direction = chosenDirection,
            confidencePercent = finalConf,
            signalTimeMillis = nowMillis,
            enterAtMillis = enterAt,
            endsAtMillis = endsAt,
            isLiveData = false,
            lastCandleTimeSec = null,
            lastCandlePrice = null,
            reasons = reasons.take(3),
            failedReasons = failedReasons.take(2),
            source = AnalysisSource.SCREEN_ANALYSIS,
            detectedCandleSequence = sequence,
            chartZoneSummary = zoneSummary,
            matchedPatternName = "None matched",
            proximityWarning = finalWarning,
        )
    }

    /**
     * Wide HSV + RGB channel-dominance classifier tuned for Quotex dark charts
     * (teal/emerald greens and coral/crimson reds, including anti-aliased edges).
     */
    fun classifyCandlePixel(argb: Int): CandleColor? {
        val rInt = (argb ushr 16) and 0xFF
        val gInt = (argb ushr 8) and 0xFF
        val bInt = argb and 0xFF

        val r = rInt / 255f
        val g = gInt / 255f
        val b = bInt / 255f

        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val delta = maxC - minC

        if (maxC < 0.20f || delta <= 0.001f) return null
        val sat = delta / maxC
        if (sat < 0.20f) return null

        var hue = when (maxC) {
            r -> 60f * (((g - b) / delta) % 6f)
            g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }
        if (hue < 0f) hue += 360f

        return when {
            hue in 80f..195f && sat >= 0.20f && (gInt - rInt) >= 15 -> CandleColor.GREEN
            (hue <= 28f || hue >= 325f) && sat >= 0.22f && (rInt - gInt) >= 15 -> CandleColor.RED
            else -> null
        }
    }
}
