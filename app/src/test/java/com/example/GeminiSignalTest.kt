package com.example

import com.example.data.GeminiSettingsStore
import com.example.domain.GeminiJsonParser
import com.example.domain.GeminiOpinion
import com.example.domain.GeminiSignalCombiner
import com.example.model.AnalysisSource
import com.example.model.SignalDirection
import com.example.model.SignalResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiSignalTest {

    private fun sampleSignal(
        direction: SignalDirection = SignalDirection.CALL,
        confidence: Int = 62,
        shortReason: String = "buy momentum strong",
        proximityWarning: String? = null,
    ) = SignalResult(
        detectedPairLabel = "EUR/USD (OTC)",
        direction = direction,
        confidencePercent = confidence,
        signalTimeMillis = 1_000_000L,
        enterAtMillis = 1_005_000L,
        endsAtMillis = 1_065_000L,
        expiryLabel = "1 minute",
        isLiveData = true,
        lastCandleTimeSec = 1_000L,
        lastCandlePrice = 1.0842,
        reasons = listOf("Closed candle bullish"),
        failedReasons = emptyList(),
        source = AnalysisSource.SCREEN_ANALYSIS,
        proximityWarning = proximityWarning,
        shortReason = shortReason,
    )

    // --- JSON Parser tests ---

    @Test
    fun parseOpinion_cleanJson_parsesAllFields() {
        val raw = """{"direction":"CALL","confidence":71,"reason":"strong bullish breakout","pullback_warning":false}"""
        val opinion = GeminiJsonParser.parseOpinion(raw, periodKey = "1m:60000", receivedAtMillis = 1234L)

        assertNotNull(opinion)
        assertEquals(SignalDirection.CALL, opinion!!.direction)
        assertEquals(71, opinion.confidencePercent)
        assertEquals("strong bullish breakout", opinion.reason)
        assertFalse(opinion.pullbackWarning)
        assertEquals("1m:60000", opinion.periodKey)
        assertEquals(1234L, opinion.receivedAtMillis)
    }

    @Test
    fun parseOpinion_codeFencedWithProseAndEscapedQuotes_parsesSafely() {
        val raw = """
            Here is my analysis:
            ```json
            {"direction": "down", "confidence": 66.6, "reason": "rejection from \"top\" wick", "pullback_warning": true}
            ```
            Good luck!
        """.trimIndent()
        val opinion = GeminiJsonParser.parseOpinion(raw)

        assertNotNull(opinion)
        assertEquals(SignalDirection.PUT, opinion!!.direction)
        assertEquals(67, opinion.confidencePercent)
        assertEquals("""rejection from "top" wick""", opinion.reason)
        assertTrue(opinion.pullbackWarning)
    }

    @Test
    fun parseOpinion_clampsConfidenceAndDefaultsMissingPullback() {
        val highRaw = """{"direction":"UP","confidence":140,"reason":"trend up"}"""
        val high = GeminiJsonParser.parseOpinion(highRaw)
        assertNotNull(high)
        assertEquals(SignalDirection.CALL, high!!.direction)
        assertEquals(85, high.confidencePercent)
        assertFalse(high.pullbackWarning)

        val lowRaw = """{"direction":"WAIT","confidence":-12,"reason":""}"""
        val low = GeminiJsonParser.parseOpinion(lowRaw)
        assertNotNull(low)
        assertEquals(SignalDirection.WAIT, low!!.direction)
        assertEquals(0, low.confidencePercent)
        assertEquals("chart setup", low.reason)
    }

    @Test
    fun parseOpinion_truncatesLongReasonAndRejectsMalformedPayloads() {
        val longReason = "a".repeat(120)
        val valid = GeminiJsonParser.parseOpinion(
            """{"direction":"PUT","confidence":60,"reason":"$longReason","pullback_warning":false}""",
        )
        assertNotNull(valid)
        assertEquals(64, valid!!.reason.length)

        assertNull(GeminiJsonParser.parseOpinion("not json at all"))
        assertNull(GeminiJsonParser.parseOpinion("""{"direction":"HOLD","confidence":60,"reason":"x"}"""))
        assertNull(GeminiJsonParser.parseOpinion("""{"direction":"CALL","confidence":"abc","reason":"x"}"""))
        assertNull(GeminiJsonParser.parseOpinion("""{"direction":"CALL","confidence":55"""))
        assertNull(GeminiJsonParser.parseOpinion(""))
    }

    // --- Signal Combiner tests ---

    @Test
    fun combine_agree_boostsConfidenceCappedAt85AndUsesGeminiReason() {
        val local = sampleSignal(direction = SignalDirection.CALL, confidence = 64, shortReason = "local up")
        val gemini = GeminiOpinion(
            direction = SignalDirection.CALL,
            confidencePercent = 72,
            reason = "clean breakout candle",
            pullbackWarning = false,
        )

        val combined = GeminiSignalCombiner.combine(local, gemini)
        assertEquals(SignalDirection.CALL, combined.direction)
        assertEquals(74, combined.confidencePercent) // max(64+6, avg(64,72)+6) = 74
        assertEquals("clean breakout candle", combined.shortReason)
        assertTrue(combined.reasons.first().contains("Gemini agrees"))

        val highLocal = sampleSignal(direction = SignalDirection.PUT, confidence = 82)
        val highGemini = GeminiOpinion(SignalDirection.PUT, 85, "strong sell push", false)
        assertEquals(85, GeminiSignalCombiner.combine(highLocal, highGemini).confidencePercent)
    }

    @Test
    fun combine_disagreeSmallGap_keepsLocalAndLowersConfidence() {
        val local = sampleSignal(direction = SignalDirection.CALL, confidence = 65, shortReason = "buy momentum strong")
        val gemini = GeminiOpinion(
            direction = SignalDirection.PUT,
            confidencePercent = 75, // gap = 10 < 25
            reason = "upper wick rejection",
            pullbackWarning = true,
        )

        val combined = GeminiSignalCombiner.combine(local, gemini)
        assertEquals(SignalDirection.CALL, combined.direction)
        assertEquals(55, combined.confidencePercent) // 65 - 10
        assertEquals("buy momentum strong", combined.shortReason)
        assertEquals(GeminiSignalCombiner.GEMINI_PULLBACK_WARNING, combined.proximityWarning)
        assertTrue(combined.failedReasons.first().contains("Gemini sees PUT 75%"))
    }

    @Test
    fun combine_disagreeLargeGap_overridesToGeminiDirection() {
        val local = sampleSignal(direction = SignalDirection.CALL, confidence = 55)
        val gemini = GeminiOpinion(
            direction = SignalDirection.PUT,
            confidencePercent = 80, // gap = 25 >= 25
            reason = "sharp rejection at resistance",
            pullbackWarning = true,
        )

        val combined = GeminiSignalCombiner.combine(local, gemini)
        assertEquals(SignalDirection.PUT, combined.direction)
        assertEquals(80, combined.confidencePercent)
        assertEquals("sharp rejection at resistance", combined.shortReason)
        assertEquals(GeminiSignalCombiner.GEMINI_PULLBACK_WARNING, combined.proximityWarning)
    }

    @Test
    fun combine_waitOrNull_fallsBackToLocalAndPreservesPullbackWarning() {
        val local = sampleSignal(direction = SignalDirection.CALL, confidence = 61, proximityWarning = "Near resistance")

        // Null opinion -> unchanged local
        assertEquals(local, GeminiSignalCombiner.combine(local, null))

        // Gemini WAIT without pullback warning -> unchanged local
        val waitNoWarn = GeminiOpinion(SignalDirection.WAIT, 40, "choppy range", false)
        assertEquals(local, GeminiSignalCombiner.combine(local, waitNoWarn))

        // Gemini WAIT with pullback warning -> keeps local direction/conf, appends warning
        val waitWithWarn = GeminiOpinion(SignalDirection.WAIT, 40, "choppy near top", true)
        val combined = GeminiSignalCombiner.combine(local, waitWithWarn)
        assertEquals(SignalDirection.CALL, combined.direction)
        assertEquals(61, combined.confidencePercent)
        assertEquals("Near resistance • ${GeminiSignalCombiner.GEMINI_PULLBACK_WARNING}", combined.proximityWarning)
    }

    @Test
    fun combine_doesNotDuplicateExistingPullbackWarning() {
        val local = sampleSignal(
            direction = SignalDirection.PUT,
            confidence = 60,
            proximityWarning = "Pullback warning near support",
        )
        val gemini = GeminiOpinion(SignalDirection.PUT, 66, "bearish engulfing", true)
        val combined = GeminiSignalCombiner.combine(local, gemini)
        assertEquals("Pullback warning near support", combined.proximityWarning)
    }

    // --- Masking helper tests ---

    @Test
    fun maskKey_neverExposesFullKey() {
        assertEquals("", GeminiSettingsStore.maskKey("   "))
        assertEquals("••••••••", GeminiSettingsStore.maskKey("1234567"))
        val fakeKey = "test-placeholder-key-9876"
        val masked = GeminiSettingsStore.maskKey(fakeKey)
        assertEquals("••••••••9876", masked)
        assertFalse(masked.contains("placeholder"))
    }
}
