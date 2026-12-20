package com.example

import com.example.domain.VoiceAnnouncementPolicy
import com.example.model.AnalysisSource
import com.example.model.SignalDirection
import com.example.model.SignalResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceAnnouncementPolicyTest {

    @Test
    fun firstCallAndPut_speakUpAndDownWithConfidence() {
        val policy = VoiceAnnouncementPolicy()
        assertEquals(
            "UP, 72 percent",
            policy.evaluate(makeSignal(SignalDirection.CALL, 72), nowMillis = 1_000L),
        )

        policy.reset()
        assertEquals(
            "DOWN, 68 percent",
            policy.evaluate(makeSignal(SignalDirection.PUT, 68), nowMillis = 2_000L),
        )
    }

    @Test
    fun sameDirectionWithinCooldown_staysSilentEvenIfSetupChanges() {
        val policy = VoiceAnnouncementPolicy(repeatCooldownMs = 60_000L)
        assertEquals(
            "UP, 70 percent",
            policy.evaluate(makeSignal(SignalDirection.CALL, 70, seq = "G G G"), nowMillis = 0L),
        )
        assertNull(
            policy.evaluate(
                makeSignal(SignalDirection.CALL, 82, pair = "GBP/USD", seq = "R G G G"),
                nowMillis = 59_999L,
            ),
        )
    }

    @Test
    fun sameDirectionAfterCooldown_speaksOnlyOnClearlyNewSetup() {
        val policy = VoiceAnnouncementPolicy(repeatCooldownMs = 60_000L)
        assertEquals(
            "UP, 70 percent",
            policy.evaluate(makeSignal(SignalDirection.CALL, 70, seq = "G G G"), nowMillis = 0L),
        )
        // Identical setup after 60s -> stay silent
        assertNull(
            policy.evaluate(makeSignal(SignalDirection.CALL, 70, seq = "G G G"), nowMillis = 65_000L),
        )
        // Clearly new candle sequence after 60s -> speak
        assertEquals(
            "UP, 74 percent",
            policy.evaluate(makeSignal(SignalDirection.CALL, 74, seq = "R G G G"), nowMillis = 66_000L),
        )
        // Another 60s later with >=6% confidence shift -> speak
        assertEquals(
            "UP, 64 percent",
            policy.evaluate(makeSignal(SignalDirection.CALL, 64, seq = "R G G G"), nowMillis = 127_000L),
        )
    }

    @Test
    fun directionChange_speaksImmediatelyWithoutWaitingForCooldown() {
        val policy = VoiceAnnouncementPolicy(repeatCooldownMs = 60_000L)
        assertEquals(
            "UP, 72 percent",
            policy.evaluate(makeSignal(SignalDirection.CALL, 72), nowMillis = 10_000L),
        )
        assertEquals(
            "DOWN, 66 percent",
            policy.evaluate(makeSignal(SignalDirection.PUT, 66), nowMillis = 15_000L),
        )
    }

    @Test
    fun waitSignal_silentInitiallyAndSpokenOnlyOnceOnTransition() {
        val policy = VoiceAnnouncementPolicy(repeatCooldownMs = 60_000L)
        // Initial WAIT stays silent
        assertNull(policy.evaluate(makeSignal(SignalDirection.WAIT, 42), nowMillis = 0L))
        assertNull(policy.evaluate(makeSignal(SignalDirection.WAIT, 44), nowMillis = 70_000L))

        // First actionable signal speaks
        assertEquals(
            "UP, 71 percent",
            policy.evaluate(makeSignal(SignalDirection.CALL, 71), nowMillis = 75_000L),
        )
        // Changing from CALL to WAIT speaks WAIT once
        assertEquals(
            "WAIT",
            policy.evaluate(makeSignal(SignalDirection.WAIT, 44), nowMillis = 80_000L),
        )
        // Repeating WAIT stays silent even after cooldown
        assertNull(policy.evaluate(makeSignal(SignalDirection.WAIT, 42), nowMillis = 200_000L))
        // Returning to PUT speaks immediately
        assertEquals(
            "DOWN, 69 percent",
            policy.evaluate(makeSignal(SignalDirection.PUT, 69), nowMillis = 205_000L),
        )
    }

    @Test
    fun unavailableSignal_isIgnored() {
        val policy = VoiceAnnouncementPolicy()
        assertNull(
            policy.evaluate(
                makeSignal(SignalDirection.WAIT, 0, source = AnalysisSource.UNAVAILABLE),
                nowMillis = 1_000L,
            ),
        )
    }

    @Test
    fun reset_allowsAnnouncingNextSignalAgain() {
        val policy = VoiceAnnouncementPolicy(repeatCooldownMs = 60_000L)
        assertEquals(
            "UP, 72 percent",
            policy.evaluate(makeSignal(SignalDirection.CALL, 72), nowMillis = 0L),
        )
        assertNull(policy.evaluate(makeSignal(SignalDirection.CALL, 72), nowMillis = 5_000L))
        policy.reset()
        assertEquals(
            "UP, 72 percent",
            policy.evaluate(makeSignal(SignalDirection.CALL, 72), nowMillis = 6_000L),
        )
    }

    @Test
    fun directionalSpeech_appendsShortReasonWhenPresent() {
        val policy = VoiceAnnouncementPolicy()
        assertEquals(
            "UP, 72 percent, buy momentum strong",
            policy.evaluate(
                makeSignal(SignalDirection.CALL, 72, shortReason = "buy momentum strong"),
                nowMillis = 1_000L,
            ),
        )
        assertEquals(
            "DOWN, 69 percent, sell momentum strong",
            policy.evaluate(
                makeSignal(SignalDirection.PUT, 69, shortReason = "sell momentum strong"),
                nowMillis = 20_000L,
            ),
        )
    }

    @Test
    fun rapidNoisyDirectionFlip_isSuppressedWhileClearShiftSpeaks() {
        val policy = VoiceAnnouncementPolicy(
            repeatCooldownMs = 60_000L,
            directionFlipDebounceMs = 10_000L,
        )
        assertEquals(
            "UP, 70 percent, trend up",
            policy.evaluate(
                makeSignal(SignalDirection.CALL, 70, shortReason = "trend up"),
                nowMillis = 10_000L,
            ),
        )
        // Low-confidence flip within 10s -> suppressed
        assertNull(
            policy.evaluate(
                makeSignal(SignalDirection.PUT, 54, shortReason = "trend down"),
                nowMillis = 15_000L,
            ),
        )
        // Fighting-reason flip within 10s -> suppressed even with >= 56%
        assertNull(
            policy.evaluate(
                makeSignal(SignalDirection.PUT, 60, shortReason = "buyers sellers fighting"),
                nowMillis = 17_000L,
            ),
        )
        // Clear momentum shift (>= 56%, not fighting) within 10s -> speaks immediately
        assertEquals(
            "DOWN, 64 percent, sell momentum strong",
            policy.evaluate(
                makeSignal(SignalDirection.PUT, 64, shortReason = "sell momentum strong"),
                nowMillis = 18_000L,
            ),
        )
    }

    @Test
    fun scheduledCandle_deduplicatesWithinSameMinuteAndSpeaksNextMinute() {
        val policy = VoiceAnnouncementPolicy(repeatCooldownMs = 60_000L)
        val min1 = 1_000L
        val min2 = 1_001L

        // Fires at 1000:50.100
        assertEquals(
            "UP, 72 percent, buy momentum strong",
            policy.evaluateScheduledCandle(
                makeSignal(SignalDirection.CALL, 72, shortReason = "buy momentum strong"),
                minuteIndex = min1,
                nowMillis = min1 * 60_000L + 50_100L,
            ),
        )
        // Re-entry in same minute MUST stay silent
        assertNull(
            policy.evaluateScheduledCandle(
                makeSignal(SignalDirection.PUT, 75, shortReason = "sell momentum strong"),
                minuteIndex = min1,
                nowMillis = min1 * 60_000L + 50_500L,
            ),
        )
        // Next minute at 1001:50.020 (59.92s later, same CALL direction) -> MUST still speak once
        assertEquals(
            "UP, 70 percent, trend up",
            policy.evaluateScheduledCandle(
                makeSignal(SignalDirection.CALL, 70, shortReason = "trend up"),
                minuteIndex = min2,
                nowMillis = min2 * 60_000L + 50_020L,
            ),
        )
        // Transition to WAIT speaks WAIT once, repeated WAIT stays silent
        assertEquals(
            "WAIT",
            policy.evaluateScheduledCandle(
                makeSignal(SignalDirection.WAIT, 44, shortReason = "buyers sellers fighting"),
                minuteIndex = min2 + 1L,
                nowMillis = (min2 + 1L) * 60_000L + 50_000L,
            ),
        )
        assertNull(
            policy.evaluateScheduledCandle(
                makeSignal(SignalDirection.WAIT, 42, shortReason = "choppy market"),
                minuteIndex = min2 + 2L,
                nowMillis = (min2 + 2L) * 60_000L + 50_000L,
            ),
        )
    }

    @Test
    fun scheduledCandle_deduplicatesByPeriodKeyAndSameMinuteAcrossTimeframes() {
        val policy = VoiceAnnouncementPolicy()
        val p1 = 1_000L * 60_000L
        // Fires for 2m candle at minute 1001 (:50)
        assertEquals(
            "UP, 74 percent, buy momentum strong",
            policy.evaluateScheduledCandle(
                makeSignal(SignalDirection.CALL, 74, shortReason = "buy momentum strong"),
                minuteIndex = 1_001L,
                nowMillis = p1 + 110_000L,
                periodKey = "2m:$p1",
            ),
        )
        // Switching to 1m in the exact same minute 1001 MUST NOT speak again
        assertNull(
            policy.evaluateScheduledCandle(
                makeSignal(SignalDirection.PUT, 70, shortReason = "sell momentum strong"),
                minuteIndex = 1_001L,
                nowMillis = p1 + 110_300L,
                periodKey = "1m:${p1 + 60_000L}",
            ),
        )
        // Next 2m candle period at minute 1003 (:50) speaks normally
        assertEquals(
            "UP, 71 percent, trend up",
            policy.evaluateScheduledCandle(
                makeSignal(SignalDirection.CALL, 71, shortReason = "trend up"),
                minuteIndex = 1_003L,
                nowMillis = p1 + 230_000L,
                periodKey = "2m:${p1 + 120_000L}",
            ),
        )
    }

    private fun makeSignal(
        direction: SignalDirection,
        confidence: Int,
        pair: String = "EUR/JPY",
        seq: String = "G G R",
        pattern: String? = "None matched",
        source: AnalysisSource = AnalysisSource.SCREEN_ANALYSIS,
        shortReason: String? = null,
    ): SignalResult {
        return SignalResult(
            detectedPairLabel = pair,
            direction = direction,
            confidencePercent = confidence,
            signalTimeMillis = 1000L,
            enterAtMillis = 60_000L,
            endsAtMillis = 120_000L,
            isLiveData = source == AnalysisSource.LIVE_DATA,
            lastCandleTimeSec = null,
            lastCandlePrice = null,
            reasons = emptyList(),
            failedReasons = emptyList(),
            source = source,
            detectedCandleSequence = seq,
            matchedPatternName = pattern,
            shortReason = shortReason,
        )
    }
}
