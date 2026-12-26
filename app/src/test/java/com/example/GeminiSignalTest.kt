package com.example

import com.example.data.GeminiSettingsStore
import com.example.data.GeminiVisionClient
import com.example.domain.GeminiCallResult
import com.example.domain.GeminiJsonParser
import com.example.domain.GeminiOpinion
import com.example.domain.GeminiSignalCombiner
import com.example.domain.SignalRuleGate
import com.example.model.AnalysisSource
import com.example.model.CandleTimeframe
import com.example.model.CheckId
import com.example.model.CheckVote
import com.example.model.SignalCheckResult
import com.example.model.SignalDirection
import com.example.model.SignalResult
import kotlinx.coroutines.runBlocking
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
    ): SignalResult {
        val vote = when (direction) {
            SignalDirection.CALL -> CheckVote.CALL
            SignalDirection.PUT -> CheckVote.PUT
            SignalDirection.WAIT -> CheckVote.NEUTRAL
        }
        val checks = listOf(
            SignalCheckResult(CheckId.TREND, vote, false, "ট্রেন্ড"),
            SignalCheckResult(CheckId.SUPPORT_RESISTANCE, vote, false, "মাঝামাঝি"),
            SignalCheckResult(CheckId.PATTERN_3_CANDLE, vote, false, "প্যাটার্ন"),
            SignalCheckResult(CheckId.INDICATORS, CheckVote.UNAVAILABLE, false, "দেখা যাচ্ছে না"),
        )
        return SignalResult(
            detectedPairLabel = "EUR/USD (OTC)",
            direction = direction,
            confidencePercent = confidence,
            signalTimeMillis = 1_000_000L,
            enterAtMillis = 1_005_000L,
            endsAtMillis = 1_065_000L,
            expiryLabel = "1 minute",
            isLiveData = false,
            lastCandleTimeSec = 1_000L,
            lastCandlePrice = 1.0842,
            reasons = listOf("Closed candle bullish"),
            failedReasons = emptyList(),
            source = AnalysisSource.SCREEN_ANALYSIS,
            proximityWarning = proximityWarning,
            shortReason = shortReason,
            checkResults = checks,
            checkReasonsBn = checks.map { it.formatLineBn() },
            visibleClosedCandleCount = 34,
            isChartClear = true,
        )
    }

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
        assertEquals(74, combined.confidencePercent)
        assertEquals("clean breakout candle", combined.shortReason)
        assertTrue(combined.reasons.first().contains("AI agrees"))

        val highLocal = sampleSignal(direction = SignalDirection.PUT, confidence = 82)
        val highGemini = GeminiOpinion(SignalDirection.PUT, 85, "strong sell push", false)
        assertEquals(85, GeminiSignalCombiner.combine(highLocal, highGemini).confidencePercent)
    }

    @Test
    fun combine_disagreeSmallGap_keepsLocalAndLowersConfidence() {
        val local = sampleSignal(direction = SignalDirection.CALL, confidence = 65, shortReason = "buy momentum strong")
        val gemini = GeminiOpinion(
            direction = SignalDirection.PUT,
            confidencePercent = 75,
            reason = "upper wick rejection",
            pullbackWarning = true,
        )

        val combined = GeminiSignalCombiner.combine(local, gemini)
        assertEquals(SignalDirection.CALL, combined.direction)
        assertEquals(55, combined.confidencePercent)
        assertEquals("buy momentum strong", combined.shortReason)
        assertEquals(GeminiSignalCombiner.GEMINI_PULLBACK_WARNING, combined.proximityWarning)
        assertTrue(combined.failedReasons.first().contains("AI sees PUT 75%"))
    }

    @Test
    fun combine_disagreeLargeGap_overridesWhenStructuredChecksAgree() {
        val local = sampleSignal(direction = SignalDirection.CALL, confidence = 55)
        val putChecks = listOf(
            SignalCheckResult(CheckId.TREND, CheckVote.PUT, false, "ডাউনট্রেন্ড"),
            SignalCheckResult(CheckId.SUPPORT_RESISTANCE, CheckVote.PUT, false, "মাঝামাঝি"),
            SignalCheckResult(CheckId.PATTERN_3_CANDLE, CheckVote.PUT, false, "shooting star"),
            SignalCheckResult(CheckId.INDICATORS, CheckVote.UNAVAILABLE, false, SignalRuleGate.MSG_INDICATOR_UNAVAILABLE_BN),
        )
        val gemini = GeminiOpinion(
            direction = SignalDirection.PUT,
            confidencePercent = 80,
            reason = "sharp rejection at resistance",
            pullbackWarning = true,
            candleCount = 34,
            hasStructuredChecks = true,
            checks = putChecks,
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
        assertEquals(local, GeminiSignalCombiner.combine(local, null))

        val waitNoWarn = GeminiOpinion(SignalDirection.WAIT, 40, "choppy range", false)
        val combinedNoWarn = GeminiSignalCombiner.combine(local, waitNoWarn)
        assertEquals(SignalDirection.CALL, combinedNoWarn.direction)
        assertEquals(61, combinedNoWarn.confidencePercent)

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

    // --- v1.8 Lite-first fallback, cache rule, crop/scale, thinkingConfig & budget tests ---

    @Test
    fun modelFallbackOrder_putsFastLiteModelsFirst() {
        assertEquals(
            listOf(
                "gemini-3.5-flash-lite",
                "gemini-3.1-flash-lite",
                "gemini-2.0-flash-lite",
                "gemini-3.8-flash",
                "gemini-3.6-flash",
                "gemini-flash-latest",
                "gemini-2.5-flash",
                "gemini-2.0-flash",
            ),
            GeminiVisionClient.MODEL_FALLBACK_ORDER,
        )
    }

    @Test
    fun buildCandidateModels_onlyFastLiteCacheJumpsAhead() {
        // Cached full-Flash must NOT jump ahead of Flash-Lite
        assertEquals(
            "gemini-3.5-flash-lite",
            GeminiVisionClient.buildCandidateModels("gemini-3.8-flash").first(),
        )
        assertEquals(
            "gemini-3.5-flash-lite",
            GeminiVisionClient.buildCandidateModels("gemini-3.6-flash").first(),
        )
        assertEquals(
            "gemini-3.5-flash-lite",
            GeminiVisionClient.buildCandidateModels("gemini-2.5-flash").first(),
        )

        // Cached Flash-Lite MAY jump ahead
        val liteFirst = GeminiVisionClient.buildCandidateModels("gemini-3.1-flash-lite")
        assertEquals("gemini-3.1-flash-lite", liteFirst.first())
        assertEquals("gemini-3.5-flash-lite", liteFirst[1])

        // Unknown model ignored
        assertEquals(
            GeminiVisionClient.MODEL_FALLBACK_ORDER,
            GeminiVisionClient.buildCandidateModels("gemini-unknown-99"),
        )
    }

    @Test
    fun cropAndScale_preservesChartRegionAndCapsWidthAt640() {
        val bounds = GeminiVisionClient.computeAiCropBounds(sourceWidth = 1080, sourceHeight = 2400)
        // Left/right strip 1% chrome, top strips 8% status bar, bottom strips 14% nav/buttons
        assertEquals(11, bounds.left)
        assertEquals(192, bounds.top)
        assertEquals(1058, bounds.width)
        assertEquals(1872, bounds.height)

        val (scaledW, scaledH) = GeminiVisionClient.computeScaledDimensions(bounds.width, bounds.height)
        assertEquals(640, scaledW)
        assertEquals(1132, scaledH)

        // Smaller image is not upscaled
        val (smallW, smallH) = GeminiVisionClient.computeScaledDimensions(480, 720)
        assertEquals(480, smallW)
        assertEquals(720, smallH)

        // Quality & timeout constants match v1.8 budget
        assertEquals(60, GeminiVisionClient.AI_JPEG_QUALITY)
        assertEquals(7_000L, GeminiVisionClient.PER_ATTEMPT_TIMEOUT_MS)
        assertEquals(3, GeminiVisionClient.MAX_MODEL_ATTEMPTS)
        assertEquals(1_500L, GeminiVisionClient.MIN_FALLBACK_REMAINING_MS)
        assertEquals(420, GeminiVisionClient.MAX_OUTPUT_TOKENS)
        assertEquals(0.1, GeminiVisionClient.TEMPERATURE, 1e-6)
    }

    @Test
    fun thinkingConfigAndPrompt_suppressesThinkingAndMentionsVisibleIndicators() {
        assertEquals("minimal", GeminiVisionClient.thinkingConfigForModel("gemini-3.5-flash-lite")?.thinkingLevel)
        assertEquals("minimal", GeminiVisionClient.thinkingConfigForModel("gemini-3.8-flash")?.thinkingLevel)
        assertEquals("minimal", GeminiVisionClient.thinkingConfigForModel("gemini-flash-latest")?.thinkingLevel)
        assertEquals(0, GeminiVisionClient.thinkingConfigForModel("gemini-2.5-flash")?.thinkingBudget)
        assertNull(GeminiVisionClient.thinkingConfigForModel("gemini-2.0-flash-lite"))
        assertNull(GeminiVisionClient.thinkingConfigForModel("gemini-2.0-flash"))

        val rejected = """{"error":{"message":"Unknown field 'thinkingConfig' in generationConfig"}}"""
        assertTrue(GeminiVisionClient.isThinkingParamRejected(400, rejected))
        assertFalse(GeminiVisionClient.shouldFallbackToNextModel(400, rejected))

        val prompt = GeminiVisionClient.buildPrompt(CandleTimeframe.M1)
        assertTrue(prompt.contains("RSI"))
        assertTrue(prompt.contains("MACD"))
        assertTrue(prompt.contains("EMA"))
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
        assertFalse(GeminiVisionClient.shouldFallbackToNextModel(400, """{"error":{"message":"API key not valid"}}"""))
        assertFalse(GeminiVisionClient.shouldFallbackToNextModel(400, """{"error":{"message":"API_KEY_INVALID"}}"""))
        assertFalse(GeminiVisionClient.shouldFallbackToNextModel(400, """{"error":{"message":"Invalid image data"}}"""))
        assertFalse(GeminiVisionClient.shouldFallbackToNextModel(401, "Unauthorized"))
        assertFalse(GeminiVisionClient.shouldFallbackToNextModel(403, "Forbidden"))
        assertFalse(GeminiVisionClient.shouldFallbackToNextModel(429, "Quota exceeded"))
        assertFalse(GeminiVisionClient.shouldFallbackToNextModel(503, "Server busy"))
    }

    @Test
    fun executeWithFallback_liteFirstCachesWinnerTracksElapsedAndRespectsMax3Attempts() = runBlocking {
        val client = GeminiVisionClient()
        val cacheEvents = mutableListOf<String?>()
        val attempted1 = mutableListOf<String>()
        var clock = 10_000L
        val validJson = """{"direction":"CALL","confidence":70,"reason":"trend up","pullback_warning":false}"""

        // Call 1: 3.5-lite 404, 3.1-lite 400 not-supported, 2.0-lite succeeds in 3.2s
        val res1 = client.executeWithFallback(
            periodKey = "1m:60000",
            nowMillis = { clock },
            elapsedStartMillis = clock,
            onModelCacheChanged = { cacheEvents.add(it) },
            extractText = { it },
        ) { model, _ ->
            attempted1.add(model)
            when (model) {
                "gemini-3.5-flash-lite" -> {
                    clock += 800L
                    GeminiVisionClient.SingleModelOutcome.HttpResponse(404, "not found")
                }
                "gemini-3.1-flash-lite" -> {
                    clock += 900L
                    GeminiVisionClient.SingleModelOutcome.HttpResponse(
                        400,
                        "Model is not supported for generateContent",
                    )
                }
                "gemini-2.0-flash-lite" -> {
                    clock += 1_500L
                    GeminiVisionClient.SingleModelOutcome.HttpResponse(200, validJson)
                }
                else -> throw AssertionError("Unexpected fallback to $model")
            }
        }

        assertTrue(res1 is GeminiCallResult.Success)
        val s1 = res1 as GeminiCallResult.Success
        assertEquals("gemini-2.0-flash-lite", s1.modelUsed)
        assertEquals(3_200L, s1.elapsedMillis)
        assertEquals(
            listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite", "gemini-2.0-flash-lite"),
            attempted1,
        )
        assertEquals("gemini-2.0-flash-lite", client.getCachedModel())
        assertEquals(listOf("gemini-2.0-flash-lite"), cacheEvents)

        // Call 2: cached lite model runs first directly
        val attempted2 = mutableListOf<String>()
        val res2 = client.executeWithFallback(extractText = { it }) { model, _ ->
            attempted2.add(model)
            GeminiVisionClient.SingleModelOutcome.HttpResponse(200, validJson)
        }
        assertTrue(res2 is GeminiCallResult.Success)
        assertEquals(listOf("gemini-2.0-flash-lite"), attempted2)

        // Call 3: all models 404 -> caps strictly at MAX_MODEL_ATTEMPTS (3)
        val freshClient = GeminiVisionClient()
        val attempted3 = mutableListOf<String>()
        val res3 = freshClient.executeWithFallback(extractText = { it }) { model, _ ->
            attempted3.add(model)
            GeminiVisionClient.SingleModelOutcome.HttpResponse(404, "model not found")
        }
        assertEquals(3, attempted3.size)
        assertEquals(GeminiVisionClient.MODEL_FALLBACK_ORDER.take(3), attempted3)
        assertEquals(
            "No Gemini model available for this key",
            (res3 as GeminiCallResult.Failure).userMessage,
        )
    }

    @Test
    fun executeWithFallback_stopsBeforeFallbackWhenRemainingBelow1500ms() = runBlocking {
        val client = GeminiVisionClient()
        var clock = 1_000L
        val deadline = 3_000L // only 2s total
        val attempted = mutableListOf<String>()
        val result = client.executeWithFallback(
            nowMillis = { clock },
            deadlineMillis = deadline,
            extractText = { it },
        ) { model, _ ->
            attempted.add(model)
            clock += 1_000L // now only 1_000ms left (< 1_500ms buffer)
            GeminiVisionClient.SingleModelOutcome.HttpResponse(404, "model not found")
        }

        assertEquals(listOf("gemini-3.5-flash-lite"), attempted)
        assertEquals("Gemini timed out", (result as GeminiCallResult.Failure).userMessage)
    }

    @Test
    fun executeWithFallback_stopsImmediatelyOnInvalidKeyQuotaNetworkOrEmptyResponse() = runBlocking {
        val client = GeminiVisionClient()

        val a403 = mutableListOf<String>()
        val r403 = client.executeWithFallback(extractText = { it }) { model, _ ->
            a403.add(model)
            GeminiVisionClient.SingleModelOutcome.HttpResponse(403, "Forbidden")
        }
        assertEquals(listOf("gemini-3.5-flash-lite"), a403)
        assertEquals("Invalid API key", (r403 as GeminiCallResult.Failure).userMessage)

        val a429 = mutableListOf<String>()
        val r429 = client.executeWithFallback(extractText = { it }) { model, _ ->
            a429.add(model)
            GeminiVisionClient.SingleModelOutcome.HttpResponse(429, "Rate limit")
        }
        assertEquals(listOf("gemini-3.5-flash-lite"), a429)
        assertEquals("Quota or rate limit reached", (r429 as GeminiCallResult.Failure).userMessage)

        val aNet = mutableListOf<String>()
        val rNet = client.executeWithFallback(extractText = { it }) { model, _ ->
            aNet.add(model)
            GeminiVisionClient.SingleModelOutcome.TerminalFailure("Gemini timed out")
        }
        assertEquals(listOf("gemini-3.5-flash-lite"), aNet)
        assertEquals("Gemini timed out", (rNet as GeminiCallResult.Failure).userMessage)

        val aEmpty = mutableListOf<String>()
        val rEmpty = client.executeWithFallback(extractText = { null }) { model, _ ->
            aEmpty.add(model)
            GeminiVisionClient.SingleModelOutcome.HttpResponse(200, """{"candidates":[]}""")
        }
        assertEquals(listOf("gemini-3.5-flash-lite"), aEmpty)
        assertEquals("Bad response from Gemini", (rEmpty as GeminiCallResult.Failure).userMessage)
    }

    @Test
    fun seedCachedModel_ignoresUnknownModelsAndDoesNotLetFullFlashJumpLite() {
        val client = GeminiVisionClient()
        client.seedCachedModel("gemini-unknown-99")
        assertNull(client.getCachedModel())
        client.seedCachedModel("gemini-3.6-flash")
        assertEquals("gemini-3.6-flash", client.getCachedModel())
        // Even though cached, full Flash must NOT jump ahead of lite models
        assertEquals(
            "gemini-3.5-flash-lite",
            GeminiVisionClient.buildCandidateModels(client.getCachedModel()).first(),
        )
    }
}
