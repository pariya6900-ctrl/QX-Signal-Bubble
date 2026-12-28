package com.example

import com.example.domain.ConfluenceVote
import com.example.domain.LiveIndicatorSnapshot
import com.example.domain.LocalConfluenceScorer
import com.example.domain.ScreenChartAnalyzer
import com.example.domain.ScreenChartOutcome
import com.example.domain.SignalRuleGate
import com.example.model.CandleTimeframe
import com.example.model.CheckId
import com.example.model.CheckVote
import com.example.model.SignalCheckResult
import com.example.model.SignalDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalConfluenceScorerTest {

    // --- 1. EMA 9 vs EMA 21 ---

    @Test
    fun emaCheck_scoresUpDownEqualAndUnavailableHonestly() {
        val up = LocalConfluenceScorer.evaluateEma9vs21(1.0850, 1.0840)
        assertEquals(ConfluenceVote.UP, up.vote)
        assertTrue(up.reasonBn.contains(">"))
        assertTrue(up.reasonBn.contains("UP"))

        val down = LocalConfluenceScorer.evaluateEma9vs21(1.0830, 1.0842)
        assertEquals(ConfluenceVote.DOWN, down.vote)
        assertTrue(down.reasonBn.contains("<"))
        assertTrue(down.reasonBn.contains("DOWN"))

        val flat = LocalConfluenceScorer.evaluateEma9vs21(1.0840, 1.0840)
        assertEquals(ConfluenceVote.NONE, flat.vote)

        val missing = LocalConfluenceScorer.evaluateEma9vs21(null, 1.0840)
        assertEquals(ConfluenceVote.UNAVAILABLE, missing.vote)
        assertTrue(missing.reasonBn.contains("দেখা যাচ্ছে না"))

        val nonFinite = LocalConfluenceScorer.evaluateEma9vs21(Double.NaN, 1.0)
        assertEquals(ConfluenceVote.UNAVAILABLE, nonFinite.vote)
        assertTrue(nonFinite.reasonBn.contains("দেখা যাচ্ছে না"))
    }

    // --- 2. RSI 14 bands ---

    @Test
    fun rsiCheck_respectsStrict50to70UpAnd30to50DownBands() {
        assertEquals(ConfluenceVote.UP, LocalConfluenceScorer.evaluateRsi14(50.1).vote)
        assertEquals(ConfluenceVote.UP, LocalConfluenceScorer.evaluateRsi14(62.4).vote)
        assertEquals(ConfluenceVote.UP, LocalConfluenceScorer.evaluateRsi14(69.9).vote)

        assertEquals(ConfluenceVote.DOWN, LocalConfluenceScorer.evaluateRsi14(30.1).vote)
        assertEquals(ConfluenceVote.DOWN, LocalConfluenceScorer.evaluateRsi14(41.5).vote)
        assertEquals(ConfluenceVote.DOWN, LocalConfluenceScorer.evaluateRsi14(49.9).vote)

        // Exact boundaries & outside zones give NO score
        assertEquals(ConfluenceVote.NONE, LocalConfluenceScorer.evaluateRsi14(30.0).vote)
        assertEquals(ConfluenceVote.NONE, LocalConfluenceScorer.evaluateRsi14(20.0).vote)
        assertEquals(ConfluenceVote.NONE, LocalConfluenceScorer.evaluateRsi14(50.0).vote)
        assertEquals(ConfluenceVote.NONE, LocalConfluenceScorer.evaluateRsi14(70.0).vote)
        assertEquals(ConfluenceVote.NONE, LocalConfluenceScorer.evaluateRsi14(82.0).vote)

        // Unavailable marked honest Bengali
        val missing = LocalConfluenceScorer.evaluateRsi14(null)
        assertEquals(ConfluenceVote.UNAVAILABLE, missing.vote)
        assertTrue(missing.reasonBn.contains("দেখা যাচ্ছে না"))
    }

    // --- 3. Last CLOSED candle >60% body ratio ---

    @Test
    fun lastClosedCandleBodyCheck_requiresStrictlyOver60Percent() {
        val greenStrong = LocalConfluenceScorer.evaluateLastClosedCandleBody(
            isGreen = true,
            bodyHeightPx = 61,
            totalRangePx = 100,
        )
        assertEquals(ConfluenceVote.UP, greenStrong.first.vote)
        assertEquals(61, greenStrong.second)
        assertTrue(greenStrong.first.reasonBn.contains(">৬০%"))

        val redStrong = LocalConfluenceScorer.evaluateLastClosedCandleBody(
            isGreen = false,
            bodyHeightPx = 75,
            totalRangePx = 100,
        )
        assertEquals(ConfluenceVote.DOWN, redStrong.first.vote)
        assertEquals(75, redStrong.second)
        assertTrue(redStrong.first.reasonBn.contains(">৬০%"))

        // Exact 60% and below 60% give NO score
        val exact60 = LocalConfluenceScorer.evaluateLastClosedCandleBody(
            isGreen = true,
            bodyHeightPx = 60,
            totalRangePx = 100,
        )
        assertEquals(ConfluenceVote.NONE, exact60.first.vote)
        assertEquals(60, exact60.second)
        assertTrue(exact60.first.reasonBn.contains("≤৬০%"))

        val smallBody = LocalConfluenceScorer.evaluateLastClosedCandleBody(
            isGreen = false,
            bodyHeightPx = 30,
            totalRangePx = 100,
        )
        assertEquals(ConfluenceVote.NONE, smallBody.first.vote)
        assertEquals(30, smallBody.second)

        val invalid = LocalConfluenceScorer.evaluateLastClosedCandleBody(
            isGreen = true,
            bodyHeightPx = 10,
            totalRangePx = 0,
        )
        assertEquals(ConfluenceVote.UNAVAILABLE, invalid.first.vote)
        assertNull(invalid.second)
    }

    // --- 4. Score >= 3 required, else WAIT ---

    @Test
    fun confluenceScore_requiresAll3FactorsAgreeingElseWait() {
        val call3 = LocalConfluenceScorer.evaluate(
            ema9 = 1.09,
            ema21 = 1.08,
            rsi14 = 58.0,
            lastClosedIsGreen = true,
            lastClosedBodyHeightPx = 70,
            lastClosedTotalRangePx = 100,
        )
        assertEquals(SignalDirection.CALL, call3.direction)
        assertEquals(3, call3.upScore)
        assertEquals(0, call3.downScore)
        assertTrue(call3.hasFullIndicatorInputs)
        assertEquals(CheckVote.CALL, call3.indicatorCheck.vote)
        assertTrue(call3.indicatorCheck.strongDisagree)

        val put3 = LocalConfluenceScorer.evaluate(
            ema9 = 1.07,
            ema21 = 1.08,
            rsi14 = 42.0,
            lastClosedIsGreen = false,
            lastClosedBodyHeightPx = 80,
            lastClosedTotalRangePx = 100,
        )
        assertEquals(SignalDirection.PUT, put3.direction)
        assertEquals(0, put3.upScore)
        assertEquals(3, put3.downScore)
        assertEquals(CheckVote.PUT, put3.indicatorCheck.vote)
        assertTrue(put3.indicatorCheck.strongDisagree)

        // 2/3 (RSI overbought >=70 -> no score) -> WAIT
        val twoOfThree = LocalConfluenceScorer.evaluate(
            ema9 = 1.09,
            ema21 = 1.08,
            rsi14 = 74.0,
            lastClosedIsGreen = true,
            lastClosedBodyHeightPx = 75,
            lastClosedTotalRangePx = 100,
        )
        assertEquals(SignalDirection.WAIT, twoOfThree.direction)
        assertEquals(2, twoOfThree.upScore)
        assertEquals(0, twoOfThree.downScore)

        // 2/3 (weak body <=60% -> no score) -> WAIT
        val weakCandle = LocalConfluenceScorer.evaluate(
            ema9 = 1.09,
            ema21 = 1.08,
            rsi14 = 55.0,
            lastClosedIsGreen = true,
            lastClosedBodyHeightPx = 50,
            lastClosedTotalRangePx = 100,
        )
        assertEquals(SignalDirection.WAIT, weakCandle.direction)
        assertEquals(2, weakCandle.upScore)

        // Conflicting factors -> WAIT
        val conflict = LocalConfluenceScorer.evaluate(
            ema9 = 1.09,
            ema21 = 1.08,
            rsi14 = 40.0,
            lastClosedIsGreen = true,
            lastClosedBodyHeightPx = 80,
            lastClosedTotalRangePx = 100,
        )
        assertEquals(SignalDirection.WAIT, conflict.direction)
        assertEquals(2, conflict.upScore)
        assertEquals(1, conflict.downScore)
        assertEquals(CheckVote.NEUTRAL, conflict.indicatorCheck.vote)

        // Missing EMA/RSI -> UNAVAILABLE ('দেখা যাচ্ছে না'), score cannot reach 3 -> WAIT
        val missingInd = LocalConfluenceScorer.evaluate(
            ema9 = null,
            ema21 = null,
            rsi14 = null,
            lastClosedIsGreen = true,
            lastClosedBodyHeightPx = 85,
            lastClosedTotalRangePx = 100,
        )
        assertEquals(SignalDirection.WAIT, missingInd.direction)
        assertEquals(1, missingInd.upScore)
        assertFalse(missingInd.hasFullIndicatorInputs)
        assertEquals(CheckVote.UNAVAILABLE, missingInd.indicatorCheck.vote)
        assertEquals(SignalRuleGate.MSG_INDICATOR_UNAVAILABLE_BN, missingInd.indicatorCheck.reasonBn)
    }

    // --- 5. Full ScreenChartAnalyzer integration with real IndicatorEngine snapshot ---

    @Test
    fun screenChart_withMatchingBullishIndicators_returnsCallWithRealValuesInBengali() {
        val pixels = buildRisingMidRangeChartPixels(closedCount = 22)
        val snap = LiveIndicatorSnapshot(
            timeframe = CandleTimeframe.M1,
            pairLabel = "EUR/USD (OTC)",
            closeCount = 25,
            ema9 = 1.0852,
            ema21 = 1.0841,
            rsi14 = 58.6,
        )

        val outcome = ScreenChartAnalyzer.analyzeCroppedPixels(
            pixels = pixels.pixels,
            cropW = pixels.w,
            cropH = pixels.h,
            detectedPairLabel = "EUR/USD (OTC)",
            indicatorSnapshot = snap,
        )
        assertTrue(outcome is ScreenChartOutcome.Success)
        val signal = (outcome as ScreenChartOutcome.Success).signal
        assertEquals(SignalDirection.CALL, signal.direction)
        assertEquals(22, signal.visibleClosedCandleCount)
        assertEquals(4, signal.checkReasonsBn.size)
        assertTrue(signal.checkReasonsBn[2].contains(">৬০%"))
        assertTrue(signal.checkReasonsBn[3].contains("EMA9"))
        assertTrue(signal.checkReasonsBn[3].contains("1.0852"))
        assertTrue(signal.checkReasonsBn[3].contains("RSI14 58.6"))
        assertTrue(signal.chartZoneSummary?.contains("Score U3/D0") == true)
    }

    @Test
    fun screenChart_strongBearishIndicatorsAgainstRisingChart_forcesWait() {
        val pixels = buildRisingMidRangeChartPixels(closedCount = 22)
        val bearishSnap = LiveIndicatorSnapshot(
            timeframe = CandleTimeframe.M1,
            pairLabel = "EUR/USD (OTC)",
            closeCount = 25,
            ema9 = 1.0810,
            ema21 = 1.0845,
            rsi14 = 38.4,
        )

        val outcome = ScreenChartAnalyzer.analyzeCroppedPixels(
            pixels = pixels.pixels,
            cropW = pixels.w,
            cropH = pixels.h,
            detectedPairLabel = "EUR/USD (OTC)",
            indicatorSnapshot = bearishSnap,
        )
        assertTrue(outcome is ScreenChartOutcome.Success)
        val signal = (outcome as ScreenChartOutcome.Success).signal
        assertEquals(SignalDirection.WAIT, signal.direction)
        assertEquals(0, signal.confidencePercent)
        assertTrue(signal.failedReasons.any { it.contains("বিপরীত") })
    }

    @Test
    fun screenChart_mismatchedPairSnapshot_isIgnoredAndMarkedUnavailable() {
        val pixels = buildRisingMidRangeChartPixels(closedCount = 22)
        val otherPairSnap = LiveIndicatorSnapshot(
            timeframe = CandleTimeframe.M1,
            pairLabel = "GBP/JPY",
            closeCount = 25,
            ema9 = 190.10,
            ema21 = 190.50,
            rsi14 = 36.0,
        )

        val outcome = ScreenChartAnalyzer.analyzeCroppedPixels(
            pixels = pixels.pixels,
            cropW = pixels.w,
            cropH = pixels.h,
            detectedPairLabel = "EUR/USD (OTC)",
            indicatorSnapshot = otherPairSnap,
        )
        assertTrue(outcome is ScreenChartOutcome.Success)
        val signal = (outcome as ScreenChartOutcome.Success).signal
        assertEquals(CheckVote.UNAVAILABLE, signal.checkResults[3].vote)
        assertTrue(signal.checkReasonsBn[3].contains("দেখা যাচ্ছে না"))
        assertEquals(SignalDirection.CALL, signal.direction)
    }

    @Test
    fun ruleGate_srProximityBlocksEvenWhenIndicatorsAndPatternAgree() {
        val checks = listOf(
            SignalCheckResult(CheckId.TREND, CheckVote.CALL, false, "আপট্রেন্ড"),
            SignalCheckResult(CheckId.SUPPORT_RESISTANCE, CheckVote.CALL, false, "resistance কাছে"),
            SignalCheckResult(CheckId.PATTERN_3_CANDLE, CheckVote.CALL, false, "বডি ৮০% (>৬০%)"),
            SignalCheckResult(CheckId.INDICATORS, CheckVote.CALL, true, "EMA9 > EMA21 • RSI14 58.0"),
        )
        val blocked = SignalRuleGate.evaluate(
            visibleClosedCandles = 22,
            isChartClear = true,
            nearResistance = true,
            nearSupport = false,
            checks = checks,
            proposedDirection = SignalDirection.CALL,
            proposedConfidence = 80,
        )
        assertEquals(SignalDirection.WAIT, blocked.direction)
        assertEquals(SignalRuleGate.MSG_RESISTANCE_PULLBACK_BN, blocked.proximityWarningBn)
    }

    private data class ChartPixels(val pixels: IntArray, val w: Int, val h: Int)

    private fun buildRisingMidRangeChartPixels(closedCount: Int): ChartPixels {
        val w = 520
        val h = 240
        val darkBg = 0xFF0D1424.toInt()
        val green = 0xFF00E676.toInt()
        val red = 0xFFFF3D57.toInt()
        val pixels = IntArray(w * h) { darkBg }

        // Early high anchor so rising closed candles remain mid-range (not near resistance)
        drawRect(pixels, w, h, 4, 8, 8, 45, red)
        val risingCount = closedCount - 1
        for (i in 0 until risingCount) {
            val x = 18 + i * 20
            val cy = 205 - i * 5
            drawRect(pixels, w, h, x, x + 6, cy - 9, cy + 9, green)
        }
        // Rightmost live unclosed candle (always dropped)
        drawRect(pixels, w, h, 490, 496, 20, 140, red)
        return ChartPixels(pixels, w, h)
    }

    private fun drawRect(
        pixels: IntArray,
        w: Int,
        h: Int,
        xStart: Int,
        xEnd: Int,
        yStart: Int,
        yEnd: Int,
        color: Int,
    ) {
        for (y in yStart.coerceIn(0, h - 1)..yEnd.coerceIn(0, h - 1)) {
            for (x in xStart.coerceIn(0, w - 1)..xEnd.coerceIn(0, w - 1)) {
                pixels[y * w + x] = color
            }
        }
    }
}
