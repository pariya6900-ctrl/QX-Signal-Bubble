package com.example

import com.example.data.GeminiSettingsStore
import com.example.data.GeminiVisionClient
import com.example.domain.GeminiCallResult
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

    // --- Model fallback & caching tests ---

    @Test
    fun modelFallbackOrder_matchesExactRequestedOrder() {
        assertEquals(
            listOf(
                "gemini-3.8-flash",
                "gemini-3.6-flash",
                "gemini-3.5-flash-lite",
                "gemini-3.1-flash-lite",
                "gemini-flash-latest",
                "gemini-2.5-flash",
                "gemini-2.0-flash",
                "gemini-2.0-flash-lite",
            ),
            GeminiVisionClient.MODEL_FALLBACK_ORDER,
        )
    }

    @Test
    fun shouldFallback_onlyForUnavailableOrNotFoundOrNotSupported() {
        assertTrue(GeminiVisionClient.shouldFallbackToNextModel(404, """{"error":{"message":"not found"}}"""))
        assertTrue(
            GeminiVisionClient.shouldFallbackToNextModel(
                400,
                """{"error":{"message":"models/gemini-2.5-flash is not supported for generateContent"}}""",
            ),
        )
        assertTrue(
            GeminiVisionClient.shouldFallbackToNextModel(
                400,
                """{"error":{"message":"Model unavailable for this project"}}""",
            ),
        )
        assertTrue(
            GeminiVisionClient.shouldFallbackToNextModel(
                400,
                """{"error":{"status":"NOT_FOUND","message":"Requested model not found"}}""",
            ),
        )

        // Must NOT fall through for invalid key, quota, server error, or generic 400
        assertFalse(GeminiVisionClient.shouldFallbackToNextModel(400, """{"error":{"message":"API key not valid"}}"""))
        assertFalse(GeminiVisionClient.shouldFallbackToNextModel(400, """{"error":{"message":"API_KEY_INVALID"}}"""))
        assertFalse(GeminiVisionClient.shouldFallbackToNextModel(400, """{"error":{"message":"Invalid image data"}}"""))
        assertFalse(GeminiVisionClient.shouldFallbackToNextModel(401, "Unauthorized"))
        assertFalse(GeminiVisionClient.shouldFallbackToNextModel(403, "Forbidden"))
        assertFalse(GeminiVisionClient.shouldFallbackToNextModel(429, "Quota exceeded"))
        assertFalse(GeminiVisionClient.shouldFallbackToNextModel(503, "Server busy"))
    }

    @Test
    fun executeWithFallback_triesNextModelsCachesWinnerAndResumesWhenCacheBreaks() {
        val client = GeminiVisionClient()
        val cacheEvents = mutableListOf<String?>()
        val attempted1 = mutableListOf<String>()
        val validJson = """{"direction":"CALL","confidence":70,"reason":"trend up","pullback_warning":false}"""

        // Call 1: 3.8 returns 404, 3.6 returns 400 not-supported, 3.5-lite succeeds
        val res1 = client.executeWithFallback(
            periodKey = "1m:60000",
            nowMillis = 5000L,
            onModelCacheChanged = { cacheEvents.add(it) },
            extractText = { it },
        ) { model ->
            attempted1.add(model)
            when (model) {
                "gemini-3.8-flash" -> GeminiVisionClient.SingleModelOutcome.HttpResponse(404, "not found")
                "gemini-3.6-flash" -> GeminiVisionClient.SingleModelOutcome.HttpResponse(
                    400,
                    "Model is not supported for generateContent",
                )
                "gemini-3.5-flash-lite" -> GeminiVisionClient.SingleModelOutcome.HttpResponse(200, validJson)
                else -> throw AssertionError("Unexpected fallback to $model")
            }
        }

        assertTrue(res1 is GeminiCallResult.Success)
        assertEquals("gemini-3.5-flash-lite", (res1 as GeminiCallResult.Success).modelUsed)
        assertEquals(
            listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite"),
            attempted1,
        )
        assertEquals("gemini-3.5-flash-lite", client.getCachedModel())
        assertEquals(listOf("gemini-3.5-flash-lite"), cacheEvents)

        // Call 2: uses cached model directly (single call)
        val attempted2 = mutableListOf<String>()
        val res2 = client.executeWithFallback(
            extractText = { it },
        ) { model ->
            attempted2.add(model)
            GeminiVisionClient.SingleModelOutcome.HttpResponse(200, validJson)
        }
        assertTrue(res2 is GeminiCallResult.Success)
        assertEquals(listOf("gemini-3.5-flash-lite"), attempted2)
        assertEquals("gemini-3.5-flash-lite", (res2 as GeminiCallResult.Success).modelUsed)

        // Call 3: cached model later becomes 404 -> clears cache and falls back to 3.8-flash
        cacheEvents.clear()
        val attempted3 = mutableListOf<String>()
        val res3 = client.executeWithFallback(
            onModelCacheChanged = { cacheEvents.add(it) },
            extractText = { it },
        ) { model ->
            attempted3.add(model)
            when (model) {
                "gemini-3.5-flash-lite" -> GeminiVisionClient.SingleModelOutcome.HttpResponse(404, "deprecated")
                "gemini-3.8-flash" -> GeminiVisionClient.SingleModelOutcome.HttpResponse(200, validJson)
                else -> throw AssertionError("Unexpected fallback to $model")
            }
        }
        assertTrue(res3 is GeminiCallResult.Success)
        assertEquals(listOf("gemini-3.5-flash-lite", "gemini-3.8-flash"), attempted3)
        assertEquals("gemini-3.8-flash", (res3 as GeminiCallResult.Success).modelUsed)
        assertEquals("gemini-3.8-flash", client.getCachedModel())
        assertEquals(listOf(null, "gemini-3.8-flash"), cacheEvents)
    }

    @Test
    fun executeWithFallback_allModelsUnavailable_returnsPlainMessage() {
        val client = GeminiVisionClient()
        val attempted = mutableListOf<String>()
        val result = client.executeWithFallback(
            extractText = { it },
        ) { model ->
            attempted.add(model)
            GeminiVisionClient.SingleModelOutcome.HttpResponse(404, "model not found")
        }

        assertEquals(GeminiVisionClient.MODEL_FALLBACK_ORDER, attempted)
        assertTrue(result is GeminiCallResult.Failure)
        assertEquals(
            "No Gemini model available for this key",
            (result as GeminiCallResult.Failure).userMessage,
        )
    }

    @Test
    fun executeWithFallback_stopsImmediatelyOnInvalidKeyQuotaNetworkOrEmptyResponse() {
        val client = GeminiVisionClient()

        // Invalid key (403)
        val a403 = mutableListOf<String>()
        val r403 = client.executeWithFallback(extractText = { it }) { model ->
            a403.add(model)
            GeminiVisionClient.SingleModelOutcome.HttpResponse(403, "Forbidden")
        }
        assertEquals(listOf("gemini-3.8-flash"), a403)
        assertEquals("Invalid API key", (r403 as GeminiCallResult.Failure).userMessage)

        // Invalid key (400 API_KEY_INVALID)
        val a400 = mutableListOf<String>()
        val r400 = client.executeWithFallback(extractText = { it }) { model ->
            a400.add(model)
            GeminiVisionClient.SingleModelOutcome.HttpResponse(400, """{"error":{"message":"API key not valid"}}""")
        }
        assertEquals(listOf("gemini-3.8-flash"), a400)
        assertEquals("Invalid API key", (r400 as GeminiCallResult.Failure).userMessage)

        // Quota (429)
        val a429 = mutableListOf<String>()
        val r429 = client.executeWithFallback(extractText = { it }) { model ->
            a429.add(model)
            GeminiVisionClient.SingleModelOutcome.HttpResponse(429, "Rate limit")
        }
        assertEquals(listOf("gemini-3.8-flash"), a429)
        assertEquals("Quota or rate limit reached", (r429 as GeminiCallResult.Failure).userMessage)

        // Timeout / Network
        val aNet = mutableListOf<String>()
        val rNet = client.executeWithFallback(extractText = { it }) { model ->
            aNet.add(model)
            GeminiVisionClient.SingleModelOutcome.TerminalFailure("Gemini timed out")
        }
        assertEquals(listOf("gemini-3.8-flash"), aNet)
        assertEquals("Gemini timed out", (rNet as GeminiCallResult.Failure).userMessage)

        // Safety / empty response (HTTP 200 with null text)
        val aEmpty = mutableListOf<String>()
        val rEmpty = client.executeWithFallback(extractText = { null }) { model ->
            aEmpty.add(model)
            GeminiVisionClient.SingleModelOutcome.HttpResponse(200, """{"candidates":[]}""")
        }
        assertEquals(listOf("gemini-3.8-flash"), aEmpty)
        assertEquals("Bad response from Gemini", (rEmpty as GeminiCallResult.Failure).userMessage)
    }

    @Test
    fun seedCachedModel_ignoresUnknownModels() {
        val client = GeminiVisionClient()
        client.seedCachedModel("gemini-unknown-99")
        assertNull(client.getCachedModel())
        client.seedCachedModel("gemini-3.6-flash")
        assertEquals("gemini-3.6-flash", client.getCachedModel())
        assertEquals("gemini-3.6-flash", GeminiVisionClient.buildCandidateModels(client.getCachedModel()).first())
    }
}
