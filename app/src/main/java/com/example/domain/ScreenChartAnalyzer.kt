package com.example.domain

import android.graphics.Bitmap
import com.example.model.AnalysisSource
import com.example.model.SignalDirection
import com.example.model.SignalResult
import com.example.model.TradingPair
import kotlin.math.max
import kotlin.math.min

object ScreenChartAnalyzer {

    private const val MIN_CLUSTERS = 4
    private const val MIN_TOTAL_CANDLE_PIXELS = 120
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
        pair: TradingPair,
        nowMillis: Long = System.currentTimeMillis(),
    ): SignalResult? {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 80 || h < 80) return null

        // Crop to middle 65% of height (16%..81%) and exclude right-side price axis labels
        val leftX = (w * 0.02f).toInt().coerceIn(0, w - 1)
        val rightX = (w * 0.94f).toInt().coerceIn(leftX + 1, w)
        val topY = (h * 0.16f).toInt().coerceIn(0, h - 1)
        val bottomY = (h * 0.81f).toInt().coerceIn(topY + 1, h)

        val cropW = rightX - leftX
        val cropH = bottomY - topY
        if (cropW < 40 || cropH < 40) return null

        val pixels = IntArray(cropW * cropH)
        bitmap.getPixels(pixels, 0, cropW, leftX, topY, cropW, cropH)
        return analyzeCroppedPixels(pixels, cropW, cropH, pair, nowMillis)
    }

    fun analyzeCroppedPixels(
        pixels: IntArray,
        cropW: Int,
        cropH: Int,
        pair: TradingPair,
        nowMillis: Long = System.currentTimeMillis(),
    ): SignalResult? {
        if (pixels.size < cropW * cropH || cropW < 20 || cropH < 20) return null

        val greenCounts = IntArray(cropW)
        val redCounts = IntArray(cropW)
        var totalCandlePixels = 0

        // Pass 1: count green/teal and red candle pixels per column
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

        if (totalCandlePixels < MIN_TOTAL_CANDLE_PIXELS) return null

        val minPixelsPerCol = max(2, (cropH * 0.008f).toInt())
        val colColors = arrayOfNulls<CandleColor>(cropW)
        for (x in 0 until cropW) {
            val g = greenCounts[x]
            val r = redCounts[x]
            colColors[x] = when {
                g >= minPixelsPerCol && g > r * 1.3 -> CandleColor.GREEN
                r >= minPixelsPerCol && r > g * 1.3 -> CandleColor.RED
                else -> null
            }
        }

        // Pass 2: cluster adjacent active columns of the same color (allowing 1px AA gap)
        val maxCandleWidth = max(12, (cropW * 0.09f).toInt())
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

        if (clusters.size < MIN_CLUSTERS) return null

        val recent = clusters.takeLast(10)
        val sequence = recent.joinToString(" ") { it.color.shortCode }
        val trend = computeTrend(recent)
        val zoneInfo = computeZone(clusters, recent.last())

        return buildScreenSignal(
            pair = pair,
            recent = recent,
            sequence = sequence,
            trend = trend,
            zone = zoneInfo.first,
            posFromTop = zoneInfo.second,
            nowMillis = nowMillis,
        )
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

        if (totalMatching < 10 || wickBottom <= wickTop || (wickBottom - wickTop + 1) < 4) {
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
        if (recent.size < 4) return ChartTrend.FLAT
        val mid = recent.size / 2
        val firstHalfAvgY = recent.take(mid).map { it.bodyCenterY }.average()
        val secondHalfAvgY = recent.drop(mid).map { it.bodyCenterY }.average()

        val spanY = (recent.maxOf { it.wickBottomY } - recent.minOf { it.wickTopY })
            .coerceAtLeast(16)
            .toDouble()
        val riseOnScreen = firstHalfAvgY - secondHalfAvgY // smaller Y = higher price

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
        val range = (maxY - minY).coerceAtLeast(12.0)
        val posFromTop = ((last.bodyCenterY - minY) / range).coerceIn(0.0, 1.0)
        val zone = when {
            posFromTop <= 0.24 -> ChartZone.TOP_RESISTANCE
            posFromTop >= 0.76 -> ChartZone.BOTTOM_SUPPORT
            else -> ChartZone.MID_RANGE
        }
        return zone to posFromTop
    }

    private fun buildScreenSignal(
        pair: TradingPair,
        recent: List<DetectedCandle>,
        sequence: String,
        trend: ChartTrend,
        zone: ChartZone,
        posFromTop: Double,
        nowMillis: Long,
    ): SignalResult {
        val enterAt = SignalAnalyzer.nextMinuteOpenMillis(nowMillis)
        val endsAt = enterAt + 60_000L

        val last = recent.last()
        val prev = recent[recent.lastIndex - 1]
        val avgBody = recent.map { it.bodyHeight }.average().coerceAtLeast(1.0)
        val lastBodyRel = last.bodyHeight / avgBody
        val hasUpperRejection = last.upperWick > last.bodyHeight * 0.75
        val hasLowerRejection = last.lowerWick > last.bodyHeight * 0.75
        val lastTwoGreen = last.color == CandleColor.GREEN && prev.color == CandleColor.GREEN
        val lastTwoRed = last.color == CandleColor.RED && prev.color == CandleColor.RED

        val zoneSummary = "${trend.label} • ${zone.label}"

        // 1) Bullish continuation or support bounce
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
            return SignalResult(
                pair = pair,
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
            )
        }

        // 2) Bearish continuation or top resistance rejection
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
            return SignalResult(
                pair = pair,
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
            )
        }

        // 3) Mixed / unclear / blocked by zone -> WAIT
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
            pair = pair,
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
        )
    }

    /**
     * Pure Kotlin RGB -> HSV candle pixel classifier (zero per-pixel allocations).
     * Green/Teal: Hue 95..185 deg, Sat >= 0.30, Val >= 0.25.
     * Red/Coral: Hue <= 22 or >= 335 deg, Sat >= 0.32, Val >= 0.25.
     */
    fun classifyCandlePixel(argb: Int): CandleColor? {
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f

        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val delta = maxC - minC

        if (maxC < 0.25f || delta <= 0.001f) return null
        val sat = delta / maxC
        if (sat < 0.30f) return null

        var hue = when (maxC) {
            r -> 60f * (((g - b) / delta) % 6f)
            g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }
        if (hue < 0f) hue += 360f

        return when {
            hue in 95f..185f && sat >= 0.30f -> CandleColor.GREEN
            (hue <= 22f || hue >= 335f) && sat >= 0.32f -> CandleColor.RED
            else -> null
        }
    }
}
