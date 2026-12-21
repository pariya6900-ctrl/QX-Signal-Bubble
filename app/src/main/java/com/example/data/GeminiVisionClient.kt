package com.example.data

import android.graphics.Bitmap
import android.util.Base64
import com.example.domain.GeminiCallResult
import com.example.domain.GeminiJsonParser
import com.example.model.CandleTimeframe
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
 */
class GeminiVisionClient(
    private val httpClient: OkHttpClient = defaultOkHttpClient(),
) {
    suspend fun analyzeChartBitmap(
        bitmap: Bitmap,
        apiKey: String,
        timeframe: CandleTimeframe,
        periodKey: String? = null,
        nowMillis: Long = System.currentTimeMillis(),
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
        val request = Request.Builder()
            .url(ENDPOINT_URL)
            .header("x-goog-api-key", cleanedKey)
            .header("Content-Type", "application/json")
            .post(requestJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        try {
            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext GeminiCallResult.Failure(
                        classifyHttpError(response.code, body),
                    )
                }
                val text = extractCandidateText(body)
                    ?: return@withContext GeminiCallResult.Failure("Bad response from Gemini")

                val opinion = GeminiJsonParser.parseOpinion(
                    rawText = text,
                    periodKey = periodKey,
                    receivedAtMillis = nowMillis,
                ) ?: return@withContext GeminiCallResult.Failure("Bad response from Gemini")

                GeminiCallResult.Success(opinion)
            }
        } catch (_: SocketTimeoutException) {
            GeminiCallResult.Failure("Gemini timed out")
        } catch (_: UnknownHostException) {
            GeminiCallResult.Failure("Network error")
        } catch (_: IOException) {
            GeminiCallResult.Failure("Network error")
        } catch (_: Exception) {
            GeminiCallResult.Failure("Gemini request failed")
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

    private fun buildPrompt(timeframe: CandleTimeframe): String {
        return """
            Analyze only the visible Quotex ${timeframe.expiryLabel} candlestick chart in this screenshot.
            Evaluate: trend, nearby support/resistance zones, recent candle patterns, and current candle momentum.
            Policy: Prefer CALL or PUT with honest lower confidence when mixed. Use WAIT only when the chart is truly choppy/unclear or directly against strong support/resistance without a clear breakout/breakdown. Set pullback_warning to true if near strong resistance/support or showing rejection wicks.
            Reply with STRICT JSON only, no extra text:
            {"direction":"CALL"|"PUT"|"WAIT","confidence":0-85,"reason":"very short 2-5 word reason","pullback_warning":true|false}
        """.trimIndent()
    }

    private fun extractCandidateText(responseBody: String): String? {
        return try {
            val root = JSONObject(responseBody)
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

    private fun encodeScaledJpegBase64(source: Bitmap): String {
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

    companion object {
        const val MODEL_NAME = "gemini-2.5-flash"
        const val ENDPOINT_URL =
            "https://generativelanguage.googleapis.com/v1beta/models/$MODEL_NAME:generateContent"
        private const val MAX_IMAGE_DIMENSION = 960
        private const val JPEG_QUALITY = 75
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build()

        internal fun classifyHttpError(code: Int, body: String): String {
            val lower = body.lowercase()
            return when {
                code == 401 || code == 403 -> "Invalid API key"
                code == 400 && (lower.contains("api_key_invalid") || lower.contains("api key not valid")) ->
                    "Invalid API key"
                code == 429 -> "Quota or rate limit reached"
                code == 404 -> "Model unavailable"
                code in 500..599 -> "Gemini server busy"
                else -> "Gemini error (HTTP $code)"
            }
        }
    }
}
