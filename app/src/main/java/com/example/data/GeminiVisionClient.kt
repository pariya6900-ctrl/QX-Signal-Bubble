package com.example.data

import android.graphics.Bitmap
import android.util.Base64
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
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Lightweight OkHttp REST client calling the Gemini generateContent endpoint with the
 * user's own API key sent strictly in the `x-goog-api-key` header (never in the URL,
 * never logged, and never echoed in user-facing error messages).
 *
 * Automatically tries [MODEL_FALLBACK_ORDER] on HTTP 404 / model-not-found /
 * model-unavailable / not-supported-for-generateContent responses, caching the first
 * working model for subsequent calls.
 */
class GeminiVisionClient(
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
            encodeScaledJpegBase64(bitmap)
        } catch (_: Exception) {
            return@withContext GeminiCallResult.Failure("Could not prepare chart image")
        }

        val requestJson = buildRequestPayload(jpegBase64, timeframe)
        executeWithFallback(
            periodKey = periodKey,
            nowMillis = nowMillis,
            onModelCacheChanged = onModelCacheChanged,
        ) { model ->
            callModelEndpoint(
                model = model,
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
        extractText: (String) -> String? = Companion::extractCandidateText,
        performCall: (model: String) -> SingleModelOutcome,
    ): GeminiCallResult {
        val candidates = buildCandidateModels(cachedWorkingModel)
        var unavailableCount = 0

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
                            ?: return GeminiCallResult.Failure("Bad response from Gemini")

                        val opinion = GeminiJsonParser.parseOpinion(
                            rawText = text,
                            periodKey = periodKey,
                            receivedAtMillis = nowMillis,
                        ) ?: return GeminiCallResult.Failure("Bad response from Gemini")

                        if (cachedWorkingModel != model) {
                            cachedWorkingModel = model
                            onModelCacheChanged?.invoke(model)
                        }
                        return GeminiCallResult.Success(opinion = opinion, modelUsed = model)
                    }

                    if (shouldFallbackToNextModel(code, body)) {
                        unavailableCount++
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

        return if (unavailableCount > 0) {
            GeminiCallResult.Failure(NO_MODEL_AVAILABLE_MESSAGE)
        } else {
            GeminiCallResult.Failure("Gemini request failed")
        }
    }

    private fun callModelEndpoint(
        model: String,
        cleanedKey: String,
        requestJson: String,
    ): SingleModelOutcome {
        val request = Request.Builder()
            .url(endpointForModel(model))
            .header("x-goog-api-key", cleanedKey)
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
            SingleModelOutcome.TerminalFailure("Gemini timed out")
        } catch (_: UnknownHostException) {
            SingleModelOutcome.TerminalFailure("Network error")
        } catch (_: IOException) {
            SingleModelOutcome.TerminalFailure("Network error")
        } catch (_: Exception) {
            SingleModelOutcome.TerminalFailure("Gemini request failed")
        }
    }

    private fun buildRequestPayload(jpegBase64: String, timeframe: CandleTimeframe): String {
        val prompt = buildPrompt(timeframe)
        val parts = JSONArray()
            .put(JSONObject().put("text", prompt))
            .put(
                JSONObject().put(
                    "inline_data",
                    JSONObject()
                        .put("mime_type", "image/jpeg")
                        .put("data", jpegBase64),
                ),
            )

        val contents = JSONArray().put(
            JSONObject()
                .put("role", "user")
                .put("parts", parts),
        )

        val generationConfig = JSONObject()
            .put("temperature", 0.2)
            .put("maxOutputTokens", 160)
            .put("responseMimeType", "application/json")

        return JSONObject()
            .put("contents", contents)
            .put("generationConfig", generationConfig)
            .toString()
    }

    companion object {
        val MODEL_FALLBACK_ORDER: List<String> = listOf(
            "gemini-3.8-flash",
            "gemini-3.6-flash",
            "gemini-3.5-flash-lite",
            "gemini-3.1-flash-lite",
            "gemini-flash-latest",
            "gemini-2.5-flash",
            "gemini-2.0-flash",
            "gemini-2.0-flash-lite",
        )
        const val NO_MODEL_AVAILABLE_MESSAGE = "No Gemini model available for this key"

        private const val MAX_IMAGE_DIMENSION = 960
        private const val JPEG_QUALITY = 75
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        internal fun buildPrompt(timeframe: CandleTimeframe): String {
            return """
                Analyze only the visible Quotex ${timeframe.expiryLabel} candlestick chart in this screenshot.
                Evaluate: trend, nearby support/resistance zones, recent candle patterns, and current candle momentum.
                Policy: Prefer CALL or PUT with honest lower confidence when mixed. Use WAIT only when the chart is truly choppy/unclear or directly against strong support/resistance without a clear breakout/breakdown. Set pullback_warning to true if near strong resistance/support or showing rejection wicks.
                Reply with STRICT JSON only, no extra text:
                {"direction":"CALL"|"PUT"|"WAIT","confidence":0-85,"reason":"very short 2-5 word reason","pullback_warning":true|false}
            """.trimIndent()
        }

        internal fun encodeScaledJpegBase64(source: Bitmap): String {
            val w = source.width.coerceAtLeast(1)
            val h = source.height.coerceAtLeast(1)
            val maxDim = max(w, h)
            val needsScale = maxDim > MAX_IMAGE_DIMENSION
            val target = if (needsScale) {
                val scale = MAX_IMAGE_DIMENSION.toFloat() / maxDim.toFloat()
                val newW = (w * scale).roundToInt().coerceAtLeast(1)
                val newH = (h * scale).roundToInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(source, newW, newH, true)
            } else {
                source
            }

            return try {
                val stream = ByteArrayOutputStream()
                target.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, stream)
                Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
            } finally {
                if (needsScale && !target.isRecycled) {
                    target.recycle()
                }
            }
        }

        internal fun endpointForModel(model: String): String =
            "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"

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
                return lower.contains("api_key_invalid") ||
                    lower.contains("api key not valid") ||
                    lower.contains("invalid api key") ||
                    lower.contains("api key expired")
            }
            return false
        }

        internal fun shouldFallbackToNextModel(code: Int, body: String): Boolean {
            if (isInvalidApiKeyError(code, body)) return false
            if (code == 429 || code in 500..599) return false
            if (code == 404) return true
            if (code == 400) {
                val lower = body.lowercase()
                val mentionsModel = lower.contains("model")
                return (lower.contains("not_found") && mentionsModel) ||
                    (lower.contains("not found") && mentionsModel) ||
                    lower.contains("model_not_found") ||
                    lower.contains("model unavailable") ||
                    (lower.contains("unavailable") && mentionsModel) ||
                    lower.contains("not supported for generatecontent") ||
                    lower.contains("does not support generatecontent")
            }
            return false
        }

        internal fun extractCandidateText(responseBody: String): String? {
            val trimmed = responseBody.trim()
            if (trimmed.isEmpty()) return null
            return try {
                val root = JSONObject(trimmed)
                val candidates = root.optJSONArray("candidates") ?: return null
                if (candidates.length() == 0) return null
                val content = candidates.optJSONObject(0)?.optJSONObject("content") ?: return null
                val parts = content.optJSONArray("parts") ?: return null
                val sb = StringBuilder()
                for (i in 0 until parts.length()) {
                    val partText = parts.optJSONObject(i)?.optString("text", "").orEmpty()
                    if (partText.isNotBlank()) {
                        if (sb.isNotEmpty()) sb.append('\n')
                        sb.append(partText)
                    }
                }
                sb.toString().takeIf { it.isNotBlank() }
            } catch (_: Exception) {
                null
            }
        }

        internal fun classifyHttpError(code: Int, body: String): String {
            return when {
                isInvalidApiKeyError(code, body) -> "Invalid API key"
                code == 429 -> "Quota or rate limit reached"
                shouldFallbackToNextModel(code, body) -> NO_MODEL_AVAILABLE_MESSAGE
                code in 500..599 -> "Gemini server busy"
                else -> "Gemini error (HTTP $code)"
            }
        }
    }
}
