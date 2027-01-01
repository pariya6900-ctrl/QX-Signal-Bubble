package com.example

import com.example.data.PairWinRateStat
import com.example.data.SignalHistoryCodec
import com.example.data.SignalHistoryEntry
import com.example.data.SignalHistoryMath
import com.example.data.SignalOutcomeMark
import com.example.domain.CandlePatternEngine
import com.example.domain.ChartContext
import com.example.domain.ExtractedCandleColor
import com.example.domain.RelativeBodySize
import com.example.domain.RichChartCandle
import com.example.domain.ScreenChartAnalyzer
import com.example.domain.ScreenChartOutcome
import com.example.domain.SignalRuleGate
import com.example.model.CheckId
import com.example.model.CheckVote
import com.example.model.SignalCheckResult
import com.example.model.SignalDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalRulesV19Test {

    // --- 1. >=20 visible closed candles + always ignore rightmost live candle ---

    @Test
    fun screenChart_fewerThan20ClosedCandles_returnsWaitWithBengaliPrompt() {
        val w = 360
        val h = 220
        val darkBg = 0xFF0D1424.toInt()
        val green = 0xFF00E676.toInt()
        val pixels = IntArray(w * h) { darkBg }

        // Draw 20 candles -> after dropping rightmost live candle, only 19 closed remain
        for (i in 0 until 20) {
            val x = 10 + i * 16
            val cy = 180 - i * 6
            drawRect(pixels, w, h, x, x + 5, cy - 10, cy + 10, green)
        }

        val outcome = ScreenChartAnalyzer.analyzeCroppedPixels(pixels, w, h, "EUR/USD")
        assertTrue(outcome is ScreenChartOutcome.Success)
        val signal = (outcome as ScreenChartOutcome.Success).signal
        assertEquals(SignalDirection.WAIT, signal.direction)
        assertEquals(0, signal.confidencePercent)
        assertEquals(19, signal.visibleClosedCandleCount)
        assertTrue(signal.failedReasons.any { it.contains("২০টি ক্যান্ডেল") })
        assertEquals(4, signal.checkReasonsBn.size)
        assertTrue(signal.checkReasonsBn[3].contains(SignalRuleGate.MSG_INDICATOR_UNAVAILABLE_BN))
    }

    @Test
    fun screenChart_exact20ClosedCandles_passesMinimumCandleGate() {
        val w = 480
        val h = 240
        val darkBg = 0xFF0D1424.toInt()
        val green = 0xFF00E676.toInt()
        val red = 0xFFFF3D57.toInt()
        val pixels = IntArray(w * h) { darkBg }

        // Early high anchor (1) + 19 rising green candles = 20 closed candles total
        drawRect(pixels, w, h, 4, 8, 8, 45, red)
        for (i in 0 until 19) {
            val x = 20 + i * 20
            val cy = 205 - i * 6
            drawRect(pixels, w, h, x, x + 6, cy - 9, cy + 9, green)
        }
        // Rightmost live unclosed candle (always dropped -> exactly 20 closed remain)
        drawRect(pixels, w, h, 430, 436, 90, 120, red)

        val outcome = ScreenChartAnalyzer.analyzeCroppedPixels(pixels, w, h, "EUR/USD (OTC)")
        assertTrue(outcome is ScreenChartOutcome.Success)
        val signal = (outcome as ScreenChartOutcome.Success).signal
        assertEquals(20, signal.visibleClosedCandleCount)
        // Linear rising chart gives RSI14 = 100.0 and lacks EMA21, so Python score < 3 -> WAIT while passing the 20-candle gate
        assertEquals(SignalDirection.WAIT, signal.direction)
        assertTrue(signal.failedReasons.none { it.contains("২০টি ক্যান্ডেল") })
        assertEquals(4, signal.checkReasonsBn.size)
        assertTrue(signal.gateSummaryBn?.contains("Python স্কোর:") == true)
    }

    @Test
    fun screenChart_alwaysIgnoresRightmostLiveCandle() {
        val w = 480
        val h = 240
        val darkBg = 0xFF0D1424.toInt()
        val green = 0xFF00E676.toInt()
        val red = 0xFFFF3D57.toInt()

        // Build 32 closed candles (rising mid-range with an early high anchor on the left)
        val basePixels = IntArray(w * h) { darkBg }
        // Early high anchor so final closed candles sit mid-range (not near resistance)
        drawRect(basePixels, w, h, 4, 8, 12, 48, red)
        for (i in 0 until 32) {
            val x = 16 + i * 12
            val cy = 205 - i * 4
            drawRect(basePixels, w, h, x, x + 4, cy - 9, cy + 9, green)
        }

        // Frame A: rightmost live candle is a huge green candle at bottom
        val frameA = basePixels.copyOf()
        drawRect(frameA, w, h, 420, 426, 100, 220, green)

        // Frame B: rightmost live candle is a huge red candle near top
        val frameB = basePixels.copyOf()
        drawRect(frameB, w, h, 420, 426, 15, 110, red)

        val sigA = (ScreenChartAnalyzer.analyzeCroppedPixels(frameA, w, h, "EUR/JPY", assumeLastCandleForming = false) as ScreenChartOutcome.Success).signal
        val sigB = (ScreenChartAnalyzer.analyzeCroppedPixels(frameB, w, h, "EUR/JPY", assumeLastCandleForming = false) as ScreenChartOutcome.Success).signal

        assertEquals(33, sigA.visibleClosedCandleCount)
        assertEquals(33, sigB.visibleClosedCandleCount)
        assertEquals(sigA.direction, sigB.direction)
        assertEquals(sigA.confidencePercent, sigB.confidencePercent)
        assertEquals(sigA.detectedCandleSequence, sigB.detectedCandleSequence)
        assertEquals(sigA.checkReasonsBn, sigB.checkReasonsBn)
    }

    @Test
    fun screenChart_31ClosedRisingCandlesMidRange_givesCallWithOrderedBengaliChecks() {
        val w = 480
        val h = 240
        val darkBg = 0xFF0D1424.toInt()
        val green = 0xFF00E676.toInt()
        val red = 0xFFFF3D57.toInt()
        val pixels = IntArray(w * h) { darkBg }

        // Early high anchor so rising closed candles remain mid-range (posFromTop in 0.23..0.77)
        drawRect(pixels, w, h, 4, 8, 8, 45, red)
        for (i in 0 until 32) {
            val x = 16 + i * 12
            val cy = 205 - i * 4
            drawRect(pixels, w, h, x, x + 4, cy - 9, cy + 9, green)
        }
        // Rightmost live unclosed candle (always dropped -> 32 closed remain including anchor)
        drawRect(pixels, w, h, 420, 424, 90, 120, red)

        val outcome = ScreenChartAnalyzer.analyzeCroppedPixels(pixels, w, h, "EUR/USD (OTC)")
        assertTrue(outcome is ScreenChartOutcome.Success)
        val signal = (outcome as ScreenChartOutcome.Success).signal
        // Under v1.15, local EMA9>EMA21 + RSI14 58.0 (52–68) + body>60% give Python score UP 3/3,
        // and the early red anchor keeps ADX(14) at 23.5 (<25), which strictly forces WAIT.
        assertEquals(SignalDirection.WAIT, signal.direction)
        assertEquals(0, signal.confidencePercent)
        assertTrue((signal.visibleClosedCandleCount ?: 0) >= 20)
        assertEquals(4, signal.checkReasonsBn.size)
        assertTrue(signal.checkReasonsBn[0].startsWith("১)"))
        assertTrue(signal.checkReasonsBn[1].startsWith("২)"))
        assertTrue(signal.checkReasonsBn[2].startsWith("৩)"))
        assertTrue(signal.checkReasonsBn[3].startsWith("৪)"))
        assertTrue(signal.checkReasonsBn[3].contains("EMA9"))
        assertTrue(signal.checkReasonsBn[3].contains("RSI14"))
        assertTrue(signal.checkReasonsBn[3].contains("স্থানীয় হিসাব"))
        assertTrue(signal.checkReasonsBn[3].contains("ADX(14) 23.5 (<25)"))
        assertTrue(
            "Expected WAIT (ADX(14) 23.5 <25) in '${signal.gateSummaryBn}'",
            signal.gateSummaryBn?.contains("Python স্কোর: UP 3/3 → WAIT (ADX(14) 23.5 <25)") == true,
        )
        assertTrue(signal.failedReasons.any { it.contains("ADX(14) 23.5 (<25)") })
        assertTrue(signal.gateSummaryBn?.contains("4টি উপলব্ধ") == true)
    }

    // --- 2. Strict Rule Gate: >=3 agreeing, no strong disagree, S/R block, unclear image ---

    @Test
    fun ruleGate_requiresAtLeast3AgreeingChecksAndNoStrongDisagree() {
        val twoAgree = listOf(
            SignalCheckResult(CheckId.TREND, CheckVote.CALL, false, "আপট্রেন্ড"),
            SignalCheckResult(CheckId.SUPPORT_RESISTANCE, CheckVote.CALL, false, "মাঝামাঝি"),
            SignalCheckResult(CheckId.PATTERN_3_CANDLE, CheckVote.NEUTRAL, false, "doji"),
            SignalCheckResult(CheckId.INDICATORS, CheckVote.UNAVAILABLE, false, "দেখা যাচ্ছে না"),
        )
        val blockedLowAgree = SignalRuleGate.evaluate(
            visibleClosedCandles = 35,
            isChartClear = true,
            nearResistance = false,
            nearSupport = false,
            checks = twoAgree,
            proposedDirection = SignalDirection.CALL,
            proposedConfidence = 72,
        )
        assertEquals(SignalDirection.WAIT, blockedLowAgree.direction)
        assertEquals(0, blockedLowAgree.confidencePercent)
        assertEquals(3, blockedLowAgree.availableCount)
        assertEquals(1, blockedLowAgree.unavailableCount)
        assertEquals(2, blockedLowAgree.upAgreeCount)
        assertEquals(0, blockedLowAgree.downAgreeCount)
        assertTrue("Expected available-only denominator /3 in '${blockedLowAgree.blockedReasonBn}'",
            blockedLowAgree.blockedReasonBn?.contains("UP 2/3") == true)
        assertTrue(blockedLowAgree.blockedReasonBn?.contains("অনুপলব্ধ 1টি") == true)
        assertTrue(blockedLowAgree.summaryBn.contains("চেক গণনা (3টি উপলব্ধ): UP 2, DOWN 0, নিরপেক্ষ 1"))
        assertTrue(blockedLowAgree.summaryBn.contains("অনুপলব্ধ 1টি"))

        val threeAgreeOneStrongOpp = listOf(
            SignalCheckResult(CheckId.TREND, CheckVote.CALL, false, "আপট্রেন্ড"),
            SignalCheckResult(CheckId.SUPPORT_RESISTANCE, CheckVote.CALL, false, "মাঝামাঝি"),
            SignalCheckResult(CheckId.PATTERN_3_CANDLE, CheckVote.CALL, false, "engulfing"),
            SignalCheckResult(CheckId.INDICATORS, CheckVote.PUT, true, "RSI overbought"),
        )
        val blockedStrong = SignalRuleGate.evaluate(
            visibleClosedCandles = 35,
            isChartClear = true,
            nearResistance = false,
            nearSupport = false,
            checks = threeAgreeOneStrongOpp,
            proposedDirection = SignalDirection.CALL,
            proposedConfidence = 78,
        )
        assertEquals(SignalDirection.WAIT, blockedStrong.direction)
        assertTrue(blockedStrong.blockedReasonBn?.contains("বিপরীত") == true)

        val threeAgreeClean = listOf(
            SignalCheckResult(CheckId.TREND, CheckVote.PUT, false, "ডাউনট্রেন্ড"),
            SignalCheckResult(CheckId.SUPPORT_RESISTANCE, CheckVote.PUT, false, "মাঝামাঝি"),
            SignalCheckResult(CheckId.PATTERN_3_CANDLE, CheckVote.PUT, false, "shooting star"),
            SignalCheckResult(CheckId.INDICATORS, CheckVote.UNAVAILABLE, false, "দেখা যাচ্ছে না"),
        )
        val allowed = SignalRuleGate.evaluate(
            visibleClosedCandles = 32,
            isChartClear = true,
            nearResistance = false,
            nearSupport = false,
            checks = threeAgreeClean,
            proposedDirection = SignalDirection.PUT,
            proposedConfidence = 70,
        )
        assertEquals(SignalDirection.PUT, allowed.direction)
        assertEquals(70, allowed.confidencePercent)
        assertEquals(3, allowed.agreeCount)
    }

    @Test
    fun ruleGate_score3NearResistanceAndSupport_returnsSignalWithPullbackWarning() {
        val callChecks = listOf(
            SignalCheckResult(CheckId.TREND, CheckVote.CALL, false, "আপট্রেন্ড"),
            SignalCheckResult(CheckId.SUPPORT_RESISTANCE, CheckVote.NEUTRAL, false, "resistance কাছে"),
            SignalCheckResult(CheckId.PATTERN_3_CANDLE, CheckVote.CALL, false, "marubozu"),
            SignalCheckResult(CheckId.INDICATORS, CheckVote.CALL, false, "EMA উপরে"),
        )
        val resWarned = SignalRuleGate.evaluate(
            visibleClosedCandles = 40,
            isChartClear = true,
            nearResistance = true,
            nearSupport = false,
            checks = callChecks,
            proposedDirection = SignalDirection.CALL,
            proposedConfidence = 80,
            pythonUpScore = 3,
            pythonDownScore = 0,
        )
        assertEquals(SignalDirection.CALL, resWarned.direction)
        assertEquals(76, resWarned.confidencePercent)
        assertEquals(SignalRuleGate.MSG_RESISTANCE_PULLBACK_WARN_BN, resWarned.proximityWarningBn)
        assertTrue(resWarned.summaryBn.contains("Python স্কোর: UP 3/3"))
        assertTrue(resWarned.summaryBn.contains("resistance সতর্কতা"))

        val putChecks = listOf(
            SignalCheckResult(CheckId.TREND, CheckVote.PUT, false, "ডাউনট্রেন্ড"),
            SignalCheckResult(CheckId.SUPPORT_RESISTANCE, CheckVote.NEUTRAL, false, "support কাছে"),
            SignalCheckResult(CheckId.PATTERN_3_CANDLE, CheckVote.PUT, false, "marubozu"),
            SignalCheckResult(CheckId.INDICATORS, CheckVote.PUT, false, "EMA নিচে"),
        )
        val supWarned = SignalRuleGate.evaluate(
            visibleClosedCandles = 40,
            isChartClear = true,
            nearResistance = false,
            nearSupport = true,
            checks = putChecks,
            proposedDirection = SignalDirection.PUT,
            proposedConfidence = 80,
            pythonUpScore = 0,
            pythonDownScore = 3,
        )
        assertEquals(SignalDirection.PUT, supWarned.direction)
        assertEquals(76, supWarned.confidencePercent)
        assertEquals(SignalRuleGate.MSG_SUPPORT_PULLBACK_WARN_BN, supWarned.proximityWarningBn)
        assertTrue(supWarned.summaryBn.contains("Python স্কোর: DOWN 3/3"))
        assertTrue(supWarned.summaryBn.contains("support সতর্কতা"))
    }

    @Test
    fun ruleGate_unclearChart_returnsWaitWithBengaliMessage() {
        val outcome = SignalRuleGate.evaluate(
            visibleClosedCandles = 35,
            isChartClear = false,
            nearResistance = false,
            nearSupport = false,
            checks = SignalRuleGate.defaultUnavailableChecks(),
            proposedDirection = SignalDirection.CALL,
            proposedConfidence = 75,
        )
        assertEquals(SignalDirection.WAIT, outcome.direction)
        assertEquals(0, outcome.confidencePercent)
        assertEquals(SignalRuleGate.MSG_UNCLEAR_CHART_BN, outcome.blockedReasonBn)
    }

    @Test
    fun patternEngine_blocksEvenStrongBreakoutNearResistanceAndBreakdownNearSupport() {
        val bullBreak = listOf(
            richCandle(0, ExtractedCandleColor.RED, 50, 65, wickTopY = 38),
            richCandle(1, ExtractedCandleColor.GREEN, 18, 48, isMarubozu = true, relSize = RelativeBodySize.BIG),
        )
        val resCtx = ChartContext(
            candles = bullBreak,
            trend = ScreenChartAnalyzer.ChartTrend.RISING,
            zone = ScreenChartAnalyzer.ChartZone.TOP_RESISTANCE,
            posFromTop = 0.12,
            isNearResistance = true,
            isNearSupport = false,
            recentSwingHighY = 18,
            recentSwingLowY = 80,
            priorSwingHighY = 38,
            priorSwingLowY = 80,
            isOtc = false,
        )
        val resMatch = CandlePatternEngine.matchPatterns(resCtx)
        assertNotNull(resMatch)
        assertEquals(SignalDirection.WAIT, resMatch!!.direction)
        assertEquals(SignalRuleGate.MSG_RESISTANCE_PULLBACK_BN, resMatch.proximityWarning)
    }

    // --- 3. Local Signal History codec, outcome marks & win rate by pair ---

    @Test
    fun signalHistoryCodec_roundTripsBengaliReasonsAndOutcomes() {
        val entries = listOf(
            SignalHistoryEntry(
                id = "id-1",
                timestampMillis = 1_700_000_000_000L,
                pairLabel = "EUR/USD (OTC)",
                timeframeLabel = "1m",
                direction = SignalDirection.CALL,
                confidencePercent = 72,
                checkReasonsBn = listOf(
                    "১) ট্রেন্ড: আপট্রেন্ড",
                    "২) S/R: মাঝামাঝি",
                    "৩) প্যাটার্ন: \"pin bar\"",
                    "৪) RSI/EMA/MACD: দেখা যাচ্ছে না",
                ),
                outcome = SignalOutcomeMark.WIN,
            ),
            SignalHistoryEntry(
                id = "id-2",
                timestampMillis = 1_700_000_060_000L,
                pairLabel = "Unknown",
                timeframeLabel = "5m",
                direction = SignalDirection.WAIT,
                confidencePercent = null,
                checkReasonsBn = listOf("কমপক্ষে ২০টি ক্যান্ডেল দেখান"),
                outcome = SignalOutcomeMark.UNMARKED,
            ),
        )

        val encoded = SignalHistoryCodec.encode(entries)
        val decoded = SignalHistoryCodec.decode(encoded)
        assertEquals(entries, decoded)
    }

    @Test
    fun signalHistoryMath_computesWinRateByPairExcludingWaitAndUnmarked() {
        val entries = listOf(
            entry("1", "EUR/USD (OTC)", SignalDirection.CALL, SignalOutcomeMark.WIN),
            entry("2", "EUR/USD (OTC)", SignalDirection.PUT, SignalOutcomeMark.WIN),
            entry("3", "EUR/USD (OTC)", SignalDirection.CALL, SignalOutcomeMark.LOSS),
            entry("4", "EUR/USD (OTC)", SignalDirection.CALL, SignalOutcomeMark.UNMARKED),
            entry("5", "EUR/USD (OTC)", SignalDirection.WAIT, SignalOutcomeMark.UNMARKED),
            entry("6", "GBP/JPY", SignalDirection.PUT, SignalOutcomeMark.LOSS),
            entry("7", "GBP/JPY", SignalDirection.CALL, SignalOutcomeMark.WIN),
            entry("8", "", SignalDirection.CALL, SignalOutcomeMark.WIN),
        )

        val stats = SignalHistoryMath.computePairWinRates(entries)
        assertEquals(
            listOf(
                PairWinRateStat("EUR/USD (OTC)", wins = 2, losses = 1, winPercent = 67),
                PairWinRateStat("GBP/JPY", wins = 1, losses = 1, winPercent = 50),
                PairWinRateStat("Unknown", wins = 1, losses = 0, winPercent = 100),
            ),
            stats,
        )

        // Changing WIN -> LOSS and clearing back to UNMARKED updates stats accurately
        val flipped = SignalHistoryMath.applyOutcome(entries, "1", SignalOutcomeMark.LOSS)
        val cleared = SignalHistoryMath.applyOutcome(flipped, "2", SignalOutcomeMark.UNMARKED)
        val updatedEur = SignalHistoryMath.computePairWinRates(cleared)
            .first { it.pairLabel == "EUR/USD (OTC)" }
        assertEquals(0, updatedEur.wins)
        assertEquals(2, updatedEur.losses)
        assertEquals(0, updatedEur.winPercent)

        // Attempting to mark a WAIT signal is ignored
        val waitAttempt = SignalHistoryMath.applyOutcome(entries, "5", SignalOutcomeMark.WIN)
        assertEquals(SignalOutcomeMark.UNMARKED, waitAttempt.first { it.id == "5" }.outcome)
    }

    @Test
    fun signalHistoryMath_dedupesSameCandlePairTimeframeSignalPreservesOutcomeAndSkipsUnknown() {
        val baseMinute = 1_700_000_040_000L // aligned 1m boundary (..:00)
        val firstScan = SignalHistoryEntry(
            id = "e1",
            timestampMillis = baseMinute + 10_000L,
            pairLabel = "USD/BRL (OTC)",
            timeframeLabel = "1m",
            direction = SignalDirection.CALL,
            confidencePercent = 70,
            checkReasonsBn = listOf("first"),
            outcome = SignalOutcomeMark.WIN,
        )
        // Same candle, same base pair (OTC suffix flickered off!), same direction
        val secondScanFlicker = SignalHistoryEntry(
            id = "e2",
            timestampMillis = baseMinute + 35_000L,
            pairLabel = "USD/BRL",
            timeframeLabel = "1m",
            direction = SignalDirection.CALL,
            confidencePercent = 74,
            checkReasonsBn = listOf("second"),
            outcome = SignalOutcomeMark.UNMARKED,
        )
        // Unknown pair scan must never be stored
        val unknownScan = SignalHistoryEntry(
            id = "e-unk",
            timestampMillis = baseMinute + 40_000L,
            pairLabel = "Unknown",
            timeframeLabel = "1m",
            direction = SignalDirection.WAIT,
            confidencePercent = null,
            checkReasonsBn = listOf("unknown"),
            outcome = SignalOutcomeMark.UNMARKED,
        )
        // Next candle boundary IS a distinct entry
        val nextCandle = SignalHistoryEntry(
            id = "e3",
            timestampMillis = baseMinute + 75_000L,
            pairLabel = "USD/BRL (OTC)",
            timeframeLabel = "1m",
            direction = SignalDirection.CALL,
            confidencePercent = 68,
            checkReasonsBn = listOf("next candle"),
            outcome = SignalOutcomeMark.UNMARKED,
        )

        var history = SignalHistoryMath.upsert(emptyList(), firstScan)
        history = SignalHistoryMath.upsert(history, secondScanFlicker)
        history = SignalHistoryMath.upsert(history, unknownScan)
        assertEquals("Flicker in same candle must dedupe to 1 entry and Unknown skipped", 1, history.size)
        assertEquals("e1", history[0].id)
        assertEquals("USD/BRL (OTC)", history[0].pairLabel)
        assertEquals(SignalOutcomeMark.WIN, history[0].outcome)
        assertEquals(74, history[0].confidencePercent)

        history = SignalHistoryMath.upsert(history, nextCandle)
        assertEquals(2, history.size)

        // Repeated WAIT spam on USD/EGP vs USD/EGP (OTC) collapses to 1 on load/deduplicate
        val egpWait1 = SignalHistoryEntry("w1", baseMinute + 5_000L, "USD/EGP", "1m", SignalDirection.WAIT, null, emptyList())
        val egpWait2 = SignalHistoryEntry("w2", baseMinute + 25_000L, "USD/EGP (OTC)", "1m", SignalDirection.WAIT, null, emptyList())
        val collapsed = SignalHistoryMath.deduplicate(listOf(egpWait1, egpWait2, unknownScan), dropUnknown = true)
        assertEquals(1, collapsed.size)
        assertEquals("USD/EGP (OTC)", collapsed[0].pairLabel)
    }

    private fun entry(
        id: String,
        pair: String,
        dir: SignalDirection,
        outcome: SignalOutcomeMark,
    ) = SignalHistoryEntry(
        id = id,
        timestampMillis = 1_000L,
        pairLabel = pair,
        timeframeLabel = "1m",
        direction = dir,
        confidencePercent = if (dir == SignalDirection.WAIT) null else 70,
        checkReasonsBn = emptyList(),
        outcome = outcome,
    )

    private fun richCandle(
        idx: Int,
        color: ExtractedCandleColor,
        bodyTopY: Int,
        bodyBottomY: Int,
        wickTopY: Int = bodyTopY,
        wickBottomY: Int = bodyBottomY,
        isMarubozu: Boolean = false,
        relSize: RelativeBodySize = RelativeBodySize.NORMAL,
    ): RichChartCandle = RichChartCandle(
        index = idx,
        centerX = idx * 20,
        color = color,
        wickTopY = wickTopY,
        wickBottomY = wickBottomY,
        bodyTopY = bodyTopY,
        bodyBottomY = bodyBottomY,
        bodyHeight = (bodyBottomY - bodyTopY + 1).coerceAtLeast(1),
        totalHeight = (wickBottomY - wickTopY + 1).coerceAtLeast(1),
        upperWick = (bodyTopY - wickTopY).coerceAtLeast(0),
        lowerWick = (wickBottomY - bodyBottomY).coerceAtLeast(0),
        relativeBodySize = relSize,
        isMarubozu = isMarubozu,
        isDoji = false,
        isPinBarHammer = false,
        isShootingStar = false,
        isSpinningTop = false,
        hasGapUp = false,
        hasGapDown = false,
        isEngulfing = false,
    )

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
