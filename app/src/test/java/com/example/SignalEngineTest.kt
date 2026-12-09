package com.example

import com.example.domain.CandlePatternEngine
import com.example.domain.ChartContext
import com.example.domain.ExtractedCandleColor
import com.example.domain.PairOcrDetector
import com.example.domain.RelativeBodySize
import com.example.domain.RichChartCandle
import com.example.domain.ScreenChartAnalyzer
import com.example.domain.ScreenChartOutcome
import com.example.domain.SignalAnalyzer
import com.example.model.AnalysisSource
import com.example.model.Candle
import com.example.model.SignalDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalEngineTest {

    @Test
    fun analyze_returnsWaitUnavailable_whenCandlesInsufficient() {
        val fewCandles = (0 until 20).map { i ->
            Candle(1700000000L + i * 60L, 161.0, 161.1, 160.9, 161.05)
        }
        val result = SignalAnalyzer.analyze(
            closedCandles = fewCandles,
            screenFailureReason = "Screen capture unavailable: permission denied",
            nowMillis = 1700002000_000L,
        )
        assertEquals(SignalDirection.WAIT, result.direction)
        assertFalse(result.isLiveData)
        assertEquals("Screen capture unavailable: permission denied", result.screenFailureReason)
        assertTrue(result.failedReasons.any { it.contains("Live data unavailable") })
    }

    @Test
    fun analyze_steadyUptrend_producesCallUnder90Confidence() {
        val baseTs = 1700000000L
        val candles = (0 until 75).map { i ->
            val close = 160.0 + i * 0.03
            Candle(
                timestampSec = baseTs + i * 60L,
                open = close - 0.02,
                high = close + 0.02,
                low = close - 0.03,
                close = close,
            )
        }
        val nowMillis = (baseTs + 75 * 60L + 15L) * 1000L
        val result = SignalAnalyzer.analyze(candles, nowMillis = nowMillis)

        assertEquals(SignalDirection.CALL, result.direction)
        assertTrue(result.isLiveData)
        assertTrue(result.confidencePercent in 55..89)
        assertEquals(result.enterAtMillis + 60_000L, result.endsAtMillis)
        assertTrue(result.reasons.isNotEmpty())
    }

    @Test
    fun analyze_steadyDowntrend_producesPutUnder90Confidence() {
        val baseTs = 1700000000L
        val candles = (0 until 75).map { i ->
            val close = 162.0 - i * 0.04
            Candle(
                timestampSec = baseTs + i * 60L,
                open = close + 0.02,
                high = close + 0.03,
                low = close - 0.02,
                close = close,
            )
        }
        val nowMillis = (baseTs + 75 * 60L + 20L) * 1000L
        val result = SignalAnalyzer.analyze(candles, nowMillis = nowMillis)

        assertEquals(SignalDirection.PUT, result.direction)
        assertTrue(result.isLiveData)
        assertTrue(result.confidencePercent in 55..89)
        assertTrue(result.reasons.isNotEmpty())
    }

    @Test
    fun analyze_choppyBlockedResistance_producesWaitWithFailedReasons() {
        val baseTs = 1700000000L
        val candles = (0 until 75).map { i ->
            val basePrice = when {
                i < 55 -> 162.0 - i * 0.03
                i == 68 -> 160.80
                else -> 160.30 + (i - 55) * 0.02
            }
            val high = if (i == 68) 160.82 else basePrice + 0.04
            val low = basePrice - 0.04
            Candle(
                timestampSec = baseTs + i * 60L,
                open = basePrice - 0.01,
                high = high,
                low = low,
                close = basePrice,
            )
        }.toMutableList()

        val lastIdx = candles.lastIndex
        candles[lastIdx - 1] = candles[lastIdx - 1].copy(close = 160.79, high = 160.81, low = 160.70)
        candles[lastIdx] = candles[lastIdx].copy(close = 160.75, high = 160.78, low = 160.71)

        val result = SignalAnalyzer.analyze(candles)
        assertEquals(SignalDirection.WAIT, result.direction)
        assertTrue(result.isLiveData)
        assertTrue(result.confidencePercent < 55)
        assertTrue(result.failedReasons.isNotEmpty())
    }

    @Test
    fun screenChart_blankScreen_returnsNoChart() {
        val w = 200
        val h = 200
        val darkBg = 0xFF0D1424.toInt()
        val pixels = IntArray(w * h) { darkBg }
        val outcome = ScreenChartAnalyzer.analyzeCroppedPixels(pixels, w, h, "EUR/JPY")
        assertTrue(outcome is ScreenChartOutcome.NoChart)
        val noChart = outcome as ScreenChartOutcome.NoChart
        assertTrue(noChart.reason.contains("No chart candle pixels"))
    }

    @Test
    fun screenChart_risingGreenCandlesMidRange_producesScreenCallWithDetectedPair() {
        val w = 260
        val h = 220
        val darkBg = 0xFF0D1424.toInt()
        val green = 0xFF00E676.toInt()
        val red = 0xFFFF3D57.toInt()
        val pixels = IntArray(w * h) { darkBg }

        // Earlier higher candle so current rising candles are not at very top (mid-range)
        drawSyntheticCandle(pixels, w, h, xStart = 12, xEnd = 18, topY = 12, bottomY = 48, color = red)

        val startXs = listOf(35, 62, 89, 116, 143, 170, 197)
        val centerYs = listOf(180, 165, 148, 130, 112, 95, 78)
        for (i in startXs.indices) {
            val cy = centerYs[i]
            drawSyntheticCandle(
                pixels = pixels,
                w = w,
                h = h,
                xStart = startXs[i],
                xEnd = startXs[i] + 7,
                topY = cy - 16,
                bottomY = cy + 16,
                color = green,
            )
        }

        val outcome = ScreenChartAnalyzer.analyzeCroppedPixels(pixels, w, h, "USD/BRL (OTC)")
        assertTrue(outcome is ScreenChartOutcome.Success)
        val result = (outcome as ScreenChartOutcome.Success).signal
        assertEquals(AnalysisSource.SCREEN_ANALYSIS, result.source)
        assertEquals("USD/BRL (OTC)", result.detectedPairLabel)
        assertEquals(SignalDirection.CALL, result.direction)
        assertTrue(result.confidencePercent in 56..82)
        assertTrue(result.detectedCandleSequence?.contains("G") == true)
    }

    @Test
    fun screenChart_topRejectionRedCandles_producesScreenPut() {
        val w = 260
        val h = 220
        val darkBg = 0xFF0D1424.toInt()
        val green = 0xFF00E676.toInt()
        val red = 0xFFFF3D57.toInt()
        val pixels = IntArray(w * h) { darkBg }

        val specs = listOf(
            Triple(20, 170, green),
            Triple(50, 140, green),
            Triple(80, 105, green),
            Triple(110, 70, green),
            Triple(140, 38, green),
            Triple(170, 42, red),
            Triple(200, 52, red),
        )
        for ((x, cy, color) in specs) {
            drawSyntheticCandle(pixels, w, h, x, x + 7, cy - 15, cy + 15, color)
        }

        val outcome = ScreenChartAnalyzer.analyzeCroppedPixels(pixels, w, h, PairOcrDetector.UNKNOWN_PAIR_LABEL)
        assertTrue(outcome is ScreenChartOutcome.Success)
        val result = (outcome as ScreenChartOutcome.Success).signal
        assertEquals(AnalysisSource.SCREEN_ANALYSIS, result.source)
        assertEquals("Unknown", result.detectedPairLabel)
        assertEquals(SignalDirection.PUT, result.direction)
        assertTrue(result.confidencePercent in 56..82)
        assertTrue(result.detectedCandleSequence?.endsWith("R R") == true)
    }

    @Test
    fun pairOcr_extractsStandardAndOtcPairsAndToleratesFlagsAndSpacing() {
        assertEquals("EUR/JPY", PairOcrDetector.extractPairFromOcrText("QUOTEX\nEUR/JPY 89%"))
        assertEquals("USD/BRL (OTC)", PairOcrDetector.extractPairFromOcrText("USD/BRL (OTC)  92%"))
        assertEquals("NZD/CAD", PairOcrDetector.extractPairFromOcrText("nzd / cad 1m"))
        assertEquals("EUR/JPY", PairOcrDetector.extractPairFromOcrText("EUR | JPY 89%"))
        assertEquals("GBP/JPY (OTC)", PairOcrDetector.extractPairFromOcrText("GBP - JPY (OTC)"))
        assertEquals("USD/BRL (OTC)", PairOcrDetector.extractPairFromOcrText("USD BRL (OTC)"))
        assertEquals("EUR/JPY", PairOcrDetector.extractPairFromOcrText("EUR JPY"))
        assertEquals("EUR/JPY", PairOcrDetector.extractPairFromOcrText("🇪🇺🇯🇵 EUR/JPY 89%"))
        assertNull(PairOcrDetector.extractPairFromOcrText("UTC/GMT 12:30 DEMO BALANCE $10,000"))
        assertNull(PairOcrDetector.extractPairFromOcrText("No currency pair visible here"))
    }

    @Test
    fun pairOcr_prefersBottomLeftCandidateOverTop() {
        val topCandidates = PairOcrDetector.extractCandidateList("EUR/USD", isBottomLeft = false, isTop = true)
        val blCandidates = PairOcrDetector.extractCandidateList("EUR/JPY (OTC)", isBottomLeft = true, isTop = false)

        val topScore = topCandidates.maxOf { it.score }
        val blScore = blCandidates.maxOf { it.score }

        assertTrue("Bottom-left candidate should outscore top candidate", blScore > topScore)
    }

    @Test
    fun pattern_part22_supportHammer_callsCallWithHighConfidence() {
        val candles = listOf(
            makeRichCandle(0, ExtractedCandleColor.RED, bodyTopY = 80, bodyBottomY = 95),
            makeRichCandle(1, ExtractedCandleColor.RED, bodyTopY = 95, bodyBottomY = 100, wickBottomY = 125, isPinBarHammer = true),
            makeRichCandle(2, ExtractedCandleColor.GREEN, bodyTopY = 88, bodyBottomY = 101, wickBottomY = 105),
        )
        val context = ChartContext(
            candles = candles,
            trend = ScreenChartAnalyzer.ChartTrend.FALLING,
            zone = ScreenChartAnalyzer.ChartZone.BOTTOM_SUPPORT,
            posFromTop = 0.85,
            isNearResistance = false,
            isNearSupport = true,
            recentSwingHighY = 50,
            recentSwingLowY = 125,
            isOtc = false,
        )
        val match = CandlePatternEngine.matchPatterns(context)
        assertNotNull(match)
        assertEquals("Part-22 Support Hammer", match?.patternName)
        assertEquals(SignalDirection.CALL, match?.direction)
        assertTrue(match!!.confidence in 75..86)
        assertTrue(match.reason.contains("Part-22 setup"))
    }

    @Test
    fun pattern_part24_resistanceFFLC_callsPut() {
        val candles = listOf(
            makeRichCandle(0, ExtractedCandleColor.GREEN, bodyTopY = 30, bodyBottomY = 45),
            makeRichCandle(1, ExtractedCandleColor.RED, bodyTopY = 28, bodyBottomY = 36),
            makeRichCandle(2, ExtractedCandleColor.GREEN, bodyTopY = 25, bodyBottomY = 35),
        )
        val context = ChartContext(
            candles = candles,
            trend = ScreenChartAnalyzer.ChartTrend.RISING,
            zone = ScreenChartAnalyzer.ChartZone.TOP_RESISTANCE,
            posFromTop = 0.15,
            isNearResistance = true,
            isNearSupport = false,
            recentSwingHighY = 20,
            recentSwingLowY = 100,
            isOtc = false,
        )
        val match = CandlePatternEngine.matchPatterns(context)
        assertNotNull(match)
        assertEquals("Part-24 Resistance F-F-L-C", match?.patternName)
        assertEquals(SignalDirection.PUT, match?.direction)
        assertTrue(match!!.confidence >= 75)
    }

    @Test
    fun pattern_part25_supportFFLC_callsCall() {
        val candles = listOf(
            makeRichCandle(0, ExtractedCandleColor.RED, bodyTopY = 70, bodyBottomY = 85),
            makeRichCandle(1, ExtractedCandleColor.GREEN, bodyTopY = 75, bodyBottomY = 84),
            makeRichCandle(2, ExtractedCandleColor.RED, bodyTopY = 76, bodyBottomY = 88),
        )
        val context = ChartContext(
            candles = candles,
            trend = ScreenChartAnalyzer.ChartTrend.FALLING,
            zone = ScreenChartAnalyzer.ChartZone.BOTTOM_SUPPORT,
            posFromTop = 0.85,
            isNearResistance = false,
            isNearSupport = true,
            recentSwingHighY = 20,
            recentSwingLowY = 90,
            isOtc = false,
        )
        val match = CandlePatternEngine.matchPatterns(context)
        assertNotNull(match)
        assertEquals("Part-25 Support F-F-L-C", match?.patternName)
        assertEquals(SignalDirection.CALL, match?.direction)
    }

    @Test
    fun pattern_part26_fractalFourthCandle_projectsDirection() {
        val candles = listOf(
            makeRichCandle(0, ExtractedCandleColor.GREEN, bodyTopY = 50, bodyBottomY = 60, wickTopY = 45),
            makeRichCandle(1, ExtractedCandleColor.GREEN, bodyTopY = 40, bodyBottomY = 55, wickTopY = 30),
            makeRichCandle(2, ExtractedCandleColor.RED, bodyTopY = 45, bodyBottomY = 58, wickTopY = 42),
            makeRichCandle(3, ExtractedCandleColor.RED, bodyTopY = 58, bodyBottomY = 68),
            makeRichCandle(4, ExtractedCandleColor.RED, bodyTopY = 68, bodyBottomY = 78),
            makeRichCandle(5, ExtractedCandleColor.GREEN, bodyTopY = 65, bodyBottomY = 75),
        )
        val context = ChartContext(
            candles = candles,
            trend = ScreenChartAnalyzer.ChartTrend.FLAT,
            zone = ScreenChartAnalyzer.ChartZone.MID_RANGE,
            posFromTop = 0.50,
            isNearResistance = false,
            isNearSupport = false,
            recentSwingHighY = 30,
            recentSwingLowY = 90,
            isOtc = false,
        )
        val match = CandlePatternEngine.matchPatterns(context)
        assertNotNull(match)
        assertEquals("Part-26 Fractal 4th Candle", match?.patternName)
        assertEquals(SignalDirection.CALL, match?.direction)
    }

    @Test
    fun pattern_part27_marubozuAfterBigWick_projectsBreakoutDirection() {
        val candles = listOf(
            makeRichCandle(0, ExtractedCandleColor.GREEN, bodyTopY = 50, bodyBottomY = 60),
            makeRichCandle(1, ExtractedCandleColor.GREEN, bodyTopY = 45, bodyBottomY = 52, wickTopY = 30),
            makeRichCandle(2, ExtractedCandleColor.GREEN, bodyTopY = 25, bodyBottomY = 45, isMarubozu = true, relativeBodySize = RelativeBodySize.BIG),
        )
        val context = ChartContext(
            candles = candles,
            trend = ScreenChartAnalyzer.ChartTrend.RISING,
            zone = ScreenChartAnalyzer.ChartZone.MID_RANGE,
            posFromTop = 0.40,
            isNearResistance = false,
            isNearSupport = false,
            recentSwingHighY = 20,
            recentSwingLowY = 80,
            isOtc = false,
        )
        val match = CandlePatternEngine.matchPatterns(context)
        assertNotNull(match)
        assertEquals("Part-27 Marubozu After Big Wick", match?.patternName)
        assertEquals(SignalDirection.CALL, match?.direction)
    }

    @Test
    fun pattern_jilani19_greenRedGreen_callsCall() {
        val candles = listOf(
            makeRichCandle(0, ExtractedCandleColor.GREEN, bodyTopY = 40, bodyBottomY = 55),
            makeRichCandle(1, ExtractedCandleColor.RED, bodyTopY = 45, bodyBottomY = 58, wickBottomY = 60),
            makeRichCandle(2, ExtractedCandleColor.GREEN, bodyTopY = 38, bodyBottomY = 52, wickBottomY = 55),
        )
        val context = ChartContext(
            candles = candles,
            trend = ScreenChartAnalyzer.ChartTrend.RISING,
            zone = ScreenChartAnalyzer.ChartZone.MID_RANGE,
            posFromTop = 0.40,
            isNearResistance = false,
            isNearSupport = false,
            recentSwingHighY = 20,
            recentSwingLowY = 80,
            isOtc = false,
        )
        val match = CandlePatternEngine.matchPatterns(context)
        assertNotNull(match)
        assertEquals("Jilani #19 Green-Red-Green Buy", match?.patternName)
        assertEquals(SignalDirection.CALL, match?.direction)
    }

    @Test
    fun pattern_jilani20_redGreenRed_callsPut() {
        val candles = listOf(
            makeRichCandle(0, ExtractedCandleColor.RED, bodyTopY = 40, bodyBottomY = 55),
            makeRichCandle(1, ExtractedCandleColor.GREEN, bodyTopY = 36, bodyBottomY = 48, wickTopY = 34),
            makeRichCandle(2, ExtractedCandleColor.RED, bodyTopY = 42, bodyBottomY = 58, wickTopY = 38),
        )
        val context = ChartContext(
            candles = candles,
            trend = ScreenChartAnalyzer.ChartTrend.FALLING,
            zone = ScreenChartAnalyzer.ChartZone.MID_RANGE,
            posFromTop = 0.50,
            isNearResistance = false,
            isNearSupport = false,
            recentSwingHighY = 20,
            recentSwingLowY = 80,
            isOtc = false,
        )
        val match = CandlePatternEngine.matchPatterns(context)
        assertNotNull(match)
        assertEquals("Jilani #20 Red-Green-Red Sell", match?.patternName)
        assertEquals(SignalDirection.PUT, match?.direction)
    }

    @Test
    fun pattern_jilaniBullishSequence_GRRG_callsCall() {
        val candles = listOf(
            makeRichCandle(0, ExtractedCandleColor.GREEN, bodyTopY = 50, bodyBottomY = 65),
            makeRichCandle(1, ExtractedCandleColor.RED, bodyTopY = 55, bodyBottomY = 70),
            makeRichCandle(2, ExtractedCandleColor.RED, bodyTopY = 65, bodyBottomY = 78),
            makeRichCandle(3, ExtractedCandleColor.GREEN, bodyTopY = 58, bodyBottomY = 72),
        )
        val context = ChartContext(
            candles = candles,
            trend = ScreenChartAnalyzer.ChartTrend.FLAT,
            zone = ScreenChartAnalyzer.ChartZone.MID_RANGE,
            posFromTop = 0.50,
            isNearResistance = false,
            isNearSupport = false,
            recentSwingHighY = 30,
            recentSwingLowY = 90,
            isOtc = false,
        )
        val match = CandlePatternEngine.matchPatterns(context)
        assertNotNull(match)
        assertEquals("Jilani Bullish Sequence GRRG", match?.patternName)
        assertEquals(SignalDirection.CALL, match?.direction)
    }

    @Test
    fun pattern_baba3GreenThenRed_callsPut() {
        val candles = listOf(
            makeRichCandle(0, ExtractedCandleColor.GREEN, bodyTopY = 70, bodyBottomY = 85),
            makeRichCandle(1, ExtractedCandleColor.GREEN, bodyTopY = 55, bodyBottomY = 70),
            makeRichCandle(2, ExtractedCandleColor.GREEN, bodyTopY = 40, bodyBottomY = 55),
            makeRichCandle(3, ExtractedCandleColor.RED, bodyTopY = 42, bodyBottomY = 50),
        )
        val context = ChartContext(
            candles = candles,
            trend = ScreenChartAnalyzer.ChartTrend.RISING,
            zone = ScreenChartAnalyzer.ChartZone.MID_RANGE,
            posFromTop = 0.35,
            isNearResistance = false,
            isNearSupport = false,
            recentSwingHighY = 20,
            recentSwingLowY = 100,
            isOtc = false,
        )
        val match = CandlePatternEngine.matchPatterns(context)
        assertNotNull(match)
        assertEquals("Baba 3 Green Then Red", match?.patternName)
        assertEquals(SignalDirection.PUT, match?.direction)
    }

    @Test
    fun pattern_trHamimSetup20_callsCall() {
        val candles = listOf(
            makeRichCandle(0, ExtractedCandleColor.GREEN, bodyTopY = 65, bodyBottomY = 75),
            makeRichCandle(1, ExtractedCandleColor.GREEN, bodyTopY = 55, bodyBottomY = 65),
            makeRichCandle(2, ExtractedCandleColor.GREEN, bodyTopY = 45, bodyBottomY = 55),
            makeRichCandle(3, ExtractedCandleColor.RED, bodyTopY = 45, bodyBottomY = 74),
        )
        val context = ChartContext(
            candles = candles,
            trend = ScreenChartAnalyzer.ChartTrend.RISING,
            zone = ScreenChartAnalyzer.ChartZone.MID_RANGE,
            posFromTop = 0.40,
            isNearResistance = false,
            isNearSupport = false,
            recentSwingHighY = 20,
            recentSwingLowY = 100,
            isOtc = false,
        )
        val match = CandlePatternEngine.matchPatterns(context)
        assertNotNull(match)
        assertEquals("TR Hamim Setup-20", match?.patternName)
        assertEquals(SignalDirection.CALL, match?.direction)
    }

    @Test
    fun pattern_nafisa70_greenHammer_callsCall() {
        val candles = listOf(
            makeRichCandle(0, ExtractedCandleColor.GREEN, bodyTopY = 50, bodyBottomY = 65),
            makeRichCandle(1, ExtractedCandleColor.GREEN, bodyTopY = 40, bodyBottomY = 46, wickBottomY = 65, isPinBarHammer = true),
        )
        val context = ChartContext(
            candles = candles,
            trend = ScreenChartAnalyzer.ChartTrend.RISING,
            zone = ScreenChartAnalyzer.ChartZone.MID_RANGE,
            posFromTop = 0.35,
            isNearResistance = false,
            isNearSupport = false,
            recentSwingHighY = 20,
            recentSwingLowY = 90,
            isOtc = false,
        )
        val match = CandlePatternEngine.matchPatterns(context)
        assertNotNull(match)
        assertEquals("Nafisa Stage 70 Green Hammer", match?.patternName)
        assertEquals(SignalDirection.CALL, match?.direction)
    }

    @Test
    fun pattern_nafisa79_resistanceBreak_callsCall() {
        val candles = listOf(
            makeRichCandle(0, ExtractedCandleColor.RED, bodyTopY = 50, bodyBottomY = 65),
            makeRichCandle(1, ExtractedCandleColor.GREEN, bodyTopY = 18, bodyBottomY = 45, isMarubozu = true, relativeBodySize = RelativeBodySize.BIG),
        )
        val context = ChartContext(
            candles = candles,
            trend = ScreenChartAnalyzer.ChartTrend.RISING,
            zone = ScreenChartAnalyzer.ChartZone.TOP_RESISTANCE,
            posFromTop = 0.18,
            isNearResistance = true,
            isNearSupport = false,
            recentSwingHighY = 20,
            recentSwingLowY = 80,
            isOtc = false,
        )
        val match = CandlePatternEngine.matchPatterns(context)
        assertNotNull(match)
        assertEquals("Nafisa Stage 79 Resistance Break", match?.patternName)
        assertEquals(SignalDirection.CALL, match?.direction)
    }

    @Test
    fun pattern_nafisa81_tweezerTop_callsPut() {
        val candles = listOf(
            makeRichCandle(0, ExtractedCandleColor.GREEN, bodyTopY = 25, bodyBottomY = 45, wickTopY = 20),
            makeRichCandle(1, ExtractedCandleColor.RED, bodyTopY = 26, bodyBottomY = 46, wickTopY = 20),
        )
        val context = ChartContext(
            candles = candles,
            trend = ScreenChartAnalyzer.ChartTrend.FLAT,
            zone = ScreenChartAnalyzer.ChartZone.TOP_RESISTANCE,
            posFromTop = 0.15,
            isNearResistance = true,
            isNearSupport = false,
            recentSwingHighY = 20,
            recentSwingLowY = 90,
            isOtc = false,
        )
        val match = CandlePatternEngine.matchPatterns(context)
        assertNotNull(match)
        assertEquals("Nafisa Stage 81 Tweezer Top", match?.patternName)
        assertEquals(SignalDirection.PUT, match?.direction)
    }

    @Test
    fun pattern_noneMatched_fallbackProducesNoneMatched() {
        val candles = listOf(
            makeRichCandle(0, ExtractedCandleColor.GREEN, bodyTopY = 40, bodyBottomY = 55),
            makeRichCandle(1, ExtractedCandleColor.RED, bodyTopY = 50, bodyBottomY = 60),
        )
        val context = ChartContext(
            candles = candles,
            trend = ScreenChartAnalyzer.ChartTrend.FLAT,
            zone = ScreenChartAnalyzer.ChartZone.MID_RANGE,
            posFromTop = 0.50,
            isNearResistance = false,
            isNearSupport = false,
            recentSwingHighY = 20,
            recentSwingLowY = 90,
            isOtc = false,
        )
        val match = CandlePatternEngine.matchPatterns(context)
        assertNull(match)
    }

    @Test
    fun proximityWarning_warnsOnCallNearResistanceAndPutNearSupport() {
        val warningCall = CandlePatternEngine.evaluateProximityWarning(
            direction = SignalDirection.CALL,
            isNearResistance = true,
            isNearSupport = false,
        )
        assertEquals("Near resistance - pullback may come", warningCall)

        val warningPut = CandlePatternEngine.evaluateProximityWarning(
            direction = SignalDirection.PUT,
            isNearResistance = false,
            isNearSupport = true,
        )
        assertEquals("Near support - pullback may come", warningPut)

        val safeCall = CandlePatternEngine.evaluateProximityWarning(
            direction = SignalDirection.CALL,
            isNearResistance = false,
            isNearSupport = true,
        )
        assertNull(safeCall)
    }

    @Test
    fun conflictHandling_callUnderImmediateResistanceFlipsToWait() {
        val candles = listOf(
            makeRichCandle(0, ExtractedCandleColor.GREEN, bodyTopY = 15, bodyBottomY = 25),
            makeRichCandle(1, ExtractedCandleColor.GREEN, bodyTopY = 8, bodyBottomY = 14, wickBottomY = 25, isPinBarHammer = true),
        )
        val context = ChartContext(
            candles = candles,
            trend = ScreenChartAnalyzer.ChartTrend.RISING,
            zone = ScreenChartAnalyzer.ChartZone.TOP_RESISTANCE,
            posFromTop = 0.05,
            isNearResistance = true,
            isNearSupport = false,
            recentSwingHighY = 5,
            recentSwingLowY = 90,
            isOtc = false,
        )
        val match = CandlePatternEngine.matchPatterns(context)
        assertNotNull(match)
        assertEquals(SignalDirection.WAIT, match?.direction)
        assertTrue(match!!.confidence <= 52)
        assertNotNull(match.conflictReason)
    }

    private fun makeRichCandle(
        idx: Int,
        color: ExtractedCandleColor,
        bodyTopY: Int,
        bodyBottomY: Int,
        wickTopY: Int = bodyTopY,
        wickBottomY: Int = bodyBottomY,
        hasGapUp: Boolean = false,
        hasGapDown: Boolean = false,
        isMarubozu: Boolean = false,
        isDoji: Boolean = false,
        isPinBarHammer: Boolean = false,
        isShootingStar: Boolean = false,
        isSpinningTop: Boolean = false,
        isEngulfing: Boolean = false,
        relativeBodySize: RelativeBodySize = RelativeBodySize.NORMAL,
    ): RichChartCandle {
        val bHeight = (bodyBottomY - bodyTopY + 1).coerceAtLeast(1)
        val tHeight = (wickBottomY - wickTopY + 1).coerceAtLeast(1)
        return RichChartCandle(
            index = idx,
            centerX = idx * 20 + 10,
            color = color,
            wickTopY = wickTopY,
            wickBottomY = wickBottomY,
            bodyTopY = bodyTopY,
            bodyBottomY = bodyBottomY,
            bodyHeight = bHeight,
            totalHeight = tHeight,
            upperWick = (bodyTopY - wickTopY).coerceAtLeast(0),
            lowerWick = (wickBottomY - bodyBottomY).coerceAtLeast(0),
            relativeBodySize = relativeBodySize,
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

    private fun drawSyntheticCandle(
        pixels: IntArray,
        w: Int,
        h: Int,
        xStart: Int,
        xEnd: Int,
        topY: Int,
        bottomY: Int,
        color: Int,
    ) {
        for (y in topY.coerceIn(0, h - 1)..bottomY.coerceIn(0, h - 1)) {
            for (x in xStart.coerceIn(0, w - 1)..xEnd.coerceIn(0, w - 1)) {
                pixels[y * w + x] = color
            }
        }
    }
}
