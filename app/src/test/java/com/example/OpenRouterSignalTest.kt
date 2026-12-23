package com.example

import com.example.data.OpenRouterVisionClient
import com.example.domain.AiProviderStatusFormatter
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

class OpenRouterSignalTest {

    @Test
    fun modelFallbackOrder_matchesExactVerifiedFreeVisionModels() {
        assertEquals(
            listOf(
                "nvidia/nemotron-3.5-super-vl:free",
                "google/gemma-4-31b-it:free",
                "google/gemma-4-26b-a4b-it:free",
                "openrouter/free",
            ),
            OpenRouterVisionClient.MODEL_FALLBACK_ORDER,
        )
    }

    @Test
    fun shouldFallback_handlesUnavailableRateLimitProviderErrorsAndStopsOnAuth() {
        // Fall-through cases
        assertTrue(OpenRouterVisionClient.shouldFallbackToNextModel(404, "not found"))
        assertTrue(OpenRouterVisionClient.shouldFallbackToNextModel(429, "rate limit exceeded"))
        assertTrue(OpenRouterVisionClient.shouldFallbackToNextModel(500, "internal server error"))
        assertTrue(OpenRouterVisionClient.shouldFallbackToNextModel(502, "bad gateway"))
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
        assertTrue(
            OpenRouterVisionClient.shouldFallbackToNextModel(
                400,
                """{"error":{"message":"Model not found"}}""",
            ),
        )

        // Terminal stop cases (must NOT fall through)
        assertFalse(OpenRouterVisionClient.shouldFallbackToNextModel(401, "Unauthorized"))
        assertFalse(OpenRouterVisionClient.shouldFallbackToNextModel(403, "Forbidden"))
        assertFalse(
            OpenRouterVisionClient.shouldFallbackToNextModel(
                400,
                """{"error":{"message":"Invalid API key"}}""",
            ),
        )
        assertFalse(
            OpenRouterVisionClient.shouldFallbackToNextModel(
                400,
                """{"error":{"message":"Malformed JSON payload"}}""",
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
    fun executeWithFallback_fallsThroughCachesWinnerAndClearsWhenCacheBreaks() {
        val client = OpenRouterVisionClient()
        val cacheEvents = mutableListOf<String?>()
        val attempted1 = mutableListOf<String>()
        val fencedJson = """
            ```json
            {"direction":"PUT","confidence":68,"reason":"rejection at top","pullback_warning":true}
            ```
        """.trimIndent()

        // First call: 1st returns 404, 2nd returns 429, 3rd succeeds
        val r1 = client.executeWithFallback(
            periodKey = "1m:120000",
            nowMillis = 9000L,
            onModelCacheChanged = { cacheEvents.add(it) },
            extractText = { it },
        ) { model ->
            attempted1.add(model)
            when (model) {
                "nvidia/nemotron-3.5-super-vl:free" ->
                    OpenRouterVisionClient.SingleModelOutcome.HttpResponse(404, "not found")
                "google/gemma-4-31b-it:free" ->
                    OpenRouterVisionClient.SingleModelOutcome.HttpResponse(429, "rate limited")
                "google/gemma-4-26b-a4b-it:free" ->
                    OpenRouterVisionClient.SingleModelOutcome.HttpResponse(200, fencedJson)
                else -> throw AssertionError("Unexpected model $model")
            }
        }

        assertTrue(r1 is GeminiCallResult.Success)
        val s1 = r1 as GeminiCallResult.Success
        assertEquals(GeminiCallResult.Success.PROVIDER_OPENROUTER, s1.provider)
        assertEquals("google/gemma-4-26b-a4b-it:free", s1.modelUsed)
        assertEquals(SignalDirection.PUT, s1.opinion.direction)
        assertEquals(68, s1.opinion.confidencePercent)
        assertEquals("rejection at top", s1.opinion.reason)
        assertTrue(s1.opinion.pullbackWarning)
        assertEquals(
            listOf(
                "nvidia/nemotron-3.5-super-vl:free",
                "google/gemma-4-31b-it:free",
                "google/gemma-4-26b-a4b-it:free",
            ),
            attempted1,
        )
        assertEquals("google/gemma-4-26b-a4b-it:free", client.getCachedModel())
        assertEquals(listOf("google/gemma-4-26b-a4b-it:free"), cacheEvents)

        // Second call uses cached model first
        val attempted2 = mutableListOf<String>()
        val r2 = client.executeWithFallback(extractText = { it }) { model ->
            attempted2.add(model)
            OpenRouterVisionClient.SingleModelOutcome.HttpResponse(200, fencedJson)
        }
        assertTrue(r2 is GeminiCallResult.Success)
        assertEquals(listOf("google/gemma-4-26b-a4b-it:free"), attempted2)

        // Third call: cached model hits 503 provider error -> clears cache and moves to nemotron
        cacheEvents.clear()
        val attempted3 = mutableListOf<String>()
        val r3 = client.executeWithFallback(
            onModelCacheChanged = { cacheEvents.add(it) },
            extractText = { it },
        ) { model ->
            attempted3.add(model)
            when (model) {
                "google/gemma-4-26b-a4b-it:free" ->
                    OpenRouterVisionClient.SingleModelOutcome.HttpResponse(503, "provider error")
                "nvidia/nemotron-3.5-super-vl:free" ->
                    OpenRouterVisionClient.SingleModelOutcome.HttpResponse(200, fencedJson)
                else -> throw AssertionError("Unexpected model $model")
            }
        }
        assertTrue(r3 is GeminiCallResult.Success)
        assertEquals(
            listOf("google/gemma-4-26b-a4b-it:free", "nvidia/nemotron-3.5-super-vl:free"),
            attempted3,
        )
        assertEquals("nvidia/nemotron-3.5-super-vl:free", client.getCachedModel())
        assertEquals(listOf(null, "nvidia/nemotron-3.5-super-vl:free"), cacheEvents)
    }

    @Test
    fun executeWithFallback_stopsImmediatelyOn401And403AndNetworkAndEmpty() {
        val client = OpenRouterVisionClient()

        val a401 = mutableListOf<String>()
        val r401 = client.executeWithFallback(extractText = { it }) { model ->
            a401.add(model)
            OpenRouterVisionClient.SingleModelOutcome.HttpResponse(401, "Unauthorized")
        }
        assertEquals(listOf("nvidia/nemotron-3.5-super-vl:free"), a401)
        assertEquals("Invalid API key", (r401 as GeminiCallResult.Failure).userMessage)

        val a403 = mutableListOf<String>()
        val r403 = client.executeWithFallback(extractText = { it }) { model ->
            a403.add(model)
            OpenRouterVisionClient.SingleModelOutcome.HttpResponse(403, "Forbidden")
        }
        assertEquals(listOf("nvidia/nemotron-3.5-super-vl:free"), a403)
        assertEquals("Invalid API key", (r403 as GeminiCallResult.Failure).userMessage)

        val aTimeout = mutableListOf<String>()
        val rTimeout = client.executeWithFallback(extractText = { it }) { model ->
            aTimeout.add(model)
            OpenRouterVisionClient.SingleModelOutcome.TerminalFailure("OpenRouter timed out")
        }
        assertEquals(listOf("nvidia/nemotron-3.5-super-vl:free"), aTimeout)
        assertEquals("OpenRouter timed out", (rTimeout as GeminiCallResult.Failure).userMessage)

        val aEmpty = mutableListOf<String>()
        val rEmpty = client.executeWithFallback(extractText = { null }) { model ->
            aEmpty.add(model)
            OpenRouterVisionClient.SingleModelOutcome.HttpResponse(200, """{"choices":[]}""")
        }
        assertEquals(listOf("nvidia/nemotron-3.5-super-vl:free"), aEmpty)
        assertEquals("Bad response from OpenRouter", (rEmpty as GeminiCallResult.Failure).userMessage)
    }

    @Test
    fun executeWithFallback_allModelsUnavailable_returnsPlainUnavailableMessage() {
        val client = OpenRouterVisionClient()
        val attempted = mutableListOf<String>()
        val r = client.executeWithFallback(extractText = { it }) { model ->
            attempted.add(model)
            OpenRouterVisionClient.SingleModelOutcome.HttpResponse(404, "not found")
        }
        assertEquals(OpenRouterVisionClient.MODEL_FALLBACK_ORDER, attempted)
        assertEquals(
            "No OpenRouter model available",
            (r as GeminiCallResult.Failure).userMessage,
        )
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

        val local = SignalResult(
            detectedPairLabel = "GBP/USD (OTC)",
            direction = SignalDirection.CALL,
            confidencePercent = 66,
            signalTimeMillis = 1_000L,
            enterAtMillis = 5_000L,
            endsAtMillis = 65_000L,
            isLiveData = true,
            lastCandleTimeSec = 1L,
            lastCandlePrice = 1.27,
            reasons = listOf("Trend up"),
            failedReasons = emptyList(),
            source = AnalysisSource.SCREEN_ANALYSIS,
        )
        val combined = GeminiSignalCombiner.combine(local, opinion)
        assertEquals(SignalDirection.CALL, combined.direction)
        assertEquals(81, combined.confidencePercent)
        assertEquals("strong bullish breakout", combined.shortReason)
        assertEquals(GeminiSignalCombiner.GEMINI_PULLBACK_WARNING, combined.proximityWarning)
    }

    @Test
    fun statusFormatter_reportsExactProviderAndCombinedFailures() {
        val sampleOpinion = GeminiOpinion(SignalDirection.CALL, 70, "up", false)
        assertEquals(
            "gemini-3.8-flash",
            AiProviderStatusFormatter.formatSuccessStatus(
                GeminiCallResult.Success(
                    opinion = sampleOpinion,
                    modelUsed = "gemini-3.8-flash",
                    provider = GeminiCallResult.Success.PROVIDER_GEMINI,
                ),
            ),
        )
        assertEquals(
            "OPENROUTER • nvidia/nemotron-3.5-super-vl:free",
            AiProviderStatusFormatter.formatSuccessStatus(
                GeminiCallResult.Success(
                    opinion = sampleOpinion,
                    modelUsed = "nvidia/nemotron-3.5-super-vl:free",
                    provider = GeminiCallResult.Success.PROVIDER_OPENROUTER,
                ),
            ),
        )
        assertEquals(
            "AI: Gemini quota • OpenRouter model unavailable",
            AiProviderStatusFormatter.formatCombinedFailure(
                geminiReason = "Quota or rate limit reached",
                openRouterReason = "No OpenRouter model available",
            ),
        )
    }

    @Test
    fun seedCachedModel_ignoresUnknownOpenRouterModels() {
        val client = OpenRouterVisionClient()
        client.seedCachedModel("unknown/model:free")
        assertNull(client.getCachedModel())
        client.seedCachedModel("google/gemma-4-31b-it:free")
        assertEquals("google/gemma-4-31b-it:free", client.getCachedModel())
        assertEquals(
            "google/gemma-4-31b-it:free",
            OpenRouterVisionClient.buildCandidateModels(client.getCachedModel()).first(),
        )
    }
}
