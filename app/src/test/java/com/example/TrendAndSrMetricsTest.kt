package com.example

import com.example.data.SignalHistoryMath
import com.example.domain.AdxRegime
import com.example.domain.AdxState
import com.example.domain.LiveIndicatorSnapshot
import com.example.domain.RelativeOhlcBar
import com.example.domain.ScreenChartAnalyzer
import com.example.domain.ScreenChartOutcome
import com.example.domain.SignalRuleGate
import com.example.domain.SrDistanceInfo
import com.example.domain.SrTargetDirection
import com.example.domain.TrendAndSrMetrics
import com.example.domain.VoiceAnnouncementPolicy
import com.example.model.CandleTimeframe
import com.example.model.CheckId
import com.example.model.CheckVote
import com.example.model.SignalCheckResult
import com.example.model.SignalDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrendAndSrMetricsTest {

    // --- 1. ADX(14) calculation sanity ---

    @Test
    fun adx14_trendingSeriesIsMateriallyHigherThanSidewaysSeries() {
        val trendingBars = (0 until 40).map { i ->
            val base = 100.0 + i * 2.5
            RelativeOhlcBar(
                open = base,
                high = base + 2.8,
                low = base - 0.5,
                close = base + 2.2,
            )
        }
        val sidewaysBars = (0 until 40).map { i ->
            val swing = if (i % 2 == 0) 2.0 else -2.0
            RelativeOhlcBar(
                open = 100.0 + swing * 0.3,
                high = 103.0 + (if (i % 2 == 0) 0.4 else -0.4),
                low = 97.0 + (if (i % 2 == 0) 0.4 else -0.4),
                close = 100.0 - swing * 0.3,
            )
        }

        val trendAdx = TrendAndSrMetrics.computeAdx14(trendingBars)
        val sideAdx = TrendAndSrMetrics.computeAdx14(sidewaysBars)

        assertTrue("Expected Available for trending bars, got $trendAdx", trendAdx is AdxState.Available)
        assertTrue("Expected Available for sideways bars, got $sideAdx", sideAdx is AdxState.Available)
        val tVal = (trendAdx as AdxState.Available).value
        val sVal = (sideAdx as AdxState.Available).value

        assertTrue("Expected trending ADX >= 25, got $tVal", tVal >= 25.0)
        assertTrue("Expected sideways ADX < 20, got $sVal", sVal < 20.0)
        assertTrue("Expected trending ADX materially higher than sideways ($tVal vs $sVal)", tVal - sVal >= 20.0)
        assertEquals(AdxRegime.STRONG, trendAdx.regime)
        assertEquals(AdxRegime.SIDEWAYS, sideAdx.regime)
        assertTrue(trendAdx.reasonBn.contains("শক্তিশালী ট্রেন্ড"))
        assertTrue(sideAdx.reasonBn.contains("সাইডওয়েজ/দুর্বল ট্রেন্ড"))
    }

    @Test
    fun adx14_fewerThan28BarsReturnsInsufficientCandlesAndDoesNotInventValue() {
        val bars27 = (0 until 27).map { i ->
            val base = 100.0 + i * 1.0
            RelativeOhlcBar(base, base + 2.0, base - 1.0, base + 1.0)
        }
        val state = TrendAndSrMetrics.computeAdx14(bars27)
        assertTrue(state is AdxState.InsufficientCandles)
        assertNull(state.value)
        assertTrue(state.reasonBn.contains("28টি closed candle"))
        assertTrue(state.reasonBn.contains("27টি"))
    }

    @Test
    fun adx14_flatZeroTrSeriesReturnsUnavailableWithoutInventingValue() {
        val flatBars = (0 until 32).map {
            RelativeOhlcBar(open = 50.0, high = 50.0, low = 50.0, close = 50.0)
        }
        val state = TrendAndSrMetrics.computeAdx14(flatBars)
        assertTrue(state is AdxState.Unavailable)
        assertNull(state.value)
        assertEquals(TrendAndSrMetrics.MSG_ADX_UNAVAILABLE_BN, state.reasonBn)
        assertNull(TrendAndSrMetrics.computeAtr14(flatBars))
    }

    @Test
    fun relativeOhlc_invertsScreenYIntoPriceOrientation() {
        // Smaller pixel Y must become higher price
        val greenLow = ScreenChartAnalyzer.DetectedCandle(
            centerX = 10,
            color = ScreenChartAnalyzer.CandleColor.GREEN,
            wickTopY = 80,
            wickBottomY = 120,
            bodyTopY = 90,
            bodyBottomY = 110,
            pixelCount = 30,
        )
        val redHigh = ScreenChartAnalyzer.DetectedCandle(
            centerX = 30,
            color = ScreenChartAnalyzer.CandleColor.RED,
            wickTopY = 20,
            wickBottomY = 60,
            bodyTopY = 30,
            bodyBottomY = 50,
            pixelCount = 30,
        )
        val bars = TrendAndSrMetrics.extractRelativeOhlcSeries(listOf(greenLow, redHigh))
        assertEquals(2, bars.size)
        assertTrue("Higher screen position (smaller Y) must have higher high", bars[1].high > bars[0].high)
        assertTrue("GREEN bar must have close > open", bars[0].close > bars[0].open)
        assertTrue("RED bar must have close < open", bars[1].close < bars[1].open)
    }

    // --- 2. ATR(14) & S/R distance sanity ---

    @Test
    fun atrAndSrDistance_detectsNearestSwingResistanceAndSupportInAtrUnits() {
        val bars = mutableListOf<RelativeOhlcBar>()
        // Create 30 bars oscillating between support=90 and resistance=120, ending right below resistance
        for (i in 0 until 29) {
            val wave = when (i % 8) {
                0 -> 100.0
                1 -> 110.0
                2 -> 120.0 // swing high resistance
                3 -> 110.0
                4 -> 100.0
                5 -> 95.0
                6 -> 90.0  // swing low support
                else -> 95.0
            }
            bars.add(RelativeOhlcBar(open = wave - 1.0, high = wave + 0.0, low = wave - 2.0, close = wave - 0.5))
        }
        // Final closed bar sits just below resistance 120.0 (within 0.25 ATR)
        bars.add(RelativeOhlcBar(open = 117.0, high = 119.8, low = 116.5, close = 119.5))

        val sr = TrendAndSrMetrics.computeSrDistance(bars)
        assertNotNull(sr.atr14)
        assertNotNull(sr.nearestResistance)
        assertNotNull(sr.nearestSupport)
        assertEquals(120.0, sr.nearestResistance!!, 0.5)
        assertEquals(88.0, sr.nearestSupport!!, 0.5)
        assertTrue("Expected resistance distance <= 0.25 ATR, got ${sr.resistanceDistanceAtr}", sr.isResistanceVeryClose)
        assertFalse(sr.isSupportVeryClose)
        assertTrue(sr.reasonBnForSetup(SrTargetDirection.UP).contains("শক্তিশালী pullback সতর্কতা"))
        assertTrue(sr.reasonBnForSetup(SrTargetDirection.UP).contains("resistance"))
        assertTrue(sr.reasonBnForSetup(SrTargetDirection.DOWN).startsWith("Support দূরত্ব:"))
        assertTrue(sr.reasonBnForSetup(SrTargetDirection.NEUTRAL).contains("Resistance দূরত্ব:"))
        assertTrue(sr.reasonBnForSetup(SrTargetDirection.NEUTRAL).contains("Support দূরত্ব:"))
    }

    @Test
    fun srDistance_noResistanceAbove_reportsHonestlyWithoutInventingLevel() {
        val risingBars = (0 until 22).map { i ->
            val base = 100.0 + i * 3.0
            RelativeOhlcBar(base, base + 3.0, base - 0.5, base + 2.8)
        }
        val sr = TrendAndSrMetrics.computeSrDistance(risingBars)
        assertNotNull(sr.atr14)
        assertNull(sr.nearestResistance)
        assertNull(sr.resistanceDistanceAtr)
        assertEquals(
            TrendAndSrMetrics.MSG_NO_RESISTANCE_LEVEL_BN,
            sr.reasonBnForSetup(SrTargetDirection.UP),
        )
    }

    // --- 3. Rule gate: RSI >68/<32, ADX <20 WAIT, 20–<25 caution, >=25 strong, <28 non-blocking, S/R <=0.25 ATR warning only ---

    @Test
    fun ruleGate_rsiOverboughtAndOversold_forceWaitWithValueInBengali() {
        val strongAdx = AdxState.Available(value = 28.7, plusDi = 32.0, minusDi = 11.0, barCount = 35)
        val overbought = SignalRuleGate.evaluate(
            visibleClosedCandles = 35,
            isChartClear = true,
            nearResistance = false,
            nearSupport = false,
            checks = sampleUpChecks(),
            proposedDirection = SignalDirection.CALL,
            proposedConfidence = 80,
            pythonUpScore = 3,
            pythonDownScore = 0,
            adxState = strongAdx,
            rsi14 = 68.1,
        )
        assertEquals(SignalDirection.WAIT, overbought.direction)
        assertEquals(0, overbought.confidencePercent)
        assertTrue(overbought.blockedReasonBn?.contains("RSI(14) 68.1 (>68)") == true)
        assertTrue(overbought.blockedReasonBn?.contains("overbought") == true)
        assertTrue(overbought.summaryBn.contains("WAIT (RSI(14) 68.1 >68)"))

        val oversold = SignalRuleGate.evaluate(
            visibleClosedCandles = 35,
            isChartClear = true,
            nearResistance = false,
            nearSupport = false,
            checks = sampleDownChecks(),
            proposedDirection = SignalDirection.PUT,
            proposedConfidence = 80,
            pythonUpScore = 0,
            pythonDownScore = 3,
            adxState = strongAdx,
            rsi14 = 31.9,
        )
        assertEquals(SignalDirection.WAIT, oversold.direction)
        assertEquals(0, oversold.confidencePercent)
        assertTrue(oversold.blockedReasonBn?.contains("RSI(14) 31.9 (<32)") == true)
        assertTrue(oversold.blockedReasonBn?.contains("oversold") == true)
        assertTrue(oversold.summaryBn.contains("WAIT (RSI(14) 31.9 <32)"))

        // Exact allowed boundaries: 68.0 UP and 32.0 DOWN pass
        val upperOk = SignalRuleGate.evaluate(
            visibleClosedCandles = 35,
            isChartClear = true,
            nearResistance = false,
            nearSupport = false,
            checks = sampleUpChecks(),
            proposedDirection = SignalDirection.CALL,
            proposedConfidence = 80,
            pythonUpScore = 3,
            pythonDownScore = 0,
            adxState = strongAdx,
            rsi14 = 68.0,
        )
        assertEquals(SignalDirection.CALL, upperOk.direction)

        val lowerOk = SignalRuleGate.evaluate(
            visibleClosedCandles = 35,
            isChartClear = true,
            nearResistance = false,
            nearSupport = false,
            checks = sampleDownChecks(),
            proposedDirection = SignalDirection.PUT,
            proposedConfidence = 79,
            pythonUpScore = 0,
            pythonDownScore = 3,
            adxState = strongAdx,
            rsi14 = 32.0,
        )
        assertEquals(SignalDirection.PUT, lowerOk.direction)

        // Voice stays silent on RSI-forced WAIT
        val raw = ScreenChartAnalyzer.analyzeCroppedPixels(
            pixels = buildRisingNearResistancePixels(closedCount = 30).pixels,
            cropW = 660,
            cropH = 240,
            detectedPairLabel = "EUR/USD (OTC)",
        )
        assertTrue(raw is ScreenChartOutcome.Success)
        val waitResult = (raw as ScreenChartOutcome.Success).signal.copy(
            direction = overbought.direction,
            confidencePercent = overbought.confidencePercent,
            shortReason = overbought.shortReason,
            failedReasons = listOfNotNull(overbought.blockedReasonBn),
            gateSummaryBn = overbought.summaryBn,
            checkReasonsBn = overbought.checkReasonsBn,
        )
        val voice = VoiceAnnouncementPolicy()
        assertNull(voice.evaluateScheduledCandle(waitResult, minuteIndex = 101L, periodKey = "1m:6060000"))
        val entry = SignalHistoryMath.createEntry(waitResult, "1m")
        assertEquals(SignalDirection.WAIT, entry.direction)
        assertTrue(entry.checkReasonsBn.first().contains("WAIT (RSI(14) 68.1 >68)"))
    }

    @Test
    fun ruleGate_score3WithAdxBelow20_forcesWaitAndVoiceDoesNotSpeakUpOrDown() {
        val sidewaysAdx = AdxState.Available(value = 19.9, plusDi = 19.0, minusDi = 17.5, barCount = 35)
        val srInfo = SrDistanceInfo(
            atr14 = 4.0,
            lastClose = 119.4,
            nearestResistance = 120.0,
            nearestSupport = 105.0,
            resistanceDistanceAtr = 0.15,
            supportDistanceAtr = 3.60,
        )
        val outcome = SignalRuleGate.evaluate(
            visibleClosedCandles = 35,
            isChartClear = true,
            nearResistance = true,
            nearSupport = false,
            checks = sampleUpChecks(),
            proposedDirection = SignalDirection.CALL,
            proposedConfidence = 80,
            pythonUpScore = 3,
            pythonDownScore = 0,
            adxState = sidewaysAdx,
            srDistanceInfo = srInfo,
            rsi14 = 58.0,
        )
        assertEquals(SignalDirection.WAIT, outcome.direction)
        assertEquals(0, outcome.confidencePercent)
        assertTrue(outcome.blockedReasonBn?.contains("Python স্কোর UP 3/3 ছিল, কিন্তু ADX(14) 19.9 (<20)") == true)
        assertTrue(outcome.summaryBn.contains("Python স্কোর: UP 3/3 → WAIT (ADX(14) 19.9 <20)"))
        assertTrue(outcome.proximityWarningBn?.contains("শক্তিশালী pullback সতর্কতা") == true)

        // Verify VoiceAnnouncementPolicy never speaks UP/DOWN when ADX forced WAIT
        val signal = ScreenChartAnalyzer.analyzeCroppedPixels(
            pixels = buildRisingNearResistancePixels(closedCount = 30).pixels,
            cropW = 660,
            cropH = 240,
            detectedPairLabel = "EUR/USD (OTC)",
        )
        assertTrue(signal is ScreenChartOutcome.Success)
        val waitResult = (signal as ScreenChartOutcome.Success).signal.copy(
            direction = outcome.direction,
            confidencePercent = outcome.confidencePercent,
            shortReason = outcome.shortReason,
            failedReasons = listOfNotNull(outcome.blockedReasonBn),
            gateSummaryBn = outcome.summaryBn,
            checkReasonsBn = outcome.checkReasonsBn,
        )
        val voice = VoiceAnnouncementPolicy()
        assertNull(voice.evaluateScheduledCandle(waitResult, minuteIndex = 100L, periodKey = "1m:6000000"))

        // Verify history entry saves the ADX-forced WAIT explanation
        val historyEntry = SignalHistoryMath.createEntry(waitResult, "1m")
        assertEquals(SignalDirection.WAIT, historyEntry.direction)
        assertTrue(historyEntry.checkReasonsBn.first().contains("WAIT (ADX(14) 19.9 <20)"))
    }

    @Test
    fun ruleGate_score3WithAdxMediumAndStrong_allowsSignalWithProperNotes() {
        val strongAdx = AdxState.Available(value = 28.7, plusDi = 32.0, minusDi = 11.0, barCount = 35)
        val boundaryStrongAdx = AdxState.Available(value = 25.0, plusDi = 26.0, minusDi = 13.0, barCount = 35)
        val mediumLowAdx = AdxState.Available(value = 20.0, plusDi = 21.0, minusDi = 16.0, barCount = 35)
        val mediumHighAdx = AdxState.Available(value = 24.9, plusDi = 25.0, minusDi = 14.0, barCount = 35)

        val upStrong = SignalRuleGate.evaluate(
            visibleClosedCandles = 35,
            isChartClear = true,
            nearResistance = false,
            nearSupport = false,
            checks = sampleUpChecks(),
            proposedDirection = SignalDirection.CALL,
            proposedConfidence = 80,
            pythonUpScore = 3,
            pythonDownScore = 0,
            adxState = strongAdx,
            rsi14 = 58.0,
        )
        assertEquals(SignalDirection.CALL, upStrong.direction)
        assertEquals(80, upStrong.confidencePercent)
        assertTrue(upStrong.summaryBn.contains("ADX 28.7 (শক্তিশালী)"))

        val downStrong = SignalRuleGate.evaluate(
            visibleClosedCandles = 35,
            isChartClear = true,
            nearResistance = false,
            nearSupport = false,
            checks = sampleDownChecks(),
            proposedDirection = SignalDirection.PUT,
            proposedConfidence = 79,
            pythonUpScore = 0,
            pythonDownScore = 3,
            adxState = boundaryStrongAdx,
            rsi14 = 41.0,
        )
        assertEquals(SignalDirection.PUT, downStrong.direction)
        assertEquals(79, downStrong.confidencePercent)
        assertTrue(downStrong.summaryBn.contains("ADX 25.0 (শক্তিশালী)"))

        val at20 = SignalRuleGate.evaluate(
            visibleClosedCandles = 35,
            isChartClear = true,
            nearResistance = false,
            nearSupport = false,
            checks = sampleUpChecks(),
            proposedDirection = SignalDirection.CALL,
            proposedConfidence = 76,
            pythonUpScore = 3,
            pythonDownScore = 0,
            adxState = mediumLowAdx,
            rsi14 = 58.0,
        )
        assertEquals(SignalDirection.CALL, at20.direction)
        assertEquals(76, at20.confidencePercent)
        assertTrue(at20.summaryBn.contains("ADX 20.0 (মাঝারি)"))
        assertTrue(at20.shortReason.contains("adx mid"))
        assertEquals("ADX(14) 20.0 (20–25) — মাঝারি ট্রেন্ড, সতর্ক থাকুন", mediumLowAdx.reasonBn)

        val at249 = SignalRuleGate.evaluate(
            visibleClosedCandles = 35,
            isChartClear = true,
            nearResistance = false,
            nearSupport = false,
            checks = sampleDownChecks(),
            proposedDirection = SignalDirection.PUT,
            proposedConfidence = 76,
            pythonUpScore = 0,
            pythonDownScore = 3,
            adxState = mediumHighAdx,
            rsi14 = 41.0,
        )
        assertEquals(SignalDirection.PUT, at249.direction)
        assertEquals(76, at249.confidencePercent)
        assertTrue(at249.summaryBn.contains("ADX 24.9 (মাঝারি)"))
        assertTrue(at249.shortReason.contains("adx mid"))
        assertEquals("ADX(14) 24.9 (20–25) — মাঝারি ট্রেন্ড, সতর্ক থাকুন", mediumHighAdx.reasonBn)
    }

    @Test
    fun ruleGate_score3WithMissingAdxUnder28Candles_doesNotBlock() {
        val missingAdx = AdxState.InsufficientCandles(barCount = 24)
        val outcome = SignalRuleGate.evaluate(
            visibleClosedCandles = 24,
            isChartClear = true,
            nearResistance = false,
            nearSupport = false,
            checks = sampleUpChecks(),
            proposedDirection = SignalDirection.CALL,
            proposedConfidence = 77,
            pythonUpScore = 3,
            pythonDownScore = 0,
            adxState = missingAdx,
            rsi14 = 58.0,
        )
        assertEquals(SignalDirection.CALL, outcome.direction)
        assertEquals(77, outcome.confidencePercent)
        assertTrue(outcome.summaryBn.contains("ADX নেই (<28 candle)"))
    }

    @Test
    fun ruleGate_scoreBelow3WithStrongAdx_remainsWait() {
        val strongAdx = AdxState.Available(value = 34.2, plusDi = 40.0, minusDi = 9.0, barCount = 40)
        val outcome = SignalRuleGate.evaluate(
            visibleClosedCandles = 40,
            isChartClear = true,
            nearResistance = false,
            nearSupport = false,
            checks = sampleUpChecks(),
            proposedDirection = SignalDirection.WAIT,
            proposedConfidence = 0,
            pythonUpScore = 2,
            pythonDownScore = 0,
            adxState = strongAdx,
            rsi14 = 58.0,
        )
        assertEquals(SignalDirection.WAIT, outcome.direction)
        assertEquals(0, outcome.confidencePercent)
        assertTrue(outcome.blockedReasonBn?.contains("Python স্কোর ৩ হয়নি") == true)
        assertTrue(outcome.summaryBn.contains("ADX 34.2 (শক্তিশালী)"))
    }

    @Test
    fun ruleGate_score3Within025AtrOfResistanceOrSupport_returnsSignalWithWarningNotWait() {
        val strongAdx = AdxState.Available(value = 27.5, plusDi = 30.0, minusDi = 12.0, barCount = 35)
        val closeRes = SrDistanceInfo(
            atr14 = 4.0,
            lastClose = 119.2,
            nearestResistance = 120.0,
            nearestSupport = 100.0,
            resistanceDistanceAtr = 0.20,
            supportDistanceAtr = 4.80,
        )
        val upWarned = SignalRuleGate.evaluate(
            visibleClosedCandles = 35,
            isChartClear = true,
            nearResistance = true,
            nearSupport = false,
            checks = sampleUpChecks(),
            proposedDirection = SignalDirection.CALL,
            proposedConfidence = 80,
            pythonUpScore = 3,
            pythonDownScore = 0,
            adxState = strongAdx,
            srDistanceInfo = closeRes,
            rsi14 = 58.0,
        )
        assertEquals(SignalDirection.CALL, upWarned.direction)
        assertEquals(76, upWarned.confidencePercent)
        assertTrue(upWarned.proximityWarningBn?.contains("শক্তিশালী pullback সতর্কতা") == true)
        assertTrue(upWarned.proximityWarningBn?.contains("0.20 ATR") == true)
        assertTrue(upWarned.summaryBn.contains("Python স্কোর: UP 3/3"))
        assertTrue(upWarned.summaryBn.contains("resistance সতর্কতা"))

        val exactBoundaryRes = closeRes.copy(resistanceDistanceAtr = 0.25)
        val upBoundary = SignalRuleGate.evaluate(
            visibleClosedCandles = 35,
            isChartClear = true,
            nearResistance = true,
            nearSupport = false,
            checks = sampleUpChecks(),
            proposedDirection = SignalDirection.CALL,
            proposedConfidence = 80,
            pythonUpScore = 3,
            pythonDownScore = 0,
            adxState = strongAdx,
            srDistanceInfo = exactBoundaryRes,
            rsi14 = 58.0,
        )
        assertEquals(SignalDirection.CALL, upBoundary.direction)
        assertTrue(upBoundary.proximityWarningBn?.contains("0.25 ATR") == true)

        val closeSup = SrDistanceInfo(
            atr14 = 4.0,
            lastClose = 100.8,
            nearestResistance = 120.0,
            nearestSupport = 100.0,
            resistanceDistanceAtr = 4.80,
            supportDistanceAtr = 0.20,
        )
        val downWarned = SignalRuleGate.evaluate(
            visibleClosedCandles = 35,
            isChartClear = true,
            nearResistance = false,
            nearSupport = true,
            checks = sampleDownChecks(),
            proposedDirection = SignalDirection.PUT,
            proposedConfidence = 80,
            pythonUpScore = 0,
            pythonDownScore = 3,
            adxState = strongAdx,
            srDistanceInfo = closeSup,
            rsi14 = 41.0,
        )
        assertEquals(SignalDirection.PUT, downWarned.direction)
        assertEquals(76, downWarned.confidencePercent)
        assertTrue(downWarned.proximityWarningBn?.contains("শক্তিশালী pullback সতর্কতা") == true)
        assertTrue(downWarned.proximityWarningBn?.contains("0.20 ATR") == true)
        assertTrue(downWarned.summaryBn.contains("Python স্কোর: DOWN 3/3"))
        assertTrue(downWarned.summaryBn.contains("support সতর্কতা"))

        val exactBoundarySup = closeSup.copy(supportDistanceAtr = 0.25)
        val downBoundary = SignalRuleGate.evaluate(
            visibleClosedCandles = 35,
            isChartClear = true,
            nearResistance = false,
            nearSupport = true,
            checks = sampleDownChecks(),
            proposedDirection = SignalDirection.PUT,
            proposedConfidence = 80,
            pythonUpScore = 0,
            pythonDownScore = 3,
            adxState = strongAdx,
            srDistanceInfo = exactBoundarySup,
            rsi14 = 41.0,
        )
        assertEquals(SignalDirection.PUT, downBoundary.direction)
        assertTrue(downBoundary.proximityWarningBn?.contains("0.25 ATR") == true)

        // Missing ATR/level does NOT block score 3
        val missingSr = SrDistanceInfo(null, 100.0, null, null, null, null)
        assertEquals(
            SignalDirection.CALL,
            SignalRuleGate.evaluate(
                visibleClosedCandles = 35,
                isChartClear = true,
                nearResistance = false,
                nearSupport = false,
                checks = sampleUpChecks(),
                proposedDirection = SignalDirection.CALL,
                proposedConfidence = 80,
                pythonUpScore = 3,
                pythonDownScore = 0,
                adxState = strongAdx,
                srDistanceInfo = missingSr,
                rsi14 = 58.0,
            ).direction,
        )
    }

    // --- 4. End-to-end ScreenChartAnalyzer integration ---

    @Test
    fun screenChart_30ClosedTrendingCandlesWithScore3_includesAdxAndSrDistance() {
        val chart = buildRisingNearResistancePixels(closedCount = 30)
        val snap = LiveIndicatorSnapshot(
            timeframe = CandleTimeframe.M1,
            pairLabel = "EUR/USD (OTC)",
            closeCount = 30,
            ema9 = 1.0920,
            ema21 = 1.0880,
            rsi14 = 58.0,
        )
        val outcome = ScreenChartAnalyzer.analyzeCroppedPixels(
            pixels = chart.pixels,
            cropW = chart.w,
            cropH = chart.h,
            detectedPairLabel = "EUR/USD (OTC)",
            indicatorSnapshot = snap,
        )
        assertTrue(outcome is ScreenChartOutcome.Success)
        val signal = (outcome as ScreenChartOutcome.Success).signal
        assertEquals(30, signal.visibleClosedCandleCount)
        assertNotNull(signal.adxValue)
        assertTrue(signal.adxValue!! >= 25.0)
        assertEquals(SignalDirection.CALL, signal.direction)
        assertTrue(signal.adxReasonBn?.contains("শক্তিশালী ট্রেন্ড") == true)
        assertTrue(signal.checkReasonsBn[3].contains("ADX(14)"))
        assertNotNull(signal.srDistanceReasonBn)
        assertTrue(signal.reasons.any { it.contains("ADX(14)") })
        assertTrue(signal.reasons.any { it.contains(signal.srDistanceReasonBn!!) })
    }

    private fun sampleUpChecks() = listOf(
        SignalCheckResult(CheckId.TREND, CheckVote.CALL, false, "আপট্রেন্ড"),
        SignalCheckResult(CheckId.SUPPORT_RESISTANCE, CheckVote.NEUTRAL, false, "resistance কাছে"),
        SignalCheckResult(CheckId.PATTERN_3_CANDLE, CheckVote.CALL, false, "সবুজ বডি 80%"),
        SignalCheckResult(CheckId.INDICATORS, CheckVote.CALL, true, "EMA9 > EMA21 • RSI14 58.0"),
    )

    private fun sampleDownChecks() = listOf(
        SignalCheckResult(CheckId.TREND, CheckVote.PUT, false, "ডাউনট্রেন্ড"),
        SignalCheckResult(CheckId.SUPPORT_RESISTANCE, CheckVote.NEUTRAL, false, "support কাছে"),
        SignalCheckResult(CheckId.PATTERN_3_CANDLE, CheckVote.PUT, false, "লাল বডি 80%"),
        SignalCheckResult(CheckId.INDICATORS, CheckVote.PUT, true, "EMA9 < EMA21 • RSI14 41.0"),
    )

    private data class ChartPixels(val pixels: IntArray, val w: Int, val h: Int)

    private fun buildRisingNearResistancePixels(closedCount: Int): ChartPixels {
        val w = 660
        val h = 240
        val darkBg = 0xFF0D1424.toInt()
        val green = 0xFF00E676.toInt()
        val red = 0xFFFF3D57.toInt()
        val pixels = IntArray(w * h) { darkBg }

        for (i in 0 until closedCount) {
            val x = 14 + i * 20
            val cy = (212 - i * 6).coerceIn(22, 220)
            drawRect(pixels, w, h, x, x + 6, cy - 8, cy + 8, green)
        }
        // Rightmost live unclosed candle (always dropped)
        drawRect(pixels, w, h, 620, 626, 20, 60, red)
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
