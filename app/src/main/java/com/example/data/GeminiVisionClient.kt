package com.example.data

import android.graphics.Bitmap
import android.util.Base64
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
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Lightweight OkHttp REST client calling the Gemini generateContent endpoint with the
 * user's own API key sent strictly in the `x-goog-api-key` header (never in the URL,
 * never logged, and never echoed in user-facing error messages).
 *
 * v1.8 speed improvements:
 * - Fast Flash-Lite models tried first; cached full-Flash never jumps ahead of Flash-Lite.
 * - Cropped chart-only AI image (max 640px wide, JPEG quality 60), shared across providers.
 * - Short 7s per-attempt timeout clamped to deadline, max 3 model attempts per candle.
 * - Minimal/zero thinking config with tolerant single HTTP 400 retry without it.
 * - Fully cancellable OkHttp async calls so racing cancels the loser immediately.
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
        deadlineMillis: Long = System.currentTimeMillis() + DEFAULT_TOTAL_DEADLINE_MS,
        nowMillis: () -> Long = System::currentTimeMillis,
        onModelCacheChanged: ((String?) -> Unit)? = null,
    ): GeminiCallResult = withContext(Dispatchers.IO) {
        val jpegBase64 = try {
            encodeScaledJpegBase64(bitmap)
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
            val includeThinking = thinkingConfigForModel(model) != null
            val firstJson = buildRequestPayload(
                model = model,
                jpegBase64 = jpegBase64,
                timeframe = timeframe,
                includeThinkingConfig = includeThinking,
            )
            val attemptTimeout = min(PER_ATTEMPT_TIMEOUT_MS, remainingMs).coerceAtLeast(1_000L)
            val firstOutcome = callModelEndpoint(
                model = model,
                cleanedKey = cleanedKey,
                requestJson = firstJson,
                timeoutMs = attemptTimeout,
            )

            // If a model rejects thinkingConfig with HTTP 400, retry the SAME model once without it
            // (do NOT treat that as model-unavailable).
            if (includeThinking &&
                firstOutcome is SingleModelOutcome.HttpResponse &&
                isThinkingParamRejected(firstOutcome.code, firstOutcome.body)
            ) {
                val retryRemaining = (deadlineMillis - nowMillis()).coerceAtLeast(0L)
                if (retryRemaining >= MIN_FALLBACK_REMAINING_MS) {
                    val retryJson = buildRequestPayload(
                        model = model,
                        jpegBase64 = jpegBase64,
                        timeframe = timeframe,
                        includeThinkingConfig = false,
                    )
                    val retryTimeout = min(PER_ATTEMPT_TIMEOUT_MS, retryRemaining).coerceAtLeast(1_000L)
                    callModelEndpoint(
                        model = model,
                        cleanedKey = cleanedKey,
                        requestJson = retryJson,
                        timeoutMs = retryTimeout,
                    )
                } else {
                    SingleModelOutcome.TerminalFailure("Gemini timed out")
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
        extractText: (String) -> String? = Companion::extractCandidateText,
        performCall: suspend (model: String, remainingMs: Long) -> SingleModelOutcome,
    ): GeminiCallResult {
        val candidates = buildCandidateModels(cachedWorkingModel)
            .take(maxAttempts.coerceAtLeast(1))
        var unavailableCount = 0
        var attemptsMade = 0

        for (model in candidates) {
            val remainingMs = if (deadlineMillis == Long.MAX_VALUE) {
                PER_ATTEMPT_TIMEOUT_MS
            } else {
                deadlineMillis - nowMillis()
            }
            if (deadlineMillis != Long.MAX_VALUE) {
                if (attemptsMade == 0 && remainingMs <= 0L) {
                    return GeminiCallResult.Failure("Gemini timed out")
                }
                if (attemptsMade > 0 && remainingMs < minFallbackRemainingMs) {
                    return GeminiCallResult.Failure(
                        if (unavailableCount > 0) "Gemini timed out" else "Gemini timed out",
                    )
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
                            ?: return GeminiCallResult.Failure("Bad response from Gemini")

                        val finishedAt = nowMillis()
                        val opinion = GeminiJsonParser.parseOpinion(
                            rawText = text,
                            periodKey = periodKey,
                            receivedAtMillis = finishedAt,
                        ) ?: return GeminiCallResult.Failure("Bad response from Gemini")

                        if (cachedWorkingModel != model) {
                            cachedWorkingModel = model
                            onModelCacheChanged?.invoke(model)
                        }
                        val elapsed = (finishedAt - elapsedStartMillis).coerceAtLeast(0L)
                        return GeminiCallResult.Success(
                            opinion = opinion,
                            modelUsed = model,
                            provider = GeminiCallResult.Success.PROVIDER_GEMINI,
                            elapsedMillis = elapsed,
                        )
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

    private suspend fun callModelEndpoint(
        model: String,
        cleanedKey: String,
        requestJson: String,
        timeoutMs: Long,
    ): SingleModelOutcome {
        val request = Request.Builder()
            .url(endpointForModel(model))
            .header("x-goog-api-key", cleanedKey)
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
                            continuation.resume(SingleModelOutcome.TerminalFailure("Gemini timed out"))
                            return
                        }
                        val msg = when (e) {
                            is SocketTimeoutException -> "Gemini timed out"
                            is UnknownHostException -> "Network error"
                            else -> if (e.message?.contains("timeout", ignoreCase = true) == true ||
                                e.message?.contains("canceled", ignoreCase = true) == true
                            ) {
                                "Gemini timed out"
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
                                continuation.resume(SingleModelOutcome.TerminalFailure("Gemini timed out"))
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
            SingleModelOutcome.TerminalFailure("Gemini request failed")
        }
    }

    private fun buildRequestPayload(
        model: String,
        jpegBase64: String,
        timeframe: CandleTimeframe,
        includeThinkingConfig: Boolean,
    ): String {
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
            .put("temperature", TEMPERATURE)
            .put("maxOutputTokens", MAX_OUTPUT_TOKENS)
            .put("responseMimeType", "application/json")

        if (includeThinkingConfig) {
            thinkingConfigForModel(model)?.let { cfg ->
                val obj = JSONObject()
                cfg.thinkingLevel?.let { obj.put("thinkingLevel", it) }
                cfg.thinkingBudget?.let { obj.put("thinkingBudget", it) }
                generationConfig.put("thinkingConfig", obj)
            }
        }

        return JSONObject()
            .put("contents", contents)
            .put("generationConfig", generationConfig)
            .toString()
    }

    data class AiCropBounds(
        val left: Int,
        val top: Int,
        val width: Int,
        val height: Int,
    )

    data class ThinkingConfigSpec(
        val thinkingLevel: String? = null,
        val thinkingBudget: Int? = null,
    )

    companion object {
        /**
         * Fastest Flash-Lite models first so vision opinions finish before T-5s.
         */
        val MODEL_FALLBACK_ORDER: List<String> = listOf(
            "gemini-3.5-flash-lite",
            "gemini-3.1-flash-lite",
            "gemini-2.0-flash-lite",
            "gemini-3.8-flash",
            "gemini-3.6-flash",
            "gemini-flash-latest",
            "gemini-2.5-flash",
            "gemini-2.0-flash",
        )

        val FAST_LITE_MODELS: Set<String> = setOf(
            "gemini-3.5-flash-lite",
            "gemini-3.1-flash-lite",
            "gemini-2.0-flash-lite",
        )

        const val NO_MODEL_AVAILABLE_MESSAGE = "No Gemini model available for this key"

        const val AI_MAX_WIDTH = 640
        const val AI_JPEG_QUALITY = 60
        const val PER_ATTEMPT_TIMEOUT_MS = 7_000L
        const val DEFAULT_TOTAL_DEADLINE_MS = 20_000L
        const val MAX_MODEL_ATTEMPTS = 3
        const val MIN_FALLBACK_REMAINING_MS = 1_500L
        const val MAX_OUTPUT_TOKENS = 420
        const val TEMPERATURE = 0.1

        // Preserve candles, top pair header, right price axis, and bottom RSI/MACD panel
        const val CROP_LEFT_FRAC = 0.01f
        const val CROP_RIGHT_FRAC = 0.99f
        const val CROP_TOP_FRAC = 0.08f
        const val CROP_BOTTOM_FRAC = 0.86f

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        internal fun buildPrompt(timeframe: CandleTimeframe): String {
            return """
                Analyze ONLY the visible Quotex ${timeframe.expiryLabel} candlestick chart in this screenshot.
                STRICT RULES:
                1. ALWAYS ignore the rightmost live, unclosed (still-forming) candle. Base every check ONLY on closed candles.
                2. Count visible CLOSED candles carefully (do NOT guess or invent). If fewer than 30 closed candles are visible, set direction="WAIT" and reason="show 30+ candles".
                3. If the image/chart is blurry, cropped, unclear, or candles/levels cannot be read reliably, set chart_clear=false and direction="WAIT".
                4. NEVER invent prices, indicator values, candle counts, S/R levels, or pair names.
                5. Evaluate checks in this EXACT order with short Bengali reasons:
                   (a) Trend (uptrend/downtrend/sideways)
                   (b) Support/Resistance (nearby levels, rejection, bounce). NEVER give CALL just below resistance (near_resistance=true) and NEVER give PUT just above support (near_support=true); set pullback_warning=true.
                   (c) Last 3 closed-candle patterns (wicks, bodies, engulfing, pin bar/hammer, shooting star, doji, marubozu, rejection wicks).
                   (d) RSI/EMA/MACD ONLY if visibly readable on the screenshot. If NOT visible, set indicator_visible=false, indicator_vote="UNAVAILABLE", indicator_reason_bn="দেখা যাচ্ছে না".
                6. Answer CALL or PUT ONLY when at least 3 checks agree on that direction AND no check strongly disagrees. Otherwise answer WAIT.
                Reply with STRICT JSON only, no markdown or extra text:
                {"direction":"CALL"|"PUT"|"WAIT","confidence":0-85,"chart_clear":true|false,"candle_count":int,"near_resistance":true|false,"near_support":true|false,"pullback_warning":true|false,"reason":"short 2-5 word reason","trend_vote":"CALL"|"PUT"|"NEUTRAL","trend_strong_disagree":true|false,"trend_reason_bn":"সংক্ষিপ্ত বাংলা কারণ","sr_vote":"CALL"|"PUT"|"NEUTRAL","sr_strong_disagree":true|false,"sr_reason_bn":"সংক্ষিপ্ত বাংলা কারণ","pattern_vote":"CALL"|"PUT"|"NEUTRAL","pattern_strong_disagree":true|false,"pattern_reason_bn":"সংক্ষিপ্ত বাংলা কারণ","indicator_visible":true|false,"indicator_vote":"CALL"|"PUT"|"NEUTRAL"|"UNAVAILABLE","indicator_strong_disagree":true|false,"indicator_reason_bn":"দেখা যাচ্ছে না"}
            """.trimIndent()
        }

        internal fun computeAiCropBounds(sourceWidth: Int, sourceHeight: Int): AiCropBounds {
            val w = sourceWidth.coerceAtLeast(1)
            val h = sourceHeight.coerceAtLeast(1)
            val left = (w * CROP_LEFT_FRAC).roundToInt().coerceIn(0, (w - 1).coerceAtLeast(0))
            val right = (w * CROP_RIGHT_FRAC).roundToInt().coerceIn(left + 1, w)
            val top = (h * CROP_TOP_FRAC).roundToInt().coerceIn(0, (h - 1).coerceAtLeast(0))
            val bottom = (h * CROP_BOTTOM_FRAC).roundToInt().coerceIn(top + 1, h)
            return AiCropBounds(
                left = left,
                top = top,
                width = (right - left).coerceAtLeast(1),
                height = (bottom - top).coerceAtLeast(1),
            )
        }

        internal fun computeScaledDimensions(
            width: Int,
            height: Int,
            maxWidth: Int = AI_MAX_WIDTH,
        ): Pair<Int, Int> {
            val w = width.coerceAtLeast(1)
            val h = height.coerceAtLeast(1)
            val targetMaxW = maxWidth.coerceAtLeast(1)
            if (w <= targetMaxW) return w to h
            val scale = targetMaxW.toFloat() / w.toFloat()
            val newW = targetMaxW
            val newH = (h * scale).roundToInt().coerceAtLeast(1)
            return newW to newH
        }

        internal fun encodeScaledJpegBase64(source: Bitmap): String {
            val bounds = computeAiCropBounds(source.width, source.height)
            val needsCrop = bounds.left != 0 || bounds.top != 0 ||
                bounds.width != source.width || bounds.height != source.height

            val cropped = if (needsCrop) {
                Bitmap.createBitmap(source, bounds.left, bounds.top, bounds.width, bounds.height)
            } else {
                source
            }

            val (scaledW, scaledH) = computeScaledDimensions(cropped.width, cropped.height, AI_MAX_WIDTH)
            val needsScale = scaledW != cropped.width || scaledH != cropped.height
            val target = if (needsScale) {
                Bitmap.createScaledBitmap(cropped, scaledW, scaledH, true)
            } else {
                cropped
            }

            return try {
                val stream = ByteArrayOutputStream()
                target.compress(Bitmap.CompressFormat.JPEG, AI_JPEG_QUALITY, stream)
                Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
            } finally {
                if (needsScale && target !== cropped && !target.isRecycled) {
                    target.recycle()
                }
                if (needsCrop && cropped !== source && !cropped.isRecycled) {
                    cropped.recycle()
                }
            }
        }

        internal fun endpointForModel(model: String): String =
            "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"

        /**
         * Cached model jumps to index 0 ONLY when it is in [FAST_LITE_MODELS].
         * A cached full-Flash model must NOT jump ahead of Flash-Lite models.
         */
        internal fun buildCandidateModels(preferredModel: String?): List<String> {
            val preferred = preferredModel?.trim()?.takeIf { it in FAST_LITE_MODELS }
            return if (preferred != null) {
                listOf(preferred) + MODEL_FALLBACK_ORDER.filter { it != preferred }
            } else {
                MODEL_FALLBACK_ORDER
            }
        }

        internal fun thinkingConfigForModel(model: String): ThinkingConfigSpec? {
            val lower = model.trim().lowercase()
            return when {
                lower.startsWith("gemini-3") || lower == "gemini-flash-latest" ->
                    ThinkingConfigSpec(thinkingLevel = "minimal")
                lower.startsWith("gemini-2.5") ->
                    ThinkingConfigSpec(thinkingBudget = 0)
                else -> null
            }
        }

        internal fun isThinkingParamRejected(code: Int, body: String): Boolean {
            if (code != 400) return false
            val lower = body.lowercase()
            return lower.contains("thinkingconfig") ||
                lower.contains("thinking_config") ||
                lower.contains("thinkinglevel") ||
                lower.contains("thinking_level") ||
                lower.contains("thinkingbudget") ||
                lower.contains("thinking_budget") ||
                (lower.contains("thinking") && (
                    lower.contains("unknown") ||
                        lower.contains("invalid") ||
                        lower.contains("not supported") ||
                        lower.contains("unexpected") ||
                        lower.contains("cannot find field")
                    ))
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
                return lower.contains("api_key_invalid") ||
                    lower.contains("api key not valid") ||
                    lower.contains("invalid api key") ||
                    lower.contains("api key expired")
            }
            return false
        }

        internal fun shouldFallbackToNextModel(code: Int, body: String): Boolean {
            if (isInvalidApiKeyError(code, body)) return false
            if (isThinkingParamRejected(code, body)) return false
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
