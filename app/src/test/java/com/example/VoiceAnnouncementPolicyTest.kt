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

    private fun makeSignal(
        direction: SignalDirection,
        confidence: Int,
        pair: String = "EUR/JPY",
        seq: String = "G G R",
        pattern: String? = "None matched",
        source: AnalysisSource = AnalysisSource.SCREEN_ANALYSIS,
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
        )
    }
}
