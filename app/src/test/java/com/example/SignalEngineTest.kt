package com.example

import com.example.domain.PairOcrDetector
import com.example.domain.ScreenChartAnalyzer
import com.example.domain.ScreenChartOutcome
import com.example.domain.SignalAnalyzer
import com.example.model.AnalysisSource
import com.example.model.Candle
import com.example.model.SignalDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
