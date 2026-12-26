package com.example

import com.example.data.OpenRouterVisionClient
import com.example.domain.AiProviderStatusFormatter
import com.example.domain.GeminiCallResult
import com.example.domain.GeminiJsonParser
import com.example.domain.GeminiOpinion
import com.example.domain.GeminiSignalCombiner
import com.example.domain.raceAiProviders
import com.example.model.AnalysisSource
import com.example.model.CheckId
import com.example.model.CheckVote
import com.example.model.SignalCheckResult
import com.example.model.SignalDirection
import com.example.model.SignalResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class OpenRouterSignalTest {

    @Test
    fun modelFallbackOrder_putsLightestModelFirst() {
        assertEquals(
            listOf(
                "google/gemma-4-26b-a4b-it:free",
                "openrouter/free",
                "google/gemma-4-31b-it:free",
                "nvidia/nemotron-3.5-super-vl:free",
            ),
            OpenRouterVisionClient.MODEL_FALLBACK_ORDER,
        )
        assertEquals(420, OpenRouterVisionClient.MAX_TOKENS)
        assertEquals(0.1, OpenRouterVisionClient.TEMPERATURE, 1e-6)
        assertEquals(7_000L, OpenRouterVisionClient.PER_ATTEMPT_TIMEOUT_MS)
        assertEquals(3, OpenRouterVisionClient.MAX_MODEL_ATTEMPTS)
    }

    @Test
    fun buildCandidateModels_onlyLightestCachedModelJumpsAhead() {
        assertEquals(
            "google/gemma-4-26b-a4b-it:free",
            OpenRouterVisionClient.buildCandidateModels("nvidia/nemotron-3.5-super-vl:free").first(),
        )
        assertEquals(
            "google/gemma-4-26b-a4b-it:free",
            OpenRouterVisionClient.buildCandidateModels("google/gemma-4-31b-it:free").first(),
        )
        assertEquals(
            "google/gemma-4-26b-a4b-it:free",
            OpenRouterVisionClient.buildCandidateModels("openrouter/free").first(),
        )
        assertEquals(
            "google/gemma-4-26b-a4b-it:free",
            OpenRouterVisionClient.buildCandidateModels("google/gemma-4-26b-a4b-it:free").first(),
        )
    }

    @Test
    fun shouldFallback_handlesUnavailableRateLimitProviderErrorsAndStopsOnAuthOrReasoningParam() {
        assertTrue(OpenRouterVisionClient.shouldFallbackToNextModel(404, "not found"))
        assertTrue(OpenRouterVisionClient.shouldFallbackToNextModel(429, "rate limit exceeded"))
        assertTrue(OpenRouterVisionClient.shouldFallbackToNextModel(500, "internal server error"))
        assertTrue(OpenRouterVisionClient.shouldFallbackToNextModel(503, "service unavailable"))
        assertTrue(
            OpenRouterVisionClient.shouldFallbackToNextModel(
                400,
                """{"error":{"message":"No endpoints found for model"}}""",
            ),
        )
        assertTrue(
            OpenRouterVisionClient.shouldFallbackToNextModel(
                400,
                """{"error":{"message":"Provider returned error"}}""",
            ),
        )

        val reasoningErr = """{"error":{"message":"Unsupported parameter: reasoning"}}"""
        assertTrue(OpenRouterVisionClient.isReasoningParamRejected(400, reasoningErr))
        assertFalse(OpenRouterVisionClient.shouldFallbackToNextModel(400, reasoningErr))

        assertFalse(OpenRouterVisionClient.shouldFallbackToNextModel(401, "Unauthorized"))
        assertFalse(OpenRouterVisionClient.shouldFallbackToNextModel(403, "Forbidden"))
        assertFalse(
            OpenRouterVisionClient.shouldFallbackToNextModel(
                400,
                """{"error":{"message":"Invalid API key"}}""",
            ),
        )
    }

    @Test
    fun classifyHttpError_returnsPlainMessagesWithoutLeakingBody() {
        assertEquals("Invalid API key", OpenRouterVisionClient.classifyHttpError(401, "secret body"))
        assertEquals("Invalid API key", OpenRouterVisionClient.classifyHttpError(403, "secret body"))
        assertEquals("Quota or rate limit reached", OpenRouterVisionClient.classifyHttpError(429, "secret body"))
        assertEquals("Model unavailable", OpenRouterVisionClient.classifyHttpError(404, "secret body"))
        assertEquals("Provider error", OpenRouterVisionClient.classifyHttpError(503, "secret body"))
        assertFalse(
            OpenRouterVisionClient.classifyHttpError(401, "sk-or-fake-secret-body").contains("fake-secret"),
        )
    }

    @Test
    fun executeWithFallback_lightestFirstRespectsMax3AttemptsAndTracksElapsed() = runBlocking {
        val client = OpenRouterVisionClient()
        val cacheEvents = mutableListOf<String?>()
        val attempted1 = mutableListOf<String>()
        var clock = 5_000L
        val fencedJson = """
            ```json
            {"direction":"PUT","confidence":68,"reason":"rejection at top","pullback_warning":true}
            ```
        """.trimIndent()

        val r1 = client.executeWithFallback(
            periodKey = "1m:120000",
            nowMillis = { clock },
            elapsedStartMillis = clock,
            onModelCacheChanged = { cacheEvents.add(it) },
            extractText = { it },
        ) { model, _ ->
            attempted1.add(model)
            clock += 2_000L
            when (model) {
                "google/gemma-4-26b-a4b-it:free" ->
                    OpenRouterVisionClient.SingleModelOutcome.HttpResponse(404, "not found")
                "openrouter/free" ->
                    OpenRouterVisionClient.SingleModelOutcome.HttpResponse(429, "rate limited")
                "google/gemma-4-31b-it:free" ->
                    OpenRouterVisionClient.SingleModelOutcome.HttpResponse(200, fencedJson)
                else -> throw AssertionError("Unexpected model $model")
            }
        }

        assertTrue(r1 is GeminiCallResult.Success)
        val s1 = r1 as GeminiCallResult.Success
        assertEquals(GeminiCallResult.Success.PROVIDER_OPENROUTER, s1.provider)
        assertEquals("google/gemma-4-31b-it:free", s1.modelUsed)
        assertEquals(6_000L, s1.elapsedMillis)
        assertEquals(
            listOf(
                "google/gemma-4-26b-a4b-it:free",
                "openrouter/free",
                "google/gemma-4-31b-it:free",
            ),
            attempted1,
        )
        assertEquals(listOf("google/gemma-4-31b-it:free"), cacheEvents)

        // All unavailable -> stops strictly at MAX_MODEL_ATTEMPTS = 3
        val fresh = OpenRouterVisionClient()
        val attemptedAll = mutableListOf<String>()
        val rAll = fresh.executeWithFallback(extractText = { it }) { model, _ ->
            attemptedAll.add(model)
            OpenRouterVisionClient.SingleModelOutcome.HttpResponse(404, "not found")
        }
        assertEquals(3, attemptedAll.size)
        assertEquals(OpenRouterVisionClient.MODEL_FALLBACK_ORDER.take(3), attemptedAll)
        assertEquals("No OpenRouter model available", (rAll as GeminiCallResult.Failure).userMessage)
    }

    @Test
    fun executeWithFallback_stopsImmediatelyOn401And403AndTimeoutAndEmpty() = runBlocking {
        val client = OpenRouterVisionClient()

        val a401 = mutableListOf<String>()
        val r401 = client.executeWithFallback(extractText = { it }) { model, _ ->
            a401.add(model)
            OpenRouterVisionClient.SingleModelOutcome.HttpResponse(401, "Unauthorized")
        }
        assertEquals(listOf("google/gemma-4-26b-a4b-it:free"), a401)
        assertEquals("Invalid API key", (r401 as GeminiCallResult.Failure).userMessage)

        val aTimeout = mutableListOf<String>()
        val rTimeout = client.executeWithFallback(extractText = { it }) { model, _ ->
            aTimeout.add(model)
            OpenRouterVisionClient.SingleModelOutcome.TerminalFailure("OpenRouter timed out")
        }
        assertEquals(listOf("google/gemma-4-26b-a4b-it:free"), aTimeout)
        assertEquals("OpenRouter timed out", (rTimeout as GeminiCallResult.Failure).userMessage)

        val aEmpty = mutableListOf<String>()
        val rEmpty = client.executeWithFallback(extractText = { null }) { model, _ ->
            aEmpty.add(model)
            OpenRouterVisionClient.SingleModelOutcome.HttpResponse(200, """{"choices":[]}""")
        }
        assertEquals(listOf("google/gemma-4-26b-a4b-it:free"), aEmpty)
        assertEquals("Bad response from OpenRouter", (rEmpty as GeminiCallResult.Failure).userMessage)
    }

    @Test
    fun statusFormatter_formatsElapsedSuccessAndWarningClassificationAccurately() {
        val sampleOpinion = GeminiOpinion(SignalDirection.CALL, 70, "up", false)
        val gStatus = AiProviderStatusFormatter.formatSuccessStatus(
            GeminiCallResult.Success(
                opinion = sampleOpinion,
                modelUsed = "gemini-3.5-flash-lite",
                provider = GeminiCallResult.Success.PROVIDER_GEMINI,
                elapsedMillis = 3_800L,
            ),
        )
        assertEquals("AI: gemini-3.5-flash-lite • 4s", gStatus)
        assertFalse(AiProviderStatusFormatter.isWarningStatusText(gStatus))

        val oStatus = AiProviderStatusFormatter.formatSuccessStatus(
            GeminiCallResult.Success(
                opinion = sampleOpinion,
                modelUsed = "google/gemma-4-26b-a4b-it:free",
                provider = GeminiCallResult.Success.PROVIDER_OPENROUTER,
                elapsedMillis = 5_700L,
            ),
        )
        assertEquals("AI: OpenRouter google/gemma-4-26b-a4b-it:free • 6s", oStatus)
        assertFalse(AiProviderStatusFormatter.isWarningStatusText(oStatus))

        val failStatus = AiProviderStatusFormatter.formatCombinedFailure(
            geminiReason = "Gemini timed out",
            openRouterReason = "OpenRouter timed out",
        )
        assertEquals("AI: Gemini timeout • OpenRouter timeout", failStatus)
        assertTrue(AiProviderStatusFormatter.isWarningStatusText(failStatus))
    }

    @Test
    fun raceAiProviders_firstValidWinsAndCancelsLoser() = runBlocking {
        val loserCancelled = AtomicBoolean(false)
        val sample = GeminiOpinion(SignalDirection.CALL, 72, "ema up", false)
        val now = 100_000L

        val (result, status) = raceAiProviders(
            deadlineMillis = now + 5_000L,
            nowMillis = { now },
            geminiCall = {
                try {
                    delay(2_000L)
                    GeminiCallResult.Success(
                        opinion = sample,
                        modelUsed = "gemini-3.5-flash-lite",
                        provider = GeminiCallResult.Success.PROVIDER_GEMINI,
                        elapsedMillis = 2_000L,
                    )
                } finally {
                    loserCancelled.set(true)
                }
            },
            openRouterCall = {
                delay(40L)
                GeminiCallResult.Success(
                    opinion = sample,
                    modelUsed = "google/gemma-4-26b-a4b-it:free",
                    provider = GeminiCallResult.Success.PROVIDER_OPENROUTER,
                    elapsedMillis = 4_200L,
                )
            },
        )

        assertTrue(result is GeminiCallResult.Success)
        assertEquals(
            GeminiCallResult.Success.PROVIDER_OPENROUTER,
            (result as GeminiCallResult.Success).provider,
        )
        assertEquals("AI: OpenRouter google/gemma-4-26b-a4b-it:free • 4s", status)
        assertTrue(loserCancelled.get())
    }

    @Test
    fun raceAiProviders_oneFailsEarlyOtherWinsAndBothTimeoutReturnsCombined() = runBlocking {
        val sample = GeminiOpinion(SignalDirection.PUT, 69, "macd down", false)
        val now = 200_000L

        val (winRes, winStatus) = raceAiProviders(
            deadlineMillis = now + 5_000L,
            nowMillis = { now },
            geminiCall = {
                delay(20L)
                GeminiCallResult.Failure("Quota or rate limit reached")
            },
            openRouterCall = {
                delay(80L)
                GeminiCallResult.Success(
                    opinion = sample,
                    modelUsed = "google/gemma-4-26b-a4b-it:free",
                    provider = GeminiCallResult.Success.PROVIDER_OPENROUTER,
                    elapsedMillis = 2_900L,
                )
            },
        )
        assertTrue(winRes is GeminiCallResult.Success)
        assertEquals("AI: OpenRouter google/gemma-4-26b-a4b-it:free • 3s", winStatus)

        val (timeoutRes, timeoutStatus) = raceAiProviders(
            deadlineMillis = now + 100L,
            nowMillis = { now },
            geminiCall = {
                delay(1_000L)
                GeminiCallResult.Failure("Gemini timed out")
            },
            openRouterCall = {
                delay(1_000L)
                GeminiCallResult.Failure("OpenRouter timed out")
            },
        )
        assertTrue(timeoutRes is GeminiCallResult.Failure)
        assertEquals("AI: Gemini timeout • OpenRouter timeout", timeoutStatus)
    }

    @Test
    fun fencedJsonResponse_parsesAndCombinesUnderExistingWaitLessPolicy() {
        val raw = """
            Sure, here is the reading:
            ```json
            {"direction": "CALL", "confidence": 99, "reason": "strong bullish breakout", "pullback_warning": true}
            ```
        """.trimIndent()
        val opinion = GeminiJsonParser.parseOpinion(raw, periodKey = "1m:0", receivedAtMillis = 1L)
        assertNotNull(opinion)
        assertEquals(85, opinion!!.confidencePercent)
        assertTrue(opinion.pullbackWarning)

        val checks = listOf(
            SignalCheckResult(CheckId.TREND, CheckVote.CALL, false, "আপট্রেন্ড"),
            SignalCheckResult(CheckId.SUPPORT_RESISTANCE, CheckVote.CALL, false, "মাঝামাঝি"),
            SignalCheckResult(CheckId.PATTERN_3_CANDLE, CheckVote.CALL, false, "engulfing"),
            SignalCheckResult(CheckId.INDICATORS, CheckVote.UNAVAILABLE, false, "দেখা যাচ্ছে না"),
        )
        val local = SignalResult(
            detectedPairLabel = "GBP/USD (OTC)",
            direction = SignalDirection.CALL,
            confidencePercent = 66,
            signalTimeMillis = 1_000L,
            enterAtMillis = 5_000L,
            endsAtMillis = 65_000L,
            isLiveData = false,
            lastCandleTimeSec = 1L,
            lastCandlePrice = 1.27,
            reasons = listOf("Trend up"),
            failedReasons = emptyList(),
            source = AnalysisSource.SCREEN_ANALYSIS,
            checkResults = checks,
            checkReasonsBn = checks.map { it.formatLineBn() },
            visibleClosedCandleCount = 35,
            isChartClear = true,
        )
        val combined = GeminiSignalCombiner.combine(local, opinion)
        assertEquals(SignalDirection.CALL, combined.direction)
        assertEquals(81, combined.confidencePercent)
        assertEquals("strong bullish breakout", combined.shortReason)
        assertEquals(GeminiSignalCombiner.GEMINI_PULLBACK_WARNING, combined.proximityWarning)
    }

    @Test
    fun seedCachedModel_ignoresUnknownOpenRouterModelsAndDoesNotJumpHeavier() {
        val client = OpenRouterVisionClient()
        client.seedCachedModel("unknown/model:free")
        assertNull(client.getCachedModel())
        client.seedCachedModel("google/gemma-4-31b-it:free")
        assertEquals("google/gemma-4-31b-it:free", client.getCachedModel())
        assertEquals(
            "google/gemma-4-26b-a4b-it:free",
            OpenRouterVisionClient.buildCandidateModels(client.getCachedModel()).first(),
        )
    }
}
