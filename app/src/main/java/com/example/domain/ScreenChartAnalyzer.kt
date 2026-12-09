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
    private const val MAX_SCREEN_CONFIDENCE = 82
    private const val MIN_SCREEN_CONFIDENCE = 56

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
        return analyzeCroppedPixels(pixels, cropW, cropH, detectedPairLabel, hasRoundNumberLevel, nowMillis)
    }

    fun analyzeCroppedPixels(
        pixels: IntArray,
        cropW: Int,
        cropH: Int,
        detectedPairLabel: String,
        hasRoundNumberLevel: Boolean = false,
        nowMillis: Long = System.currentTimeMillis(),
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
        val sequence = recent.joinToString(" ") { it.color.shortCode }
        val trend = computeTrend(recent)
        val zoneInfo = computeZone(clusters, recent.last())

        val isOtc = detectedPairLabel.contains("OTC", ignoreCase = true)
        val richCandles = CandlePatternEngine.buildRichCandles(recent)
        val patternContext = CandlePatternEngine.buildContext(
            candles = richCandles,
            trend = trend,
            zone = zoneInfo.first,
            posFromTop = zoneInfo.second,
            isOtc = isOtc,
            hasRoundNumberLevel = hasRoundNumberLevel,
        )
        val patternMatch = CandlePatternEngine.matchPatterns(patternContext)

        val signal = buildScreenSignal(
            detectedPairLabel = detectedPairLabel,
            recent = recent,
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
        recent: List<DetectedCandle>,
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
            val reasons = mutableListOf<String>()
            reasons += patternMatch.reason
            reasons += zoneSummary
            val failedReasons = mutableListOf<String>()
            if (patternMatch.conflictReason != null) {
                failedReasons += patternMatch.conflictReason
            }
            return SignalResult(
                detectedPairLabel = detectedPairLabel,
                direction = patternMatch.direction,
                confidencePercent = patternMatch.confidence,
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

        val last = recent.last()
        val prev = recent[recent.lastIndex - 1]
        val avgBody = recent.map { it.bodyHeight }.average().coerceAtLeast(1.0)
        val lastBodyRel = last.bodyHeight / avgBody
        val hasUpperRejection = last.upperWick > last.bodyHeight * 0.75
        val hasLowerRejection = last.lowerWick > last.bodyHeight * 0.75
        val lastTwoGreen = last.color == CandleColor.GREEN && prev.color == CandleColor.GREEN
        val lastTwoRed = last.color == CandleColor.RED && prev.color == CandleColor.RED

        val bullishTrendCall = trend == ChartTrend.RISING &&
            last.color == CandleColor.GREEN &&
            posFromTop > 0.14 &&
            !hasUpperRejection

        val supportBounceCall = zone == ChartZone.BOTTOM_SUPPORT &&
            last.color == CandleColor.GREEN &&
            (lastTwoGreen || (hasLowerRejection && lastBodyRel >= 0.65))

        if (bullishTrendCall || supportBounceCall) {
            var conf = 59
            val reasons = mutableListOf<String>()
            if (trend == ChartTrend.RISING) {
                conf += 6
                reasons += "Visible chart trend is rising across last ${recent.size} candles"
            }
            if (lastTwoGreen) {
                conf += 6
                reasons += "Consecutive green confirmation candles ($sequence)"
            } else {
                reasons += "Green confirmation candle detected"
            }
            if (zone == ChartZone.BOTTOM_SUPPORT) {
                conf += 4
                reasons += "Bullish bounce near visible support zone"
            } else if (zone == ChartZone.MID_RANGE) {
                conf += 4
                reasons += "Price in mid-range with room below top resistance"
            }
            if (lastBodyRel >= 0.95) {
                conf += 3
                reasons += "Healthy green candle body vs recent average"
            }
            val finalConf = conf.coerceIn(MIN_SCREEN_CONFIDENCE, MAX_SCREEN_CONFIDENCE)
            val proximityWarning = CandlePatternEngine.evaluateProximityWarning(
                direction = SignalDirection.CALL,
                isNearResistance = patternContext.isNearResistance,
                isNearSupport = patternContext.isNearSupport,
            )
            return SignalResult(
                detectedPairLabel = detectedPairLabel,
                direction = SignalDirection.CALL,
                confidencePercent = finalConf,
                signalTimeMillis = nowMillis,
                enterAtMillis = enterAt,
                endsAtMillis = endsAt,
                isLiveData = false,
                lastCandleTimeSec = null,
                lastCandlePrice = null,
                reasons = reasons,
                failedReasons = if (zone == ChartZone.TOP_RESISTANCE) {
                    listOf("Approaching upper chart region — watch for resistance")
                } else {
                    emptyList()
                },
                source = AnalysisSource.SCREEN_ANALYSIS,
                detectedCandleSequence = sequence,
                chartZoneSummary = zoneSummary,
                matchedPatternName = "None matched",
                proximityWarning = proximityWarning,
            )
        }

        val bearishTrendPut = trend == ChartTrend.FALLING &&
            last.color == CandleColor.RED &&
            posFromTop < 0.86 &&
            !hasLowerRejection

        val topRejectionPut = zone == ChartZone.TOP_RESISTANCE &&
            last.color == CandleColor.RED &&
            (lastTwoRed || hasUpperRejection || lastBodyRel >= 0.75)

        if (bearishTrendPut || topRejectionPut) {
            var conf = 59
            val reasons = mutableListOf<String>()
            if (trend == ChartTrend.FALLING) {
                conf += 6
                reasons += "Visible chart trend is falling across last ${recent.size} candles"
            }
            if (lastTwoRed) {
                conf += 6
                reasons += "Consecutive red confirmation candles ($sequence)"
            } else {
                reasons += "Red bearish candle detected"
            }
            if (zone == ChartZone.TOP_RESISTANCE) {
                conf += 5
                reasons += "Rejection near top resistance zone"
            } else if (zone == ChartZone.MID_RANGE) {
                conf += 4
                reasons += "Price in mid-range with room above bottom support"
            }
            if (lastBodyRel >= 0.95) {
                conf += 3
                reasons += "Strong red candle body vs recent average"
            }
            val finalConf = conf.coerceIn(MIN_SCREEN_CONFIDENCE, MAX_SCREEN_CONFIDENCE)
            val proximityWarning = CandlePatternEngine.evaluateProximityWarning(
                direction = SignalDirection.PUT,
                isNearResistance = patternContext.isNearResistance,
                isNearSupport = patternContext.isNearSupport,
            )
            return SignalResult(
                detectedPairLabel = detectedPairLabel,
                direction = SignalDirection.PUT,
                confidencePercent = finalConf,
                signalTimeMillis = nowMillis,
                enterAtMillis = enterAt,
                endsAtMillis = endsAt,
                isLiveData = false,
                lastCandleTimeSec = null,
                lastCandlePrice = null,
                reasons = reasons,
                failedReasons = if (zone == ChartZone.BOTTOM_SUPPORT) {
                    listOf("Approaching lower chart region — watch for support")
                } else {
                    emptyList()
                },
                source = AnalysisSource.SCREEN_ANALYSIS,
                detectedCandleSequence = sequence,
                chartZoneSummary = zoneSummary,
                matchedPatternName = "None matched",
                proximityWarning = proximityWarning,
            )
        }

        val failedReasons = mutableListOf<String>()
        if (trend == ChartTrend.FLAT) {
            failedReasons += "Visible candles are sideways / choppy ($sequence)"
        }
        if (last.color == CandleColor.GREEN && posFromTop <= 0.14) {
            failedReasons += "Green candle is right at top resistance zone"
        }
        if (last.color == CandleColor.RED && posFromTop >= 0.86) {
            failedReasons += "Red candle is right at bottom support zone"
        }
        if (trend == ChartTrend.RISING && last.color == CandleColor.RED) {
            failedReasons += "Pullback red candle conflicts with rising trend"
        }
        if (trend == ChartTrend.FALLING && last.color == CandleColor.GREEN) {
            failedReasons += "Bounce green candle conflicts with falling trend"
        }
        if (hasUpperRejection && last.color == CandleColor.GREEN) {
            failedReasons += "Long upper rejection wick weakens bullish follow-through"
        }
        if (hasLowerRejection && last.color == CandleColor.RED) {
            failedReasons += "Long lower rejection wick weakens bearish follow-through"
        }
        if (failedReasons.isEmpty()) {
            failedReasons += "Mixed candle structure — no clear directional edge"
        }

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
            failedReasons = failedReasons,
            source = AnalysisSource.SCREEN_ANALYSIS,
            detectedCandleSequence = sequence,
            chartZoneSummary = zoneSummary,
            matchedPatternName = "None matched",
            proximityWarning = null,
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
