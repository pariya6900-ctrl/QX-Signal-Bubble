package com.example.data

import android.graphics.Bitmap
import com.example.domain.GeminiCallResult
import com.example.domain.GeminiJsonParser
import com.example.model.CandleTimeframe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * Secondary OkHttp REST client calling the OpenRouter OpenAI-compatible chat completions
 * endpoint with the user's own API key sent strictly in the `Authorization: Bearer <key>`
 * header (never logged, never echoed in errors, never sent anywhere except openrouter.ai).
 *
 * Reuses the exact same prompt and strict JSON opinion parser/semantics as Gemini.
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
        nowMillis: Long = System.currentTimeMillis(),
        onModelCacheChanged: ((String?) -> Unit)? = null,
    ): GeminiCallResult = withContext(Dispatchers.IO) {
        val cleanedKey = apiKey.trim()
        if (cleanedKey.isEmpty()) {
            return@withContext GeminiCallResult.Failure("Key missing")
        }

        val jpegBase64 = try {
            GeminiVisionClient.encodeScaledJpegBase64(bitmap)
        } catch (_: Exception) {
            return@withContext GeminiCallResult.Failure("Could not prepare chart image")
        }

        executeWithFallback(
            periodKey = periodKey,
            nowMillis = nowMillis,
            onModelCacheChanged = onModelCacheChanged,
        ) { model ->
            val requestJson = buildRequestPayload(
                model = model,
                jpegBase64 = jpegBase64,
                timeframe = timeframe,
            )
            callEndpoint(
                cleanedKey = cleanedKey,
                requestJson = requestJson,
            )
        }
    }

    internal sealed interface SingleModelOutcome {
        data class HttpResponse(val code: Int, val body: String) : SingleModelOutcome
        data class TerminalFailure(val userMessage: String) : SingleModelOutcome
    }

    internal fun executeWithFallback(
        periodKey: String? = null,
        nowMillis: Long = 0L,
        onModelCacheChanged: ((String?) -> Unit)? = null,
        extractText: (String) -> String? = Companion::extractMessageContent,
        performCall: (model: String) -> SingleModelOutcome,
    ): GeminiCallResult {
        val candidates = buildCandidateModels(cachedWorkingModel)
        var fallbackFailureCount = 0
        var lastFallbackMessage = NO_MODEL_AVAILABLE_MESSAGE

        for (model in candidates) {
            val outcome = performCall(model)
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

                        val opinion = GeminiJsonParser.parseOpinion(
                            rawText = text,
                            periodKey = periodKey,
                            receivedAtMillis = nowMillis,
                        ) ?: return GeminiCallResult.Failure("Bad response from OpenRouter")

                        if (cachedWorkingModel != model) {
                            cachedWorkingModel = model
                            onModelCacheChanged?.invoke(model)
                        }
                        return GeminiCallResult.Success(
                            opinion = opinion,
                            modelUsed = model,
                            provider = GeminiCallResult.Success.PROVIDER_OPENROUTER,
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

    private fun callEndpoint(
        cleanedKey: String,
        requestJson: String,
    ): SingleModelOutcome {
        val request = Request.Builder()
            .url(ENDPOINT_URL)
            .header("Authorization", "Bearer $cleanedKey")
            .header("Content-Type", "application/json")
            .post(requestJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return try {
            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                SingleModelOutcome.HttpResponse(code = response.code, body = body)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SocketTimeoutException) {
            SingleModelOutcome.TerminalFailure("OpenRouter timed out")
        } catch (_: UnknownHostException) {
            SingleModelOutcome.TerminalFailure("Network error")
        } catch (_: IOException) {
            SingleModelOutcome.TerminalFailure("Network error")
        } catch (_: Exception) {
            SingleModelOutcome.TerminalFailure("OpenRouter request failed")
        }
    }

    private fun buildRequestPayload(
        model: String,
        jpegBase64: String,
        timeframe: CandleTimeframe,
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

        return JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("temperature", 0)
            .put("max_tokens", MAX_TOKENS)
            .toString()
    }

    companion object {
        const val ENDPOINT_URL = "https://openrouter.ai/api/v1/chat/completions"
        const val NO_MODEL_AVAILABLE_MESSAGE = "No OpenRouter model available"
        private const val MAX_TOKENS = 200
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        val MODEL_FALLBACK_ORDER: List<String> = listOf(
            "nvidia/nemotron-3.5-super-vl:free",
            "google/gemma-4-31b-it:free",
            "google/gemma-4-26b-a4b-it:free",
            "openrouter/free",
        )

        internal fun buildCandidateModels(preferredModel: String?): List<String> {
            val preferred = preferredModel?.trim()?.takeIf { it in MODEL_FALLBACK_ORDER }
            return if (preferred != null) {
                listOf(preferred) + MODEL_FALLBACK_ORDER.filter { it != preferred }
            } else {
                MODEL_FALLBACK_ORDER
            }
        }

        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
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
            if (code == 404 || code == 429 || code in 500..599) return true
            if (code == 400) {
                val lower = body.lowercase()
                return lower.contains("model not found") ||
                    lower.contains("no endpoints found") ||
                    lower.contains("not a valid model") ||
                    lower.contains("model unavailable") ||
                    lower.contains("unavailable") && lower.contains("model") ||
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
