package com.example

import com.example.data.GeminiVisionClient
import com.example.data.PairWinRateStat
import com.example.data.SignalHistoryCodec
import com.example.data.SignalHistoryEntry
import com.example.data.SignalHistoryMath
import com.example.data.SignalOutcomeMark
import com.example.domain.CandlePatternEngine
import com.example.domain.ChartContext
import com.example.domain.ExtractedCandleColor
import com.example.domain.GeminiJsonParser
import com.example.domain.GeminiOpinion
import com.example.domain.GeminiSignalCombiner
import com.example.domain.RelativeBodySize
import com.example.domain.RichChartCandle
import com.example.domain.ScreenChartAnalyzer
import com.example.domain.ScreenChartOutcome
import com.example.domain.SignalRuleGate
import com.example.model.AnalysisSource
import com.example.model.CandleTimeframe
import com.example.model.CheckId
import com.example.model.CheckVote
import com.example.model.SignalCheckResult
import com.example.model.SignalDirection
import com.example.model.SignalResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertEquals(SignalDirection.CALL, signal.direction)
        assertTrue(signal.confidencePercent in 50..85)
        assertTrue(signal.failedReasons.none { it.contains("২০টি ক্যান্ডেল") })
        assertEquals(4, signal.checkReasonsBn.size)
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
        assertEquals(SignalDirection.CALL, signal.direction)
        assertTrue(signal.confidencePercent in 50..85)
        assertTrue((signal.visibleClosedCandleCount ?: 0) >= 20)
        assertEquals(4, signal.checkReasonsBn.size)
        assertTrue(signal.checkReasonsBn[0].startsWith("১)"))
        assertTrue(signal.checkReasonsBn[1].startsWith("২)"))
        assertTrue(signal.checkReasonsBn[2].startsWith("৩)"))
        assertTrue(signal.checkReasonsBn[3].startsWith("৪)"))
        assertTrue(signal.checkReasonsBn[3].contains("দেখা যাচ্ছে না"))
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
    fun ruleGate_strictlyBlocksCallNearResistanceAndPutNearSupport() {
        val callChecks = listOf(
            SignalCheckResult(CheckId.TREND, CheckVote.CALL, false, "আপট্রেন্ড"),
            SignalCheckResult(CheckId.SUPPORT_RESISTANCE, CheckVote.CALL, false, "resistance কাছে"),
            SignalCheckResult(CheckId.PATTERN_3_CANDLE, CheckVote.CALL, false, "marubozu"),
            SignalCheckResult(CheckId.INDICATORS, CheckVote.CALL, false, "EMA উপরে"),
        )
        val resBlocked = SignalRuleGate.evaluate(
            visibleClosedCandles = 40,
            isChartClear = true,
            nearResistance = true,
            nearSupport = false,
            checks = callChecks,
            proposedDirection = SignalDirection.CALL,
            proposedConfidence = 80,
        )
        assertEquals(SignalDirection.WAIT, resBlocked.direction)
        assertEquals(SignalRuleGate.MSG_RESISTANCE_PULLBACK_BN, resBlocked.proximityWarningBn)

        val putChecks = listOf(
            SignalCheckResult(CheckId.TREND, CheckVote.PUT, false, "ডাউনট্রেন্ড"),
            SignalCheckResult(CheckId.SUPPORT_RESISTANCE, CheckVote.PUT, false, "support কাছে"),
            SignalCheckResult(CheckId.PATTERN_3_CANDLE, CheckVote.PUT, false, "marubozu"),
            SignalCheckResult(CheckId.INDICATORS, CheckVote.PUT, false, "EMA নিচে"),
        )
        val supBlocked = SignalRuleGate.evaluate(
            visibleClosedCandles = 40,
            isChartClear = true,
            nearResistance = false,
            nearSupport = true,
            checks = putChecks,
            proposedDirection = SignalDirection.PUT,
            proposedConfidence = 80,
        )
        assertEquals(SignalDirection.WAIT, supBlocked.direction)
        assertEquals(SignalRuleGate.MSG_SUPPORT_PULLBACK_BN, supBlocked.proximityWarningBn)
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

    // --- 3. AI parser, prompt & combiner enforce v1.9 rules ---

    @Test
    fun aiPrompt_mentionsAllStrictV19Rules() {
        val prompt = GeminiVisionClient.buildPrompt(CandleTimeframe.M1)
        assertTrue(prompt.contains("20"))
        assertFalse(prompt.contains("30"))
        assertTrue(prompt.contains("unclosed"))
        assertTrue(prompt.contains("দেখা যাচ্ছে না"))
        assertTrue(prompt.contains("near_resistance"))
        assertTrue(prompt.contains("near_support"))
        assertTrue(prompt.contains("trend_reason_bn"))
        assertTrue(prompt.contains("sr_reason_bn"))
        assertTrue(prompt.contains("pattern_reason_bn"))
        assertTrue(prompt.contains("indicator_reason_bn"))
    }

    @Test
    fun aiParserAndCombiner_downgradeInvalidAiCallToWait() {
        // Case A: AI claims CALL even though candle_count < 20 -> downgraded to WAIT
        val fewJson = """
            {
              "direction":"CALL","confidence":80,"chart_clear":true,"candle_count":19,
              "near_resistance":false,"near_support":false,"pullback_warning":false,"reason":"up",
              "trend_vote":"CALL","trend_strong_disagree":false,"trend_reason_bn":"আপট্রেন্ড",
              "sr_vote":"CALL","sr_strong_disagree":false,"sr_reason_bn":"মাঝামাঝি",
              "pattern_vote":"CALL","pattern_strong_disagree":false,"pattern_reason_bn":"engulfing",
              "indicator_visible":false,"indicator_vote":"UNAVAILABLE","indicator_strong_disagree":false,"indicator_reason_bn":"দেখা যাচ্ছে না"
            }
        """.trimIndent()
        val fewOp = GeminiJsonParser.parseOpinion(fewJson)!!
        val localValid = makeScreenSignal(SignalDirection.CALL, 68, closedCount = 35)
        val combinedFew = GeminiSignalCombiner.combine(localValid, fewOp)
        assertEquals(SignalDirection.WAIT, combinedFew.direction)
        assertTrue(combinedFew.failedReasons.any { it.contains("২০টি ক্যান্ডেল") })

        // Case B: AI claims CALL but chart_clear = false -> WAIT
        val unclearOp = GeminiOpinion(
            direction = SignalDirection.CALL,
            confidencePercent = 82,
            reason = "blurry",
            pullbackWarning = false,
            chartClear = false,
            candleCount = 35,
        )
        val combinedUnclear = GeminiSignalCombiner.combine(localValid, unclearOp)
        assertEquals(SignalDirection.WAIT, combinedUnclear.direction)
        assertEquals(SignalRuleGate.MSG_UNCLEAR_CHART_BN, combinedUnclear.failedReasons.first())

        // Case C: AI claims CALL just below resistance -> WAIT + Bengali pullback warning
        val resOp = GeminiOpinion(
            direction = SignalDirection.CALL,
            confidencePercent = 82,
            reason = "strong push",
            pullbackWarning = true,
            chartClear = true,
            candleCount = 35,
            nearResistance = true,
        )
        val combinedRes = GeminiSignalCombiner.combine(localValid, resOp)
        assertEquals(SignalDirection.WAIT, combinedRes.direction)
        assertEquals(SignalRuleGate.MSG_RESISTANCE_PULLBACK_BN, combinedRes.proximityWarning)

        // Case D: AI claims CALL with invisible indicator -> indicator stays UNAVAILABLE ('দেখা যাচ্ছে না')
        val invIndJson = """
            {
              "direction":"CALL","confidence":72,"chart_clear":true,"candle_count":34,
              "near_resistance":false,"near_support":false,"pullback_warning":false,"reason":"clean trend",
              "trend_vote":"CALL","trend_strong_disagree":false,"trend_reason_bn":"আপট্রেন্ড",
              "sr_vote":"CALL","sr_strong_disagree":false,"sr_reason_bn":"মাঝামাঝি জোন",
              "pattern_vote":"CALL","pattern_strong_disagree":false,"pattern_reason_bn":"সবুজ ক্যান্ডেল",
              "indicator_visible":false,"indicator_vote":"CALL","indicator_strong_disagree":false,"indicator_reason_bn":"RSI 60"
            }
        """.trimIndent()
        val parsedInv = GeminiJsonParser.parseOpinion(invIndJson)!!
        assertFalse(parsedInv.indicatorVisible)
        assertEquals(CheckVote.UNAVAILABLE, parsedInv.checks[3].vote)
        assertEquals("দেখা যাচ্ছে না", parsedInv.checks[3].reasonBn)
    }

    // --- 4. Local Signal History codec, outcome marks & win rate by pair ---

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

    private fun makeScreenSignal(
        direction: SignalDirection,
        confidence: Int,
        closedCount: Int,
    ): SignalResult {
        val vote = if (direction == SignalDirection.CALL) CheckVote.CALL else CheckVote.PUT
        val checks = listOf(
            SignalCheckResult(CheckId.TREND, vote, false, "ট্রেন্ড"),
            SignalCheckResult(CheckId.SUPPORT_RESISTANCE, vote, false, "মাঝামাঝি"),
            SignalCheckResult(CheckId.PATTERN_3_CANDLE, vote, false, "প্যাটার্ন"),
            SignalCheckResult(CheckId.INDICATORS, CheckVote.UNAVAILABLE, false, "দেখা যাচ্ছে না"),
        )
        return SignalResult(
            detectedPairLabel = "EUR/USD",
            direction = direction,
            confidencePercent = confidence,
            signalTimeMillis = 1_000L,
            enterAtMillis = 60_000L,
            endsAtMillis = 120_000L,
            isLiveData = false,
            lastCandleTimeSec = null,
            lastCandlePrice = null,
            reasons = listOf("ok"),
            failedReasons = emptyList(),
            source = AnalysisSource.SCREEN_ANALYSIS,
            checkResults = checks,
            checkReasonsBn = checks.map { it.formatLineBn() },
            visibleClosedCandleCount = closedCount,
            isChartClear = true,
        )
    }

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
