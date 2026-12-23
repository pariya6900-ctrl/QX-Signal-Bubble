package com.example.data

import android.graphics.Bitmap
import com.example.domain.GeminiCallResult
import com.example.domain.GeminiJsonParser
import com.example.model.CandleTimeframe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.min

/**
 * Secondary OkHttp REST client calling the OpenRouter OpenAI-compatible chat completions
 * endpoint with the user's own API key sent strictly in the `Authorization: Bearer <key>`
 * header (never logged, never echoed in errors, never sent anywhere except openrouter.ai).
 *
 * v1.8 speed improvements:
 * - Lightest model first (`google/gemma-4-26b-a4b-it:free`); heavier cached models never jump ahead.
 * - Reuses shared cropped 640px/q60 JPEG Base64 and indicator-aware prompt.
 * - Short 7s per-attempt timeout clamped to deadline, max 3 attempts per candle.
 * - Sends `reasoning: {"exclude": true}` with tolerant single HTTP 400 retry without it.
 * - Fully cancellable OkHttp async calls so racing cancels the loser immediately.
 */
class OpenRouterVisionClient(
    private val httpClient: OkHttpClient = defaultOkHttpClient(),
) {
    @Volatile
    private var cachedWorkingModel: String? = null

    fun getCachedModel(): String? = cachedWorkingModel

    fun seedCachedModel(model: String?) {
        cachedWorkingModel = model?.trim()?.takeIf { it in MODEL_FALLBACK_ORDER }
    }

    fun clearCachedModel() {
        cachedWorkingModel = null
    }

    suspend fun analyzeChartBitmap(
        bitmap: Bitmap,
        apiKey: String,
        timeframe: CandleTimeframe,
        periodKey: String? = null,
        deadlineMillis: Long = System.currentTimeMillis() + DEFAULT_TOTAL_DEADLINE_MS,
        nowMillis: () -> Long = System::currentTimeMillis,
        onModelCacheChanged: ((String?) -> Unit)? = null,
    ): GeminiCallResult = withContext(Dispatchers.IO) {
        val jpegBase64 = try {
            GeminiVisionClient.encodeScaledJpegBase64(bitmap)
        } catch (_: Exception) {
            return@withContext GeminiCallResult.Failure("Could not prepare chart image")
        }
        analyzeEncodedJpeg(
            jpegBase64 = jpegBase64,
            apiKey = apiKey,
            timeframe = timeframe,
            periodKey = periodKey,
            deadlineMillis = deadlineMillis,
            nowMillis = nowMillis,
            onModelCacheChanged = onModelCacheChanged,
        )
    }

    suspend fun analyzeEncodedJpeg(
        jpegBase64: String,
        apiKey: String,
        timeframe: CandleTimeframe,
        periodKey: String? = null,
        deadlineMillis: Long = System.currentTimeMillis() + DEFAULT_TOTAL_DEADLINE_MS,
        nowMillis: () -> Long = System::currentTimeMillis,
        onModelCacheChanged: ((String?) -> Unit)? = null,
    ): GeminiCallResult = withContext(Dispatchers.IO) {
        val cleanedKey = apiKey.trim()
        if (cleanedKey.isEmpty()) {
            return@withContext GeminiCallResult.Failure("Key missing")
        }

        val startMs = nowMillis()
        executeWithFallback(
            periodKey = periodKey,
            nowMillis = nowMillis,
            elapsedStartMillis = startMs,
            deadlineMillis = deadlineMillis,
            maxAttempts = MAX_MODEL_ATTEMPTS,
            minFallbackRemainingMs = MIN_FALLBACK_REMAINING_MS,
            onModelCacheChanged = onModelCacheChanged,
        ) { model, remainingMs ->
            val firstJson = buildRequestPayload(
                model = model,
                jpegBase64 = jpegBase64,
                timeframe = timeframe,
                includeReasoningExclude = true,
            )
            val attemptTimeout = min(PER_ATTEMPT_TIMEOUT_MS, remainingMs).coerceAtLeast(1_000L)
            val firstOutcome = callEndpoint(
                cleanedKey = cleanedKey,
                requestJson = firstJson,
                timeoutMs = attemptTimeout,
            )

            // Tolerant single retry on the SAME model if OpenRouter/model rejects `reasoning` with HTTP 400
            if (firstOutcome is SingleModelOutcome.HttpResponse &&
                isReasoningParamRejected(firstOutcome.code, firstOutcome.body)
            ) {
                val retryRemaining = (deadlineMillis - nowMillis()).coerceAtLeast(0L)
                if (retryRemaining >= MIN_FALLBACK_REMAINING_MS) {
                    val retryJson = buildRequestPayload(
                        model = model,
                        jpegBase64 = jpegBase64,
                        timeframe = timeframe,
                        includeReasoningExclude = false,
                    )
                    val retryTimeout = min(PER_ATTEMPT_TIMEOUT_MS, retryRemaining).coerceAtLeast(1_000L)
                    callEndpoint(
                        cleanedKey = cleanedKey,
                        requestJson = retryJson,
                        timeoutMs = retryTimeout,
                    )
                } else {
                    SingleModelOutcome.TerminalFailure("OpenRouter timed out")
                }
            } else {
                firstOutcome
            }
        }
    }

    internal sealed interface SingleModelOutcome {
        data class HttpResponse(val code: Int, val body: String) : SingleModelOutcome
        data class TerminalFailure(val userMessage: String) : SingleModelOutcome
    }

    internal suspend fun executeWithFallback(
        periodKey: String? = null,
        nowMillis: () -> Long = { 0L },
        elapsedStartMillis: Long = nowMillis(),
        deadlineMillis: Long = Long.MAX_VALUE,
        maxAttempts: Int = MAX_MODEL_ATTEMPTS,
        minFallbackRemainingMs: Long = MIN_FALLBACK_REMAINING_MS,
        onModelCacheChanged: ((String?) -> Unit)? = null,
        extractText: (String) -> String? = Companion::extractMessageContent,
        performCall: suspend (model: String, remainingMs: Long) -> SingleModelOutcome,
    ): GeminiCallResult {
        val candidates = buildCandidateModels(cachedWorkingModel)
            .take(maxAttempts.coerceAtLeast(1))
        var fallbackFailureCount = 0
        var lastFallbackMessage = NO_MODEL_AVAILABLE_MESSAGE
        var attemptsMade = 0

        for (model in candidates) {
            val remainingMs = if (deadlineMillis == Long.MAX_VALUE) {
                PER_ATTEMPT_TIMEOUT_MS
            } else {
                deadlineMillis - nowMillis()
            }
            if (deadlineMillis != Long.MAX_VALUE) {
                if (attemptsMade == 0 && remainingMs <= 0L) {
                    return GeminiCallResult.Failure("OpenRouter timed out")
                }
                if (attemptsMade > 0 && remainingMs < minFallbackRemainingMs) {
                    return GeminiCallResult.Failure("OpenRouter timed out")
                }
            }

            attemptsMade++
            val outcome = performCall(model, remainingMs.coerceAtLeast(1_000L))
            when (outcome) {
                is SingleModelOutcome.TerminalFailure -> {
                    return GeminiCallResult.Failure(outcome.userMessage)
                }
                is SingleModelOutcome.HttpResponse -> {
                    val code = outcome.code
                    val body = outcome.body
                    if (code in 200..299) {
                        val text = extractText(body)
                            ?: return GeminiCallResult.Failure("Bad response from OpenRouter")

                        val finishedAt = nowMillis()
                        val opinion = GeminiJsonParser.parseOpinion(
                            rawText = text,
                            periodKey = periodKey,
                            receivedAtMillis = finishedAt,
                        ) ?: return GeminiCallResult.Failure("Bad response from OpenRouter")

                        if (cachedWorkingModel != model) {
                            cachedWorkingModel = model
                            onModelCacheChanged?.invoke(model)
                        }
                        val elapsed = (finishedAt - elapsedStartMillis).coerceAtLeast(0L)
                        return GeminiCallResult.Success(
                            opinion = opinion,
                            modelUsed = model,
                            provider = GeminiCallResult.Success.PROVIDER_OPENROUTER,
                            elapsedMillis = elapsed,
                        )
                    }

                    if (shouldFallbackToNextModel(code, body)) {
                        fallbackFailureCount++
                        lastFallbackMessage = classifyHttpError(code, body)
                        if (cachedWorkingModel == model) {
                            cachedWorkingModel = null
                            onModelCacheChanged?.invoke(null)
                        }
                        continue
                    }

                    return GeminiCallResult.Failure(classifyHttpError(code, body))
                }
            }
        }

        return if (fallbackFailureCount > 0) {
            GeminiCallResult.Failure(
                if (lastFallbackMessage == "Quota or rate limit reached") {
                    lastFallbackMessage
                } else {
                    NO_MODEL_AVAILABLE_MESSAGE
                },
            )
        } else {
            GeminiCallResult.Failure("OpenRouter request failed")
        }
    }

    private suspend fun callEndpoint(
        cleanedKey: String,
        requestJson: String,
        timeoutMs: Long,
    ): SingleModelOutcome {
        val request = Request.Builder()
            .url(ENDPOINT_URL)
            .header("Authorization", "Bearer $cleanedKey")
            .header("Content-Type", "application/json")
            .post(requestJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val clampedMs = timeoutMs.coerceIn(1_000L, PER_ATTEMPT_TIMEOUT_MS)
        val perCallClient = httpClient.newBuilder()
            .connectTimeout(clampedMs, TimeUnit.MILLISECONDS)
            .readTimeout(clampedMs, TimeUnit.MILLISECONDS)
            .writeTimeout(clampedMs, TimeUnit.MILLISECONDS)
            .callTimeout(clampedMs, TimeUnit.MILLISECONDS)
            .build()

        return try {
            val call = perCallClient.newCall(request)
            suspendCancellableCoroutine { continuation ->
                continuation.invokeOnCancellation {
                    call.cancel()
                }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (!continuation.isActive) return
                        if (call.isCanceled()) {
                            continuation.resume(SingleModelOutcome.TerminalFailure("OpenRouter timed out"))
                            return
                        }
                        val msg = when (e) {
                            is SocketTimeoutException -> "OpenRouter timed out"
                            is UnknownHostException -> "Network error"
                            else -> if (e.message?.contains("timeout", ignoreCase = true) == true ||
                                e.message?.contains("canceled", ignoreCase = true) == true
                            ) {
                                "OpenRouter timed out"
                            } else {
                                "Network error"
                            }
                        }
                        continuation.resume(SingleModelOutcome.TerminalFailure(msg))
                    }

                    override fun onResponse(call: Call, response: Response) {
                        response.use { res ->
                            val body = try {
                                res.body?.string().orEmpty()
                            } catch (e: IOException) {
                                if (!continuation.isActive) return
                                continuation.resume(SingleModelOutcome.TerminalFailure("OpenRouter timed out"))
                                return
                            }
                            if (!continuation.isActive) return
                            continuation.resume(SingleModelOutcome.HttpResponse(code = res.code, body = body))
                        }
                    }
                })
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            SingleModelOutcome.TerminalFailure("OpenRouter request failed")
        }
    }

    private fun buildRequestPayload(
        model: String,
        jpegBase64: String,
        timeframe: CandleTimeframe,
        includeReasoningExclude: Boolean,
    ): String {
        val prompt = GeminiVisionClient.buildPrompt(timeframe)
        val contentArray = JSONArray()
            .put(
                JSONObject()
                    .put("type", "text")
                    .put("text", prompt),
            )
            .put(
                JSONObject()
                    .put("type", "image_url")
                    .put(
                        "image_url",
                        JSONObject().put("url", "data:image/jpeg;base64,$jpegBase64"),
                    ),
            )

        val messages = JSONArray().put(
            JSONObject()
                .put("role", "user")
                .put("content", contentArray),
        )

        val payload = JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("temperature", TEMPERATURE)
            .put("max_tokens", MAX_TOKENS)

        if (includeReasoningExclude) {
            payload.put("reasoning", JSONObject().put("exclude", true))
        }
        return payload.toString()
    }

    companion object {
        const val ENDPOINT_URL = "https://openrouter.ai/api/v1/chat/completions"
        const val NO_MODEL_AVAILABLE_MESSAGE = "No OpenRouter model available"
        const val MAX_TOKENS = 120
        const val TEMPERATURE = 0.1
        const val PER_ATTEMPT_TIMEOUT_MS = 7_000L
        const val DEFAULT_TOTAL_DEADLINE_MS = 20_000L
        const val MAX_MODEL_ATTEMPTS = 3
        const val MIN_FALLBACK_REMAINING_MS = 1_500L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        /**
         * Lightest model first so OpenRouter responds quickly before T-5s.
         */
        val MODEL_FALLBACK_ORDER: List<String> = listOf(
            "google/gemma-4-26b-a4b-it:free",
            "openrouter/free",
            "google/gemma-4-31b-it:free",
            "nvidia/nemotron-3.5-super-vl:free",
        )

        val LIGHTEST_MODELS: Set<String> = setOf(
            "google/gemma-4-26b-a4b-it:free",
        )

        /**
         * Cached model jumps to index 0 ONLY when it is in [LIGHTEST_MODELS].
         * Heavier cached models must NOT jump ahead of the lightest model.
         */
        internal fun buildCandidateModels(preferredModel: String?): List<String> {
            val preferred = preferredModel?.trim()?.takeIf { it in LIGHTEST_MODELS }
            return if (preferred != null) {
                listOf(preferred) + MODEL_FALLBACK_ORDER.filter { it != preferred }
            } else {
                MODEL_FALLBACK_ORDER
            }
        }

        internal fun isReasoningParamRejected(code: Int, body: String): Boolean {
            if (code != 400) return false
            val lower = body.lowercase()
            return lower.contains("reasoning") && (
                lower.contains("unknown") ||
                    lower.contains("invalid") ||
                    lower.contains("not supported") ||
                    lower.contains("unsupported") ||
                    lower.contains("unexpected") ||
                    lower.contains("extra") ||
                    lower.contains("unrecognized")
                )
        }

        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(PER_ATTEMPT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(PER_ATTEMPT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .writeTimeout(PER_ATTEMPT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(PER_ATTEMPT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()

        internal fun isInvalidApiKeyError(code: Int, body: String): Boolean {
            if (code == 401 || code == 403) return true
            if (code == 400) {
                val lower = body.lowercase()
                return lower.contains("invalid api key") ||
                    lower.contains("api key not valid") ||
                    lower.contains("invalid auth")
            }
            return false
        }

        internal fun shouldFallbackToNextModel(code: Int, body: String): Boolean {
            if (isInvalidApiKeyError(code, body)) return false
            if (isReasoningParamRejected(code, body)) return false
            if (code == 404 || code == 429 || code in 500..599) return true
            if (code == 400) {
                val lower = body.lowercase()
                return lower.contains("model not found") ||
                    lower.contains("no endpoints found") ||
                    lower.contains("not a valid model") ||
                    lower.contains("model unavailable") ||
                    (lower.contains("unavailable") && lower.contains("model")) ||
                    lower.contains("provider returned error") ||
                    lower.contains("does not support image") ||
                    lower.contains("image input")
            }
            return false
        }

        internal fun extractMessageContent(responseBody: String): String? {
            val trimmed = responseBody.trim()
            if (trimmed.isEmpty()) return null
            return try {
                val root = JSONObject(trimmed)
                val choices = root.optJSONArray("choices") ?: return null
                if (choices.length() == 0) return null
                val message = choices.optJSONObject(0)?.optJSONObject("message") ?: return null
                val rawContent = message.opt("content") ?: return null
                when (rawContent) {
                    is String -> rawContent.takeIf { it.isNotBlank() }
                    is JSONArray -> {
                        val sb = StringBuilder()
                        for (i in 0 until rawContent.length()) {
                            val item = rawContent.optJSONObject(i) ?: continue
                            val text = item.optString("text", "")
                            if (text.isNotBlank()) {
                                if (sb.isNotEmpty()) sb.append('\n')
                                sb.append(text)
                            }
                        }
                        sb.toString().takeIf { it.isNotBlank() }
                    }
                    else -> null
                }
            } catch (_: Exception) {
                null
            }
        }

        internal fun classifyHttpError(code: Int, body: String): String {
            return when {
                isInvalidApiKeyError(code, body) -> "Invalid API key"
                code == 429 -> "Quota or rate limit reached"
                code == 404 -> "Model unavailable"
                code in 500..599 -> "Provider error"
                shouldFallbackToNextModel(code, body) -> "Model unavailable"
                else -> "OpenRouter error (HTTP $code)"
            }
        }
    }
}
