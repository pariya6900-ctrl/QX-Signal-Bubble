package com.example.domain

import android.graphics.Bitmap
import com.example.data.SignalHistoryMath
import com.example.model.AnalysisSource
import com.example.model.CandleTimeframe
import com.example.model.CheckId
import com.example.model.CheckVote
import com.example.model.SignalCheckResult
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
    private const val CLOSED_ANALYSIS_WINDOW = 45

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
        indicatorSnapshot: LiveIndicatorSnapshot? = null,
        timeframe: CandleTimeframe = CandleTimeframe.DEFAULT,
    ): ScreenChartOutcome {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 80 || h < 80) {
            return ScreenChartOutcome.Success(
                unclearChartSignal(
                    detectedPairLabel = detectedPairLabel,
                    nowMillis = nowMillis,
                ),
            )
        }

        // Generous chart crop: middle 68% of height (14%..82%) and 1%..95% width
        val leftX = (w * 0.01f).toInt().coerceIn(0, w - 1)
        val rightX = (w * 0.95f).toInt().coerceIn(leftX + 1, w)
        val topY = (h * 0.14f).toInt().coerceIn(0, h - 1)
        val bottomY = (h * 0.82f).toInt().coerceIn(topY + 1, h)

        val cropW = rightX - leftX
        val cropH = bottomY - topY
        if (cropW < 40 || cropH < 40) {
            return ScreenChartOutcome.Success(
                unclearChartSignal(
                    detectedPairLabel = detectedPairLabel,
                    nowMillis = nowMillis,
                ),
            )
        }

        val pixels = IntArray(cropW * cropH)
        bitmap.getPixels(pixels, 0, cropW, leftX, topY, cropW, cropH)
        return analyzeCroppedPixels(
            pixels = pixels,
            cropW = cropW,
            cropH = cropH,
            detectedPairLabel = detectedPairLabel,
            hasRoundNumberLevel = hasRoundNumberLevel,
            nowMillis = nowMillis,
            indicatorSnapshot = indicatorSnapshot,
            timeframe = timeframe,
        )
    }

    /**
     * Read-only extraction of the rightmost live candle on screen (kept for display/telemetry only;
     * v1.9 ALWAYS ignores the live unclosed candle when producing signals).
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

        val clusters = extractCandleClusters(pixels, cropW, cropH).first
        val candle = clusters.lastOrNull() ?: return null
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
        @Suppress("UNUSED_PARAMETER") assumeLastCandleForming: Boolean = true,
        indicatorSnapshot: LiveIndicatorSnapshot? = null,
        timeframe: CandleTimeframe = CandleTimeframe.DEFAULT,
    ): ScreenChartOutcome {
        if (pixels.size < cropW * cropH || cropW < 20 || cropH < 20) {
            return ScreenChartOutcome.Success(
                unclearChartSignal(
                    detectedPairLabel = detectedPairLabel,
                    nowMillis = nowMillis,
                ),
            )
        }

        val greenCounts = IntArray(cropW)
        val redCounts = IntArray(cropW)
        var totalCandlePixels = 0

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

        val (clusters, oversizedBlobCount) = extractCandleClusters(pixels, cropW, cropH, greenCounts, redCounts)

        if (clusters.size < MIN_CLUSTERS) {
            // Excessive oversized blobs with few readable candles means blurry/unclear chart region
            if (oversizedBlobCount >= 2 && totalCandlePixels >= MIN_TOTAL_CANDLE_PIXELS * 3) {
                return ScreenChartOutcome.Success(
                    unclearChartSignal(
                        detectedPairLabel = detectedPairLabel,
                        nowMillis = nowMillis,
                    ),
                )
            }
            return ScreenChartOutcome.NoChart(
                "Too few candle columns (${clusters.size} candles detected, need $MIN_CLUSTERS+)",
            )
        }

        // Check basic clarity: very low average pixels per candle indicates noisy/blurry image
        val avgPxPerCluster = totalCandlePixels.toDouble() / clusters.size.toDouble()
        val isOverlyMergedNoise = oversizedBlobCount > clusters.size / 2 && clusters.size < 12
        if (avgPxPerCluster < 5.0 || isOverlyMergedNoise) {
            return ScreenChartOutcome.Success(
                unclearChartSignal(
                    detectedPairLabel = detectedPairLabel,
                    nowMillis = nowMillis,
                ),
            )
        }

        // v1.9 CRITICAL: ALWAYS ignore the rightmost live, unclosed (still-forming) candle!
        val closedAll = if (clusters.isNotEmpty()) clusters.dropLast(1) else emptyList()
        val closedCount = closedAll.size
        val displaySeq = closedAll.takeLast(12).joinToString(" ") { it.color.shortCode }

        // Gate: require at least 20 closed candles visible
        if (closedCount < SignalRuleGate.MIN_CLOSED_CANDLES) {
            val countBn = SignalRuleGate.toBengaliDigits(closedCount)
            val checks = SignalRuleGate.defaultUnavailableChecks(
                trendReasonBn = "২০টির কম ক্যান্ডেল ($countBn টি)",
                srReasonBn = "২০টির কম ক্যান্ডেল ($countBn টি)",
                patternReasonBn = "২০টির কম ক্যান্ডেল ($countBn টি)",
                indicatorReasonBn = SignalRuleGate.MSG_INDICATOR_UNAVAILABLE_BN,
            )
            val gate = SignalRuleGate.evaluate(
                visibleClosedCandles = closedCount,
                isChartClear = true,
                nearResistance = false,
                nearSupport = false,
                checks = checks,
                proposedDirection = SignalDirection.WAIT,
                proposedConfidence = 0,
            )
            val enterAt = SignalAnalyzer.nextMinuteOpenMillis(nowMillis)
            val endsAt = enterAt + 60_000L
            return ScreenChartOutcome.Success(
                SignalResult(
                    detectedPairLabel = detectedPairLabel,
                    direction = SignalDirection.WAIT,
                    confidencePercent = 0,
                    signalTimeMillis = nowMillis,
                    enterAtMillis = enterAt,
                    endsAtMillis = endsAt,
                    isLiveData = false,
                    lastCandleTimeSec = null,
                    lastCandlePrice = null,
                    reasons = emptyList(),
                    failedReasons = listOfNotNull(gate.blockedReasonBn),
                    source = AnalysisSource.SCREEN_ANALYSIS,
                    detectedCandleSequence = displaySeq.ifEmpty { null },
                    chartZoneSummary = "Closed candles: $closedCount (need 20+)",
                    matchedPatternName = "None matched",
                    proximityWarning = null,
                    shortReason = gate.shortReason,
                    checkReasonsBn = gate.checkReasonsBn,
                    checkResults = gate.orderedChecks,
                    visibleClosedCandleCount = closedCount,
                    isChartClear = true,
                    gateSummaryBn = gate.summaryBn,
                ),
            )
        }

        // Analyze strictly closed candles (up to last 45 closed candles)
        val closedWindow = closedAll.takeLast(CLOSED_ANALYSIS_WINDOW)
        val trend = computeTrend(closedWindow)
        val (zone, posFromTop) = computeZone(closedWindow, closedWindow.last())
        val nearResistance = posFromTop <= 0.22
        val nearSupport = posFromTop >= 0.78

        val isOtc = detectedPairLabel.contains("OTC", ignoreCase = true)
        val richClosed = CandlePatternEngine.buildRichCandles(closedWindow)
        val patternContext = CandlePatternEngine.buildContext(
            candles = richClosed,
            trend = trend,
            zone = zone,
            posFromTop = posFromTop,
            isOtc = isOtc,
            hasRoundNumberLevel = hasRoundNumberLevel,
            isLastCandleForming = false,
            formingCandle = null,
        )
        val patternMatch = CandlePatternEngine.matchPatterns(patternContext)

        val usableOcrSnapshot = usableIndicatorSnapshot(indicatorSnapshot, detectedPairLabel)
        val localSnapshot = buildLocalCandleIndicatorSnapshot(
            closedAll = closedAll,
            detectedPairLabel = detectedPairLabel,
            timeframe = timeframe,
        )
        val ocrHasFull = usableOcrSnapshot != null &&
            usableOcrSnapshot.ema9 != null &&
            usableOcrSnapshot.ema21 != null &&
            usableOcrSnapshot.rsi14 != null
        val effectiveSnapshot = if (ocrHasFull) {
            usableOcrSnapshot.copy(
                macd = usableOcrSnapshot.macd ?: localSnapshot?.macd,
            )
        } else {
            localSnapshot ?: usableOcrSnapshot
        }
        val indicatorsFromExtractedCandles = !ocrHasFull && localSnapshot != null

        val ohlcBars = TrendAndSrMetrics.extractRelativeOhlcSeries(closedAll)
        val adxState = when {
            closedCount < TrendAndSrMetrics.ADX_MIN_BARS -> AdxState.InsufficientCandles(closedCount)
            ohlcBars.isEmpty() -> AdxState.Unavailable()
            else -> TrendAndSrMetrics.computeAdx14(ohlcBars)
        }
        val srDistanceInfo = TrendAndSrMetrics.computeSrDistance(ohlcBars)

        val signal = buildStrictClosedSignal(
            detectedPairLabel = detectedPairLabel,
            closedWindow = closedWindow,
            richClosed = richClosed,
            totalClosedCount = closedCount,
            sequence = displaySeq,
            trend = trend,
            zone = zone,
            posFromTop = posFromTop,
            nearResistance = nearResistance,
            nearSupport = nearSupport,
            patternMatch = patternMatch,
            indicatorSnapshot = effectiveSnapshot,
            indicatorsFromExtractedCandles = indicatorsFromExtractedCandles,
            adxState = adxState,
            srDistanceInfo = srDistanceInfo,
            nowMillis = nowMillis,
        )
        return ScreenChartOutcome.Success(signal)
    }

    /**
     * Builds an honest relative close-price series from extracted closed-candle pixels.
     * In screen coordinates smaller Y = higher price, so green closes at bodyTopY and red at bodyBottomY.
     * Values are strictly positive relative heights (never invented quote prices) so EMA crossover,
     * RSI(14), and MACD(12,26,9) histogram sign remain mathematically invariant.
     */
    fun extractRelativeCloseSeries(closedCandles: List<DetectedCandle>): List<Double> {
        if (closedCandles.size < SignalRuleGate.MIN_CLOSED_CANDLES) return emptyList()
        val window = closedCandles.takeLast(IndicatorEngine.MAX_CLOSES)
        val minY = window.minOf { it.wickTopY }.toDouble()
        val maxY = window.maxOf { it.wickBottomY }.toDouble()
        val range = maxY - minY
        if (!range.isFinite() || range < 3.0) return emptyList()

        val closes = window.map { candle ->
            val closeY = if (candle.color == CandleColor.GREEN) {
                candle.bodyTopY.toDouble()
            } else {
                candle.bodyBottomY.toDouble()
            }
            (maxY - closeY + 1.0).coerceAtLeast(1.0)
        }
        if (closes.any { !it.isFinite() }) return emptyList()
        val spread = closes.max() - closes.min()
        if (spread < 1.0 || closes.distinct().size < 2) return emptyList()
        return closes
    }

    fun buildLocalCandleIndicatorSnapshot(
        closedAll: List<DetectedCandle>,
        detectedPairLabel: String,
        timeframe: CandleTimeframe = CandleTimeframe.DEFAULT,
    ): LiveIndicatorSnapshot? {
        val closes = extractRelativeCloseSeries(closedAll)
        if (closes.isEmpty()) return null
        val ema9 = IndicatorEngine.computeEma(closes, IndicatorEngine.EMA_FAST_PERIOD)
        val ema21 = IndicatorEngine.computeEma(closes, IndicatorEngine.EMA_SLOW_PERIOD)
        val rsi14 = IndicatorEngine.computeRsi14(closes)
        val macd = IndicatorEngine.computeMacd(closes)
        val snapshot = LiveIndicatorSnapshot(
            timeframe = timeframe,
            pairLabel = detectedPairLabel,
            closeCount = closes.size,
            ema9 = ema9,
            ema21 = ema21,
            rsi14 = rsi14,
            macd = macd,
        )
        return snapshot.takeIf { it.hasAnyIndicator }
    }

    private fun usableIndicatorSnapshot(
        snapshot: LiveIndicatorSnapshot?,
        detectedPairLabel: String,
    ): LiveIndicatorSnapshot? {
        if (snapshot == null || !snapshot.hasAnyIndicator) return null
        val snapBase = SignalHistoryMath.basePairKey(snapshot.pairLabel)
            .takeUnless { it == SignalHistoryMath.UNKNOWN_PAIR }
        val detBase = SignalHistoryMath.basePairKey(detectedPairLabel)
            .takeUnless { it == SignalHistoryMath.UNKNOWN_PAIR }
        if (snapBase != null && detBase != null && snapBase != detBase) {
            return null
        }
        return snapshot
    }

    private fun extractCandleClusters(
        pixels: IntArray,
        cropW: Int,
        cropH: Int,
        precomputedGreen: IntArray? = null,
        precomputedRed: IntArray? = null,
    ): Pair<List<DetectedCandle>, Int> {
        val greenCounts = precomputedGreen ?: IntArray(cropW)
        val redCounts = precomputedRed ?: IntArray(cropW)
        if (precomputedGreen == null || precomputedRed == null) {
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
        }

        // Tolerant per-column threshold so zoomed-out (20+ candle) Quotex charts are detected accurately
        val minPixelsPerCol = 2
        val colColors = arrayOfNulls<CandleColor>(cropW)
        for (x in 0 until cropW) {
            val g = greenCounts[x]
            val r = redCounts[x]
            colColors[x] = when {
                g >= minPixelsPerCol && g > r * 1.15 -> CandleColor.GREEN
                r >= minPixelsPerCol && r > g * 1.15 -> CandleColor.RED
                else -> null
            }
        }

        val maxCandleWidth = max(14, (cropW * 0.08f).toInt())
        val clusters = mutableListOf<DetectedCandle>()
        var oversizedBlobCount = 0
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
                } else {
                    break
                }
            }
            x = scan

            val clusterWidth = endX - startX + 1
            if (clusterWidth > maxCandleWidth) {
                oversizedBlobCount++
                continue
            }
            if (clusterWidth < 1) continue
            // Allow 1px thin candle bodies when zoomed out to 20+ candles, requiring vertical height >= 3
            val cluster = extractClusterMetrics(pixels, cropW, cropH, startX, endX, color, minPixels = if (clusterWidth == 1) 3 else 4)
            if (cluster != null) {
                clusters += cluster
            }
        }
        return clusters to oversizedBlobCount
    }

    private fun extractClusterMetrics(
        pixels: IntArray,
        cropW: Int,
        cropH: Int,
        startX: Int,
        endX: Int,
        color: CandleColor,
        minPixels: Int = 4,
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

        if (totalMatching < minPixels || wickBottom <= wickTop || (wickBottom - wickTop + 1) < 3) {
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
            posFromTop <= 0.22 -> ChartZone.TOP_RESISTANCE
            posFromTop >= 0.78 -> ChartZone.BOTTOM_SUPPORT
            else -> ChartZone.MID_RANGE
        }
        return zone to posFromTop
    }

    private fun buildStrictClosedSignal(
        detectedPairLabel: String,
        closedWindow: List<DetectedCandle>,
        richClosed: List<RichChartCandle>,
        totalClosedCount: Int,
        sequence: String,
        trend: ChartTrend,
        zone: ChartZone,
        posFromTop: Double,
        nearResistance: Boolean,
        nearSupport: Boolean,
        patternMatch: PatternMatchResult?,
        indicatorSnapshot: LiveIndicatorSnapshot? = null,
        indicatorsFromExtractedCandles: Boolean = false,
        adxState: AdxState = AdxState.InsufficientCandles(totalClosedCount),
        srDistanceInfo: SrDistanceInfo = SrDistanceInfo(null, null, null, null, null, null),
        nowMillis: Long,
    ): SignalResult {
        val enterAt = SignalAnalyzer.nextMinuteOpenMillis(nowMillis)
        val endsAt = enterAt + 60_000L
        val baseZoneSummary = "${trend.label} • ${zone.label} (${totalClosedCount} closed)"

        val spanY = (closedWindow.maxOf { it.wickBottomY } - closedWindow.minOf { it.wickTopY })
            .coerceAtLeast(12)
            .toDouble()
        val mid = closedWindow.size / 2
        val riseRatio = (closedWindow.take(mid).map { it.bodyCenterY }.average() -
            closedWindow.drop(mid).map { it.bodyCenterY }.average()) / spanY

        // Check (a): Trend
        val trendCheck = when (trend) {
            ChartTrend.RISING -> SignalCheckResult(
                id = CheckId.TREND,
                vote = CheckVote.CALL,
                strongDisagree = riseRatio > 0.20,
                reasonBn = "আপট্রেন্ড (ঊর্ধ্বমুখী)",
            )
            ChartTrend.FALLING -> SignalCheckResult(
                id = CheckId.TREND,
                vote = CheckVote.PUT,
                strongDisagree = riseRatio < -0.20,
                reasonBn = "ডাউনট্রেন্ড (নিম্নমুখী)",
            )
            ChartTrend.FLAT -> SignalCheckResult(
                id = CheckId.TREND,
                vote = CheckVote.NEUTRAL,
                strongDisagree = false,
                reasonBn = "সাইডওয়েজ / স্পষ্ট নয়",
            )
        }

        // Evaluate local confluence first (Python 3-factor score: EMA9/21, RSI14, last closed body >60%)
        val lastClosed = richClosed.last()
        val confluence = LocalConfluenceScorer.evaluate(
            ema9 = indicatorSnapshot?.ema9,
            ema21 = indicatorSnapshot?.ema21,
            rsi14 = indicatorSnapshot?.rsi14,
            lastClosedIsGreen = lastClosed.color == ExtractedCandleColor.GREEN,
            lastClosedBodyHeightPx = lastClosed.bodyHeight,
            lastClosedTotalRangePx = lastClosed.totalHeight,
            macd = indicatorSnapshot?.macd,
            isFromExtractedCandles = indicatorsFromExtractedCandles,
            closeCount = indicatorSnapshot?.closeCount ?: totalClosedCount,
        )

        val srTarget = when (confluence.direction) {
            SignalDirection.CALL -> SrTargetDirection.UP
            SignalDirection.PUT -> SrTargetDirection.DOWN
            SignalDirection.WAIT -> SrTargetDirection.NEUTRAL
        }
        val srDistReasonBn = srDistanceInfo.reasonBnForSetup(srTarget)
        val srStrongWarnBn = srDistanceInfo.warningBnForSetup(srTarget)

        // Check (b): Support / Resistance (distance in ATR units; <=0.25 ATR forces WAIT at score 3 via SignalRuleGate)
        val baseSrCheck = when {
            nearResistance -> {
                val upperRejected = lastClosed.upperWick >= (lastClosed.bodyHeight * 0.7).toInt() ||
                    lastClosed.color == ExtractedCandleColor.RED
                SignalCheckResult(
                    id = CheckId.SUPPORT_RESISTANCE,
                    vote = if (upperRejected) CheckVote.PUT else CheckVote.NEUTRAL,
                    strongDisagree = false,
                    reasonBn = if (upperRejected) {
                        "resistance থেকে rejection — সতর্ক থাকুন"
                    } else {
                        SignalRuleGate.MSG_RESISTANCE_PULLBACK_WARN_BN
                    },
                )
            }
            nearSupport -> {
                val lowerRejected = lastClosed.lowerWick >= (lastClosed.bodyHeight * 0.7).toInt() ||
                    lastClosed.color == ExtractedCandleColor.GREEN
                SignalCheckResult(
                    id = CheckId.SUPPORT_RESISTANCE,
                    vote = if (lowerRejected) CheckVote.CALL else CheckVote.NEUTRAL,
                    strongDisagree = false,
                    reasonBn = if (lowerRejected) {
                        "support থেকে bounce — সতর্ক থাকুন"
                    } else {
                        SignalRuleGate.MSG_SUPPORT_PULLBACK_WARN_BN
                    },
                )
            }
            trend == ChartTrend.RISING && posFromTop in 0.23..0.77 -> SignalCheckResult(
                id = CheckId.SUPPORT_RESISTANCE,
                vote = CheckVote.CALL,
                strongDisagree = false,
                reasonBn = "মাঝামাঝি জোন — উপরে জায়গা আছে",
            )
            trend == ChartTrend.FALLING && posFromTop in 0.23..0.77 -> SignalCheckResult(
                id = CheckId.SUPPORT_RESISTANCE,
                vote = CheckVote.PUT,
                strongDisagree = false,
                reasonBn = "মাঝামাঝি জোন — নিচে জায়গা আছে",
            )
            else -> SignalCheckResult(
                id = CheckId.SUPPORT_RESISTANCE,
                vote = CheckVote.NEUTRAL,
                strongDisagree = false,
                reasonBn = "মাঝামাঝি জোন — পরিষ্কার S/R নেই",
            )
        }
        val srCheck = baseSrCheck.copy(
            reasonBn = if (srStrongWarnBn != null) {
                srStrongWarnBn
            } else {
                "${baseSrCheck.reasonBn} • $srDistReasonBn"
            },
        )

        val adxTag = when (adxState) {
            is AdxState.Available -> " • ADX ${TrendAndSrMetrics.formatOneDecimal(adxState.value)}"
            is AdxState.InsufficientCandles -> " • ADX <28"
            is AdxState.Unavailable -> " • ADX N/A"
        }
        val zoneSummary = "$baseZoneSummary • Python U${confluence.upScore}/D${confluence.downScore}$adxTag"

        // Check (c): Last 3 closed candles (wicks, bodies, patterns) + last closed body >60% check
        val patternCheck = buildLast3ClosedPatternCheck(
            last3 = richClosed.takeLast(3),
            patternMatch = patternMatch,
            lastCandleBodyCheck = confluence.lastCandleCheck,
        )

        // Check (d): Derived EMA9/21, RSI14, MACD(12,26,9) + ADX(14) state/value
        val baseIndicatorCheck = confluence.indicatorCheck
        val indicatorCheck = baseIndicatorCheck.copy(
            reasonBn = "${baseIndicatorCheck.reasonBn} • ${adxState.reasonBn}",
        )

        val orderedChecks = listOf(trendCheck, srCheck, patternCheck, indicatorCheck)

        // Decisive Python 3-factor score (subject to RSI >68/<32, ADX <25, and S/R <=0.25 ATR WAIT gates inside SignalRuleGate)
        val proposedDirection = confluence.direction

        val callVotes = orderedChecks.count { it.vote == CheckVote.CALL }
        val putVotes = orderedChecks.count { it.vote == CheckVote.PUT }
        val rawConfidence = when (proposedDirection) {
            SignalDirection.CALL, SignalDirection.PUT -> {
                var base = 68
                if (patternMatch != null && patternMatch.direction == proposedDirection) base += 6
                if ((proposedDirection == SignalDirection.CALL && callVotes >= 3) ||
                    (proposedDirection == SignalDirection.PUT && putVotes >= 3)
                ) {
                    base += 5
                }
                if (lastClosed.isMarubozu || lastClosed.isEngulfing) base += 3
                base.coerceIn(MIN_SCREEN_CONFIDENCE, MAX_SCREEN_CONFIDENCE)
            }
            SignalDirection.WAIT -> 0
        }

        val gate = SignalRuleGate.evaluate(
            visibleClosedCandles = totalClosedCount,
            isChartClear = true,
            nearResistance = nearResistance,
            nearSupport = nearSupport,
            checks = orderedChecks,
            proposedDirection = proposedDirection,
            proposedConfidence = rawConfidence,
            existingPullbackWarningBn = srStrongWarnBn ?: when {
                proposedDirection == SignalDirection.CALL && nearResistance ->
                    SignalRuleGate.MSG_RESISTANCE_PULLBACK_WARN_BN
                proposedDirection == SignalDirection.PUT && nearSupport ->
                    SignalRuleGate.MSG_SUPPORT_PULLBACK_WARN_BN
                else -> patternMatch?.proximityWarning
            },
            pythonUpScore = confluence.upScore,
            pythonDownScore = confluence.downScore,
            adxState = adxState,
            srDistanceInfo = srDistanceInfo,
            rsi14 = indicatorSnapshot?.rsi14,
        )

        val reasons = if (gate.direction != SignalDirection.WAIT) {
            buildList {
                val label = if (gate.direction == SignalDirection.CALL) {
                    "Python স্কোর: UP ${confluence.upScore}/3"
                } else {
                    "Python স্কোর: DOWN ${confluence.downScore}/3"
                }
                add(label)
                add(adxState.reasonBn)
                add(srDistReasonBn)
                patternMatch?.reason?.let { add(it) }
            }.take(4)
        } else {
            emptyList()
        }

        val failedReasons = if (gate.direction == SignalDirection.WAIT) {
            buildList {
                val blocked = gate.blockedReasonBn ?: SignalRuleGate.MSG_SCORE_BELOW_3_BN
                add(blocked)
                if (adxState.reasonBn.isNotBlank() && none { it.contains("ADX(14)") || it.contains(adxState.reasonBn) }) {
                    add(adxState.reasonBn)
                }
                val srAlreadyMentioned = (srDistReasonBn.isNotBlank() && any { it.contains(srDistReasonBn) }) ||
                    (srDistanceInfo.isResistanceVeryClose && proposedDirection == SignalDirection.CALL && blocked.contains("resistance খুব কাছে")) ||
                    (srDistanceInfo.isSupportVeryClose && proposedDirection == SignalDirection.PUT && blocked.contains("support খুব কাছে"))
                if (srDistReasonBn.isNotBlank() && !srAlreadyMentioned) {
                    add(srDistReasonBn)
                }
            }
        } else {
            emptyList()
        }

        return SignalResult(
            detectedPairLabel = detectedPairLabel,
            direction = gate.direction,
            confidencePercent = gate.confidencePercent,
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
            matchedPatternName = patternMatch?.patternName ?: "None matched",
            proximityWarning = gate.proximityWarningBn,
            shortReason = gate.shortReason,
            checkReasonsBn = gate.checkReasonsBn,
            checkResults = gate.orderedChecks,
            visibleClosedCandleCount = totalClosedCount,
            isChartClear = true,
            nearResistance = nearResistance,
            nearSupport = nearSupport,
            gateSummaryBn = gate.summaryBn,
            adxValue = adxState.value,
            adxReasonBn = adxState.reasonBn,
            srDistanceReasonBn = srDistReasonBn,
        )
    }

    private fun buildLast3ClosedPatternCheck(
        last3: List<RichChartCandle>,
        patternMatch: PatternMatchResult?,
        lastCandleBodyCheck: ConfluenceCheckDetail? = null,
    ): SignalCheckResult {
        if (last3.isEmpty()) {
            return SignalCheckResult(
                id = CheckId.PATTERN_3_CANDLE,
                vote = CheckVote.UNAVAILABLE,
                strongDisagree = false,
                reasonBn = "শেষ ৩টি বন্ধ ক্যান্ডেল পড়া যায়নি",
            )
        }

        val c0 = last3.last()
        val c1 = if (last3.size >= 2) last3[last3.size - 2] else null
        val seq = last3.joinToString("-") { it.color.code }

        val strongIndecision = c0.isDoji || c0.isSpinningTop
        val wickDesc = when {
            c0.isPinBarHammer -> "pin bar/hammer (নিচের লম্বা wick)"
            c0.isShootingStar -> "shooting star (উপরের লম্বা wick)"
            c0.isMarubozu -> "marubozu (শক্ত বডি)"
            c0.isEngulfing -> "engulfing"
            c0.isDoji -> "doji (ছোট বডি, অনিশ্চিত)"
            c0.isSpinningTop -> "spinning top (উভয় দিকে wick)"
            c0.lowerWick > c0.bodyHeight * 1.2 -> "নিচের rejection wick"
            c0.upperWick > c0.bodyHeight * 1.2 -> "উপরের rejection wick"
            c0.color == ExtractedCandleColor.GREEN -> "সবুজ বন্ধ ক্যান্ডেল"
            else -> "লাল বন্ধ ক্যান্ডেল"
        }

        val candleVote = when {
            patternMatch != null && patternMatch.direction == SignalDirection.CALL -> CheckVote.CALL
            patternMatch != null && patternMatch.direction == SignalDirection.PUT -> CheckVote.PUT
            strongIndecision -> CheckVote.NEUTRAL
            c0.isPinBarHammer -> CheckVote.CALL
            c0.isShootingStar -> CheckVote.PUT
            c0.isMarubozu || c0.isEngulfing ->
                if (c0.color == ExtractedCandleColor.GREEN) CheckVote.CALL else CheckVote.PUT
            lastCandleBodyCheck?.vote == ConfluenceVote.UP -> CheckVote.CALL
            lastCandleBodyCheck?.vote == ConfluenceVote.DOWN -> CheckVote.PUT
            c0.color == ExtractedCandleColor.GREEN && c1?.color == ExtractedCandleColor.GREEN -> CheckVote.CALL
            c0.color == ExtractedCandleColor.RED && c1?.color == ExtractedCandleColor.RED -> CheckVote.PUT
            else -> CheckVote.NEUTRAL
        }

        val patternTag = patternMatch?.patternName?.takeIf { it.isNotBlank() && it != "None matched" }
        val bodySuffix = lastCandleBodyCheck
            ?.takeIf { it.vote != ConfluenceVote.UNAVAILABLE }
            ?.let { " • ${it.reasonBn}" }
            .orEmpty()
        val reasonBn = if (patternTag != null) {
            "[$seq] $wickDesc ($patternTag)$bodySuffix"
        } else {
            "[$seq] $wickDesc$bodySuffix"
        }

        return SignalCheckResult(
            id = CheckId.PATTERN_3_CANDLE,
            vote = candleVote,
            strongDisagree = false,
            reasonBn = reasonBn,
        )
    }

    private fun unclearChartSignal(
        detectedPairLabel: String,
        nowMillis: Long,
    ): SignalResult {
        val enterAt = SignalAnalyzer.nextMinuteOpenMillis(nowMillis)
        val checks = SignalRuleGate.defaultUnavailableChecks(
            trendReasonBn = SignalRuleGate.MSG_UNCLEAR_CHART_BN,
            srReasonBn = "পড়া যায়নি",
            patternReasonBn = "পড়া যায়নি",
            indicatorReasonBn = SignalRuleGate.MSG_INDICATOR_UNAVAILABLE_BN,
        )
        val gate = SignalRuleGate.evaluate(
            visibleClosedCandles = null,
            isChartClear = false,
            nearResistance = false,
            nearSupport = false,
            checks = checks,
            proposedDirection = SignalDirection.WAIT,
            proposedConfidence = 0,
        )
        return SignalResult(
            detectedPairLabel = detectedPairLabel,
            direction = SignalDirection.WAIT,
            confidencePercent = 0,
            signalTimeMillis = nowMillis,
            enterAtMillis = enterAt,
            endsAtMillis = enterAt + 60_000L,
            isLiveData = false,
            lastCandleTimeSec = null,
            lastCandlePrice = null,
            reasons = emptyList(),
            failedReasons = listOf(SignalRuleGate.MSG_UNCLEAR_CHART_BN),
            source = AnalysisSource.SCREEN_ANALYSIS,
            detectedCandleSequence = null,
            chartZoneSummary = "Unclear image",
            matchedPatternName = "None matched",
            proximityWarning = null,
            shortReason = gate.shortReason,
            checkReasonsBn = gate.checkReasonsBn,
            checkResults = gate.orderedChecks,
            visibleClosedCandleCount = null,
            isChartClear = false,
            gateSummaryBn = gate.summaryBn,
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
