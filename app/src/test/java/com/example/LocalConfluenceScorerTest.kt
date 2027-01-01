package com.example

import com.example.domain.ConfluenceVote
import com.example.domain.LiveIndicatorSnapshot
import com.example.domain.LocalConfluenceScorer
import com.example.domain.MacdResult
import com.example.domain.PairOcrStabilizer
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
    fun rsiCheck_respectsV116InclusiveBandsNeutralAndExtremeWaitZones() {
        // 52 to 68 inclusive -> UP
        assertEquals(ConfluenceVote.UP, LocalConfluenceScorer.evaluateRsi14(52.0).vote)
        assertEquals(ConfluenceVote.UP, LocalConfluenceScorer.evaluateRsi14(52.1).vote)
        assertEquals(ConfluenceVote.UP, LocalConfluenceScorer.evaluateRsi14(62.4).vote)
        assertEquals(ConfluenceVote.UP, LocalConfluenceScorer.evaluateRsi14(68.0).vote)
        assertTrue(LocalConfluenceScorer.evaluateRsi14(62.4).reasonBn.contains("52–68"))

        // 32 to 48 inclusive -> DOWN
        assertEquals(ConfluenceVote.DOWN, LocalConfluenceScorer.evaluateRsi14(32.0).vote)
        assertEquals(ConfluenceVote.DOWN, LocalConfluenceScorer.evaluateRsi14(41.5).vote)
        assertEquals(ConfluenceVote.DOWN, LocalConfluenceScorer.evaluateRsi14(47.9).vote)
        assertEquals(ConfluenceVote.DOWN, LocalConfluenceScorer.evaluateRsi14(48.0).vote)
        assertTrue(LocalConfluenceScorer.evaluateRsi14(41.5).reasonBn.contains("32–48"))

        // Strictly between 48 and 52 (exclusive) -> neutral, NO score
        assertEquals(ConfluenceVote.NONE, LocalConfluenceScorer.evaluateRsi14(48.1).vote)
        assertEquals(ConfluenceVote.NONE, LocalConfluenceScorer.evaluateRsi14(50.0).vote)
        assertEquals(ConfluenceVote.NONE, LocalConfluenceScorer.evaluateRsi14(51.9).vote)
        assertTrue(LocalConfluenceScorer.evaluateRsi14(50.0).reasonBn.contains("48–52 নিরপেক্ষ"))

        // > 68 overbought -> WAIT, NO score
        val overboughtBoundary = LocalConfluenceScorer.evaluateRsi14(68.1)
        assertEquals(ConfluenceVote.NONE, overboughtBoundary.vote)
        assertTrue(overboughtBoundary.reasonBn.contains("68.1"))
        assertTrue(overboughtBoundary.reasonBn.contains(">68 overbought, WAIT"))
        assertEquals(ConfluenceVote.NONE, LocalConfluenceScorer.evaluateRsi14(82.0).vote)

        // < 32 oversold -> WAIT, NO score
        val oversoldBoundary = LocalConfluenceScorer.evaluateRsi14(31.9)
        assertEquals(ConfluenceVote.NONE, oversoldBoundary.vote)
        assertTrue(oversoldBoundary.reasonBn.contains("31.9"))
        assertTrue(oversoldBoundary.reasonBn.contains("<32 oversold, WAIT"))
        assertEquals(ConfluenceVote.NONE, LocalConfluenceScorer.evaluateRsi14(20.0).vote)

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

        // 2/3 (RSI overbought >68 -> no score) -> WAIT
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
        assertTrue(signal.chartZoneSummary?.contains("Python U3/D0") == true)
        assertTrue(signal.gateSummaryBn?.contains("Python স্কোর: UP 3/3") == true)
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
        assertTrue(signal.failedReasons.any { it.contains("Python স্কোর ৩ হয়নি") })
        assertTrue(signal.gateSummaryBn?.contains("UP 1/3, DOWN 2/3") == true)
    }

    @Test
    fun screenChart_mismatchedPairSnapshot_isIgnoredAndUsesLocalExtractedCandles() {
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
        // GBP/JPY values must NEVER leak into EUR/USD (OTC)
        assertFalse(signal.checkReasonsBn[3].contains("190.10"))
        assertFalse(signal.checkReasonsBn[3].contains("190.50"))
        assertFalse(signal.checkReasonsBn[3].contains("36.0"))
        // Local indicators from the 22 extracted closed candles ARE computed instead
        assertTrue(signal.checkResults[3].vote != CheckVote.UNAVAILABLE)
        assertTrue(signal.checkReasonsBn[3].contains("EMA9"))
        assertTrue(signal.checkReasonsBn[3].contains("RSI14"))
        assertTrue(signal.checkReasonsBn[3].contains("স্থানীয় হিসাব"))
        // Early red anchor drop keeps local RSI14 < 50 on 22 candles -> DOWN 1/3, EMA9>EMA21 + body>60% -> UP 2/3 -> WAIT
        assertEquals(SignalDirection.WAIT, signal.direction)
        assertTrue(
            "Expected UP 2/3, DOWN 1/3 in '${signal.gateSummaryBn}' (ind='${signal.checkReasonsBn[3]}')",
            signal.gateSummaryBn?.contains("Python স্কোর: UP 2/3, DOWN 1/3") == true,
        )
    }

    @Test
    fun screenChart_46ClosedCandlesWithoutOcrSnapshot_computesLocalEmaRsiMacd() {
        val w = 780
        val h = 260
        val darkBg = 0xFF0D1424.toInt()
        val green = 0xFF00E676.toInt()
        val red = 0xFFFF3D57.toInt()
        val pixels = IntArray(w * h) { darkBg }

        // High anchor on far left + 45 mixed/accelerating candles = 46 closed candles total
        drawRect(pixels, w, h, 4, 8, 10, 48, red)
        for (i in 0 until 45) {
            val x = 16 + i * 16
            // Gentle dip then accelerating climb so RSI stays healthy and MACD turns clearly positive
            val isGreen = i >= 12 || i % 2 == 0
            val yOffset = if (i < 12) i * 2 else (i - 12) * 3
            val cy = if (i < 12) 190 + yOffset else 214 - (yOffset * 0.85).toInt()
            drawRect(pixels, w, h, x, x + 6, cy - 8, cy + 8, if (isGreen) green else red)
        }
        // Rightmost live unclosed candle (always dropped -> 46 closed remain)
        drawRect(pixels, w, h, 745, 751, 90, 140, red)

        val outcome = ScreenChartAnalyzer.analyzeCroppedPixels(
            pixels = pixels,
            cropW = w,
            cropH = h,
            detectedPairLabel = "USD/DZD (OTC)",
            indicatorSnapshot = null,
        )
        assertTrue(outcome is ScreenChartOutcome.Success)
        val signal = (outcome as ScreenChartOutcome.Success).signal
        assertEquals(46, signal.visibleClosedCandleCount)
        assertTrue("Expected Check 4 to be available locally", signal.checkResults[3].vote != CheckVote.UNAVAILABLE)
        val indLine = signal.checkReasonsBn[3]
        assertTrue("Expected EMA9 in '$indLine'", indLine.contains("EMA9"))
        assertTrue("Expected EMA21 in '$indLine'", indLine.contains("EMA21"))
        assertTrue("Expected RSI14 in '$indLine'", indLine.contains("RSI14"))
        assertTrue("Expected MACD in '$indLine'", indLine.contains("MACD"))
        assertTrue("Expected local Bengali source note in '$indLine'", indLine.contains("স্থানীয় হিসাব"))
        assertTrue(signal.gateSummaryBn?.contains("4টি উপলব্ধ") == true)
        assertTrue(signal.gateSummaryBn?.contains("Python স্কোর:") == true)
    }

    @Test
    fun localIndicatorSnapshot_returnsNullWhenInsufficientOrDegenerateFlatSeries() {
        val shortList = (0 until 19).map { i ->
            ScreenChartAnalyzer.DetectedCandle(
                centerX = i * 10,
                color = ScreenChartAnalyzer.CandleColor.GREEN,
                wickTopY = 100 - i,
                wickBottomY = 110 - i,
                bodyTopY = 101 - i,
                bodyBottomY = 109 - i,
                pixelCount = 20,
            )
        }
        assertNull(ScreenChartAnalyzer.buildLocalCandleIndicatorSnapshot(shortList, "EUR/USD"))

        // Completely flat identical candles -> degenerate range -> null
        val flatList = (0 until 25).map { i ->
            ScreenChartAnalyzer.DetectedCandle(
                centerX = i * 10,
                color = ScreenChartAnalyzer.CandleColor.GREEN,
                wickTopY = 100,
                wickBottomY = 105,
                bodyTopY = 101,
                bodyBottomY = 104,
                pixelCount = 20,
            )
        }
        assertNull(ScreenChartAnalyzer.buildLocalCandleIndicatorSnapshot(flatList, "EUR/USD"))
    }

    @Test
    fun macdEvaluation_scoresHistogramSignAndMarksMissingHonestly() {
        val up = LocalConfluenceScorer.evaluateMacd(MacdResult(macd = 0.5, signal = 0.2, histogram = 0.3))
        assertEquals(ConfluenceVote.UP, up.vote)
        assertTrue(up.reasonBn.contains("UP"))

        val down = LocalConfluenceScorer.evaluateMacd(MacdResult(macd = -0.5, signal = -0.2, histogram = -0.3))
        assertEquals(ConfluenceVote.DOWN, down.vote)
        assertTrue(down.reasonBn.contains("DOWN"))

        val missing = LocalConfluenceScorer.evaluateMacd(null, closeCount = 25)
        assertEquals(ConfluenceVote.UNAVAILABLE, missing.vote)
        assertTrue(missing.reasonBn.contains("দেখা যাচ্ছে না"))
    }

    @Test
    fun pairOcrStabilizer_holdsOtcSuffixAcrossFlickerAndSwitchesAfterConfirmation() {
        val stabilizer = PairOcrStabilizer(hysteresisWindowMs = 90_000L, confirmCount = 2)
        val t0 = 1_700_000_000_000L

        assertEquals("USD/BRL (OTC)", stabilizer.stabilize("USD/BRL (OTC)", t0))
        // Single flicker without OTC within window keeps confirmed OTC label
        assertEquals("USD/BRL (OTC)", stabilizer.stabilize("USD/BRL", t0 + 5_000L))
        // Unknown frame must not corrupt state
        assertEquals("Unknown", stabilizer.stabilize("Unknown", t0 + 8_000L))
        // Reading OTC again resets pending flicker
        assertEquals("USD/BRL (OTC)", stabilizer.stabilize("USD/BRL (OTC)", t0 + 10_000L))
        // First non-OTC read holds OTC; second consecutive non-OTC read confirms switch
        assertEquals("USD/BRL (OTC)", stabilizer.stabilize("USD/BRL", t0 + 15_000L))
        assertEquals("USD/BRL", stabilizer.stabilize("USD/BRL", t0 + 20_000L))
        // Base pair change switches immediately
        assertEquals("USD/EGP (OTC)", stabilizer.stabilize("USD/EGP (OTC)", t0 + 25_000L))
    }

    @Test
    fun ruleGate_pythonScore3UpNearResistance_returnsCallWithWarningAndClearCounts() {
        val checks = listOf(
            SignalCheckResult(CheckId.TREND, CheckVote.CALL, false, "আপট্রেন্ড"),
            SignalCheckResult(CheckId.SUPPORT_RESISTANCE, CheckVote.NEUTRAL, false, SignalRuleGate.MSG_RESISTANCE_PULLBACK_WARN_BN),
            SignalCheckResult(CheckId.PATTERN_3_CANDLE, CheckVote.CALL, false, "বডি 80% (>60%)"),
            SignalCheckResult(CheckId.INDICATORS, CheckVote.CALL, true, "EMA9 > EMA21 • RSI14 53.0"),
        )
        val outcome = SignalRuleGate.evaluate(
            visibleClosedCandles = 25,
            isChartClear = true,
            nearResistance = true,
            nearSupport = false,
            checks = checks,
            proposedDirection = SignalDirection.CALL,
            proposedConfidence = 80,
            pythonUpScore = 3,
            pythonDownScore = 0,
        )
        assertEquals(SignalDirection.CALL, outcome.direction)
        assertEquals(76, outcome.confidencePercent)
        assertEquals(SignalRuleGate.MSG_RESISTANCE_PULLBACK_WARN_BN, outcome.proximityWarningBn)
        assertFalse(outcome.hasStrongDisagree)
        assertTrue(outcome.summaryBn.contains("Python স্কোর: UP 3/3"))
        assertTrue(outcome.summaryBn.contains("resistance সতর্কতা"))
        assertTrue(outcome.summaryBn.contains("চেক গণনা (4টি উপলব্ধ): UP 3, DOWN 0, নিরপেক্ষ 1"))
    }

    @Test
    fun ruleGate_pythonScore3DownNearSupport_returnsPutWithWarning() {
        val checks = listOf(
            SignalCheckResult(CheckId.TREND, CheckVote.PUT, false, "ডাউনট্রেন্ড"),
            SignalCheckResult(CheckId.SUPPORT_RESISTANCE, CheckVote.NEUTRAL, false, SignalRuleGate.MSG_SUPPORT_PULLBACK_WARN_BN),
            SignalCheckResult(CheckId.PATTERN_3_CANDLE, CheckVote.PUT, false, "বডি 82% (>60%)"),
            SignalCheckResult(CheckId.INDICATORS, CheckVote.PUT, true, "EMA9 < EMA21 • RSI14 42.0"),
        )
        val outcome = SignalRuleGate.evaluate(
            visibleClosedCandles = 25,
            isChartClear = true,
            nearResistance = false,
            nearSupport = true,
            checks = checks,
            proposedDirection = SignalDirection.PUT,
            proposedConfidence = 78,
            pythonUpScore = 0,
            pythonDownScore = 3,
        )
        assertEquals(SignalDirection.PUT, outcome.direction)
        assertEquals(74, outcome.confidencePercent)
        assertEquals(SignalRuleGate.MSG_SUPPORT_PULLBACK_WARN_BN, outcome.proximityWarningBn)
        assertTrue(outcome.summaryBn.contains("Python স্কোর: DOWN 3/3"))
        assertTrue(outcome.summaryBn.contains("support সতর্কতা"))
        assertTrue(outcome.summaryBn.contains("চেক গণনা (4টি উপলব্ধ): UP 0, DOWN 3, নিরপেক্ষ 1"))
    }

    @Test
    fun ruleGate_pythonScoreBelow3_returnsWaitEvenWhenOtherChecksAgree() {
        val checks = listOf(
            SignalCheckResult(CheckId.TREND, CheckVote.CALL, false, "আপট্রেন্ড"),
            SignalCheckResult(CheckId.SUPPORT_RESISTANCE, CheckVote.CALL, false, "মাঝামাঝি"),
            SignalCheckResult(CheckId.PATTERN_3_CANDLE, CheckVote.CALL, false, "বডি 75%"),
            SignalCheckResult(CheckId.INDICATORS, CheckVote.NEUTRAL, false, "RSI14 73.0 (overbought)"),
        )
        val outcome = SignalRuleGate.evaluate(
            visibleClosedCandles = 25,
            isChartClear = true,
            nearResistance = false,
            nearSupport = false,
            checks = checks,
            proposedDirection = SignalDirection.CALL,
            proposedConfidence = 75,
            pythonUpScore = 2,
            pythonDownScore = 0,
        )
        assertEquals(SignalDirection.WAIT, outcome.direction)
        assertEquals(0, outcome.confidencePercent)
        assertTrue(outcome.blockedReasonBn?.contains("Python স্কোর ৩ হয়নি") == true)
        assertTrue(outcome.summaryBn.contains("Python স্কোর: UP 2/3, DOWN 0/3"))
    }

    @Test
    fun screenChart_usdPhpScenario_score3UpNearResistance_returnsCallWithWarning() {
        val w = 560
        val h = 240
        val darkBg = 0xFF0D1424.toInt()
        val green = 0xFF00E676.toInt()
        val red = 0xFFFF3D57.toInt()
        val pixels = IntArray(w * h) { darkBg }

        // 25 closed candles climbing right up into the top resistance zone (no higher left anchor)
        for (i in 0 until 25) {
            val x = 14 + i * 20
            val cy = 212 - i * 8
            drawRect(pixels, w, h, x, x + 6, cy - 8, cy + 8, green)
        }
        // Rightmost live unclosed candle (always dropped -> 25 closed remain)
        drawRect(pixels, w, h, 520, 526, 20, 60, red)

        val snap = LiveIndicatorSnapshot(
            timeframe = CandleTimeframe.M1,
            pairLabel = "USD/PHP (OTC)",
            closeCount = 25,
            ema9 = 593.597,
            ema21 = 556.722,
            rsi14 = 53.0,
        )

        val outcome = ScreenChartAnalyzer.analyzeCroppedPixels(
            pixels = pixels,
            cropW = w,
            cropH = h,
            detectedPairLabel = "USD/PHP (OTC)",
            indicatorSnapshot = snap,
        )
        assertTrue(outcome is ScreenChartOutcome.Success)
        val signal = (outcome as ScreenChartOutcome.Success).signal
        assertEquals(25, signal.visibleClosedCandleCount)
        assertEquals(SignalDirection.CALL, signal.direction)
        assertTrue(signal.confidencePercent in 50..85)
        assertEquals(SignalRuleGate.MSG_RESISTANCE_PULLBACK_WARN_BN, signal.proximityWarning)
        assertTrue(signal.gateSummaryBn?.contains("Python স্কোর: UP 3/3") == true)
        assertTrue(signal.gateSummaryBn?.contains("resistance সতর্কতা") == true)
        assertTrue(signal.gateSummaryBn?.contains("4টি উপলব্ধ") == true)
        assertEquals(
            com.example.domain.TrendAndSrMetrics.MSG_NO_RESISTANCE_LEVEL_BN,
            signal.srDistanceReasonBn,
        )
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
