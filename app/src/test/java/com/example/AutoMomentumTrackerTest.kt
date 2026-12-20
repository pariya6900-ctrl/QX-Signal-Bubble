package com.example

import com.example.domain.AutoMomentumTracker
import com.example.domain.LiveCandleSnapshot
import com.example.domain.MomentumAssessment
import com.example.domain.MomentumVerdict
import com.example.domain.ScreenChartAnalyzer.CandleColor
import com.example.model.AnalysisSource
import com.example.model.SignalDirection
import com.example.model.SignalResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoMomentumTrackerTest {

    @Test
    fun growingGreenFrames_detectBuyWinningAndReinforceOrShiftCall() {
        val tracker = AutoMomentumTracker()
        val f1 = snapshot(color = CandleColor.GREEN, body = 10, upper = 2, lower = 6, centerY = 200.0, timeMs = 1_000L)
        val f2 = snapshot(color = CandleColor.GREEN, body = 18, upper = 2, lower = 6, centerY = 192.0, timeMs = 6_000L)
        val f3 = snapshot(color = CandleColor.GREEN, body = 28, upper = 2, lower = 6, centerY = 182.0, timeMs = 11_000L)

        assertEquals(MomentumVerdict.NEUTRAL, tracker.recordAndAssess(f1).verdict)
        tracker.recordAndAssess(f2)
        val assessment = tracker.recordAndAssess(f3)

        assertEquals(MomentumVerdict.BUY_WINNING, assessment.verdict)
        assertEquals("buy momentum strong", assessment.shortReason)
        assertTrue(assessment.netScore >= AutoMomentumTracker.WIN_SCORE_THRESHOLD)

        val reinforced = tracker.applyToSignal(makeSignal(SignalDirection.CALL, 67), assessment)
        assertEquals(SignalDirection.CALL, reinforced.direction)
        assertEquals(72, reinforced.confidencePercent)
        assertEquals("buy momentum strong", reinforced.shortReason)

        val shifted = tracker.applyToSignal(makeSignal(SignalDirection.WAIT, 52), assessment)
        assertEquals(SignalDirection.CALL, shifted.direction)
        assertTrue(shifted.confidencePercent in 56..68)
        assertEquals("buy momentum strong", shifted.shortReason)
    }

    @Test
    fun growingRedFrames_detectSellWinningAndReinforceOrShiftPut() {
        val tracker = AutoMomentumTracker()
        val f1 = snapshot(color = CandleColor.RED, body = 10, upper = 6, lower = 2, centerY = 180.0, timeMs = 1_000L)
        val f2 = snapshot(color = CandleColor.RED, body = 18, upper = 6, lower = 2, centerY = 190.0, timeMs = 6_000L)
        val f3 = snapshot(color = CandleColor.RED, body = 28, upper = 6, lower = 2, centerY = 200.0, timeMs = 11_000L)

        tracker.recordAndAssess(f1)
        tracker.recordAndAssess(f2)
        val assessment = tracker.recordAndAssess(f3)

        assertEquals(MomentumVerdict.SELL_WINNING, assessment.verdict)
        assertEquals("sell momentum strong", assessment.shortReason)
        assertTrue(assessment.netScore <= -AutoMomentumTracker.WIN_SCORE_THRESHOLD)

        val reinforced = tracker.applyToSignal(makeSignal(SignalDirection.PUT, 66), assessment)
        assertEquals(SignalDirection.PUT, reinforced.direction)
        assertEquals(71, reinforced.confidencePercent)
        assertEquals("sell momentum strong", reinforced.shortReason)

        val shifted = tracker.applyToSignal(makeSignal(SignalDirection.CALL, 55), assessment)
        assertEquals(SignalDirection.PUT, shifted.direction)
        assertTrue(shifted.confidencePercent in 56..68)
        assertEquals("sell momentum strong", shifted.shortReason)
    }

    @Test
    fun rapidFlippingWithBothSideWicks_detectsFightBalancedAndLowersOrWaits() {
        val tracker = AutoMomentumTracker()
        val f1 = snapshot(color = CandleColor.GREEN, body = 10, upper = 10, lower = 10, centerY = 190.0, timeMs = 1_000L)
        val f2 = snapshot(color = CandleColor.RED, body = 10, upper = 10, lower = 10, centerY = 190.0, timeMs = 6_000L)
        val f3 = snapshot(color = CandleColor.GREEN, body = 10, upper = 10, lower = 10, centerY = 190.0, timeMs = 11_000L)
        val f4 = snapshot(color = CandleColor.RED, body = 10, upper = 10, lower = 10, centerY = 190.0, timeMs = 16_000L)

        tracker.recordAndAssess(f1)
        tracker.recordAndAssess(f2)
        val mildFight = tracker.recordAndAssess(f3)
        assertEquals(MomentumVerdict.FIGHT_BALANCED, mildFight.verdict)
        assertEquals("buyers sellers fighting", mildFight.shortReason)
        assertTrue(mildFight.hasBothSideWicks)

        // 2 flips lowers confidence without forcing WAIT when base confidence is strong
        val lowered = tracker.applyToSignal(makeSignal(SignalDirection.CALL, 68), mildFight)
        assertEquals(SignalDirection.CALL, lowered.direction)
        assertEquals(60, lowered.confidencePercent)
        assertEquals("buyers sellers fighting", lowered.shortReason)

        // 3 flips + double-sided wicks (severe chop) flips to WAIT 44%
        val severeFight = tracker.recordAndAssess(f4)
        assertEquals(MomentumVerdict.FIGHT_BALANCED, severeFight.verdict)
        assertEquals(3, severeFight.colorFlips)
        val waitSignal = tracker.applyToSignal(makeSignal(SignalDirection.PUT, 70), severeFight)
        assertEquals(SignalDirection.WAIT, waitSignal.direction)
        assertEquals(44, waitSignal.confidencePercent)
        assertEquals("buyers sellers fighting", waitSignal.shortReason)
    }

    @Test
    fun srBlockedWait_isPreservedEvenWhenBuyMomentumStrong() {
        val tracker = AutoMomentumTracker()
        val srWait = makeSignal(
            direction = SignalDirection.WAIT,
            confidence = 46,
            failedReasons = listOf("Near resistance without clear breakout"),
        )
        val buyAssessment = MomentumAssessment(
            verdict = MomentumVerdict.BUY_WINNING,
            netScore = 0.75,
            colorFlips = 0,
            hasBothSideWicks = false,
            shortReason = "buy momentum strong",
        )

        val result = tracker.applyToSignal(srWait, buyAssessment)
        assertEquals(SignalDirection.WAIT, result.direction)
        assertEquals(46, result.confidencePercent)
    }

    @Test
    fun pairSwitchAndStaleFrame_resetRollingHistory() {
        val tracker = AutoMomentumTracker()
        val f1 = snapshot(pair = "EUR/JPY", color = CandleColor.GREEN, body = 10, upper = 2, lower = 6, centerY = 200.0, timeMs = 1_000L)
        val f2 = snapshot(pair = "EUR/JPY", color = CandleColor.GREEN, body = 20, upper = 2, lower = 6, centerY = 188.0, timeMs = 6_000L)
        tracker.recordAndAssess(f1)
        assertEquals(MomentumVerdict.BUY_WINNING, tracker.recordAndAssess(f2).verdict)

        // Switching pairs resets history -> NEUTRAL
        val switchedPair = snapshot(pair = "GBP/USD", color = CandleColor.RED, body = 20, upper = 6, lower = 2, centerY = 210.0, timeMs = 11_000L)
        assertEquals(MomentumVerdict.NEUTRAL, tracker.recordAndAssess(switchedPair).verdict)

        // Adding another frame gives a verdict again
        val gbp2 = snapshot(pair = "GBP/USD", color = CandleColor.RED, body = 28, upper = 6, lower = 2, centerY = 220.0, timeMs = 16_000L)
        assertEquals(MomentumVerdict.SELL_WINNING, tracker.recordAndAssess(gbp2).verdict)

        // Stale jump (> 45s) resets history -> NEUTRAL
        val stale = snapshot(pair = "GBP/USD", color = CandleColor.RED, body = 30, upper = 6, lower = 2, centerY = 230.0, timeMs = 70_000L)
        assertEquals(MomentumVerdict.NEUTRAL, tracker.recordAndAssess(stale).verdict)
    }

    @Test
    fun deriveShortReason_returnsConciseChartReasons() {
        assertEquals(
            "rejection from resistance",
            AutoMomentumTracker.deriveShortReason(
                makeSignal(SignalDirection.PUT, 66, reasons = listOf("Clear rejection wick")),
            ),
        )
        assertEquals(
            "bounce from support",
            AutoMomentumTracker.deriveShortReason(
                makeSignal(SignalDirection.CALL, 66, reasons = listOf("Bounce off level")),
            ),
        )
        assertEquals(
            "resistance breakout",
            AutoMomentumTracker.deriveShortReason(
                makeSignal(SignalDirection.CALL, 72, reasons = listOf("Strong breakout candle")),
            ),
        )
        assertEquals(
            "support breakdown",
            AutoMomentumTracker.deriveShortReason(
                makeSignal(SignalDirection.PUT, 72, reasons = listOf("Clean breakdown close")),
            ),
        )
        assertEquals(
            "trend up",
            AutoMomentumTracker.deriveShortReason(
                makeSignal(SignalDirection.CALL, 64, zone = "Uptrend continuation"),
            ),
        )
        assertEquals(
            "trend down",
            AutoMomentumTracker.deriveShortReason(
                makeSignal(SignalDirection.PUT, 64, zone = "Downtrend channel"),
            ),
        )
    }

    private fun snapshot(
        pair: String = "EUR/JPY",
        color: CandleColor,
        body: Int,
        upper: Int,
        lower: Int,
        centerY: Double,
        timeMs: Long,
    ): LiveCandleSnapshot {
        val total = body + upper + lower
        val halfBody = body / 2
        return LiveCandleSnapshot(
            pairLabel = pair,
            color = color,
            bodyHeight = body,
            totalHeight = total,
            upperWick = upper,
            lowerWick = lower,
            bodyCenterY = centerY,
            wickTopY = (centerY - halfBody - upper).toInt(),
            wickBottomY = (centerY + halfBody + lower).toInt(),
            timestampMillis = timeMs,
        )
    }

    private fun makeSignal(
        direction: SignalDirection,
        confidence: Int,
        pair: String = "EUR/JPY",
        reasons: List<String> = emptyList(),
        failedReasons: List<String> = emptyList(),
        zone: String? = null,
    ): SignalResult {
        return SignalResult(
            detectedPairLabel = pair,
            direction = direction,
            confidencePercent = confidence,
            signalTimeMillis = 1_000L,
            enterAtMillis = 60_000L,
            endsAtMillis = 120_000L,
            isLiveData = false,
            lastCandleTimeSec = null,
            lastCandlePrice = null,
            reasons = reasons,
            failedReasons = failedReasons,
            source = AnalysisSource.SCREEN_ANALYSIS,
            chartZoneSummary = zone,
        )
    }
}
