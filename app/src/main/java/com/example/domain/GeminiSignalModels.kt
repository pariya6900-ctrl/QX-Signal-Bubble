package com.example.domain

import com.example.model.SignalDirection
import com.example.model.SignalResult
import kotlin.math.max
import kotlin.math.roundToInt

data class GeminiOpinion(
    val direction: SignalDirection,
    val confidencePercent: Int,
    val reason: String,
    val pullbackWarning: Boolean,
    val periodKey: String? = null,
    val receivedAtMillis: Long = 0L,
)

sealed interface GeminiCallResult {
    data class Success(
        val opinion: GeminiOpinion,
        val modelUsed: String = "",
        val provider: String = PROVIDER_GEMINI,
    ) : GeminiCallResult {
        companion object {
            const val PROVIDER_GEMINI = "GEMINI"
            const val PROVIDER_OPENROUTER = "OPENROUTER"
        }
    }
    data class Failure(val userMessage: String) : GeminiCallResult
}

/**
 * Pure Kotlin parser for Gemini's strict JSON opinion response.
 * Tolerates markdown code fences and surrounding prose, clamps confidence to 0..85,
 * and rejects invalid directions or malformed payloads safely without throwing.
 */
object GeminiJsonParser {
    const val MIN_CONFIDENCE = 0
    const val MAX_CONFIDENCE = 85
    private const val MAX_REASON_LENGTH = 64

    fun parseOpinion(
        rawText: String,
        periodKey: String? = null,
        receivedAtMillis: Long = 0L,
    ): GeminiOpinion? {
        val json = extractJsonObject(rawText) ?: return null
        val fields = parseFlatJsonFields(json) ?: return null

        val dirRaw = fields["direction"]?.trim()?.uppercase() ?: return null
        val direction = when (dirRaw) {
            "CALL", "UP" -> SignalDirection.CALL
            "PUT", "DOWN" -> SignalDirection.PUT
            "WAIT" -> SignalDirection.WAIT
            else -> return null
        }

        val confRaw = fields["confidence"]?.trim() ?: return null
        val confDouble = confRaw.toDoubleOrNull() ?: return null
        if (confDouble.isNaN() || confDouble.isInfinite()) return null
        val confidence = confDouble.roundToInt().coerceIn(MIN_CONFIDENCE, MAX_CONFIDENCE)

        val reasonClean = sanitizeReason(fields["reason"].orEmpty())
        val pullbackRaw = fields["pullback_warning"]?.trim()?.lowercase()
        val pullbackWarning = pullbackRaw == "true"

        return GeminiOpinion(
            direction = direction,
            confidencePercent = confidence,
            reason = reasonClean,
            pullbackWarning = pullbackWarning,
            periodKey = periodKey,
            receivedAtMillis = receivedAtMillis,
        )
    }

    internal fun extractJsonObject(rawText: String): String? {
        val stripped = rawText
            .replace(Regex("```[a-zA-Z]*"), "")
            .replace("```", "")
            .trim()

        val start = stripped.indexOf('{')
        if (start < 0) return null

        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until stripped.length) {
            val ch = stripped[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return stripped.substring(start, i + 1)
                        }
                    }
                }
            }
        }
        return null
    }

    private fun parseFlatJsonFields(json: String): Map<String, String>? {
        if (json.length < 2 || json.first() != '{' || json.last() != '}') return null
        val content = json.substring(1, json.length - 1).trim()
        if (content.isEmpty()) return emptyMap()

        val result = mutableMapOf<String, String>()
        var idx = 0
        while (idx < content.length) {
            while (idx < content.length && (content[idx].isWhitespace() || content[idx] == ',')) idx++
            if (idx >= content.length) break

            val keyRes = readQuotedString(content, idx) ?: return null
            val key = keyRes.first
            idx = keyRes.second

            while (idx < content.length && content[idx].isWhitespace()) idx++
            if (idx >= content.length || content[idx] != ':') return null
            idx++
            while (idx < content.length && content[idx].isWhitespace()) idx++
            if (idx >= content.length) return null

            val value: String
            if (content[idx] == '"') {
                val valRes = readQuotedString(content, idx) ?: return null
                value = valRes.first
                idx = valRes.second
            } else {
                val startVal = idx
                while (idx < content.length && content[idx] != ',' && content[idx] != '}') idx++
                value = content.substring(startVal, idx).trim()
                if (value.isEmpty()) return null
            }
            result[key.lowercase()] = value
        }
        return result
    }

    private fun readQuotedString(input: String, startIndex: Int): Pair<String, Int>? {
        if (startIndex >= input.length || input[startIndex] != '"') return null
        val sb = StringBuilder()
        var idx = startIndex + 1
        var escaped = false
        while (idx < input.length) {
            val ch = input[idx]
            if (escaped) {
                sb.append(
                    when (ch) {
                        '"' -> '"'
                        '\\' -> '\\'
                        '/' -> '/'
                        'n' -> ' '
                        'r' -> ' '
                        't' -> ' '
                        else -> ch
                    },
                )
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else if (ch == '"') {
                return sb.toString() to (idx + 1)
            } else {
                sb.append(ch)
            }
            idx++
        }
        return null
    }

    private fun sanitizeReason(raw: String): String {
        val cleaned = raw
            .replace(Regex("[\\r\\n\\t]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.isEmpty()) return "chart setup"
        return if (cleaned.length > MAX_REASON_LENGTH) {
            cleaned.take(MAX_REASON_LENGTH).trimEnd()
        } else {
            cleaned
        }
    }
}

/**
 * Combines the on-device local signal with an optional Gemini opinion for the same candle.
 * Rules:
 * - No Gemini opinion or Gemini says WAIT: keep local direction & confidence (attach pullback warning if flagged).
 * - Agree (same CALL/PUT): boost confidence modestly (cap 85) and use Gemini's short reason.
 * - Disagree: lower confidence and keep local direction unless Gemini confidence is >= 25 points higher,
 *   in which case follow Gemini.
 * - Always preserve/add pullback warning when Gemini flags pullback_warning = true.
 */
object GeminiSignalCombiner {
    const val AGREE_BOOST_POINTS = 6
    const val DISAGREE_PENALTY_POINTS = 10
    const val OVERRIDE_CONFIDENCE_DIFF = 25
    const val MIN_DIRECTIONAL_CONF = 50
    const val MAX_CONF = 85
    const val GEMINI_PULLBACK_WARNING = "Pullback warning (Gemini)"

    fun combine(
        localSignal: SignalResult,
        geminiOpinion: GeminiOpinion?,
    ): SignalResult {
        if (geminiOpinion == null) return localSignal

        val mergedWarning = mergePullbackWarning(
            existingWarning = localSignal.proximityWarning,
            geminiFlagged = geminiOpinion.pullbackWarning,
        )

        // Gemini says WAIT: fall back to local signal only (still surface pullback warning if flagged)
        if (geminiOpinion.direction == SignalDirection.WAIT) {
            return if (mergedWarning != localSignal.proximityWarning) {
                localSignal.copy(proximityWarning = mergedWarning)
            } else {
                localSignal
            }
        }

        val reasons = localSignal.reasons.toMutableList()
        val failedReasons = localSignal.failedReasons.toMutableList()

        return when {
            // Agreement on CALL or PUT
            localSignal.direction == geminiOpinion.direction -> {
                val avg = (localSignal.confidencePercent + geminiOpinion.confidencePercent) / 2
                val boosted = max(
                    localSignal.confidencePercent + AGREE_BOOST_POINTS,
                    avg + AGREE_BOOST_POINTS,
                ).coerceIn(MIN_DIRECTIONAL_CONF, MAX_CONF)
                reasons.add(0, "Gemini agrees: ${geminiOpinion.reason}")
                localSignal.copy(
                    confidencePercent = boosted,
                    shortReason = geminiOpinion.reason,
                    reasons = reasons.take(3),
                    proximityWarning = mergedWarning,
                )
            }

            // Disagreement (CALL vs PUT, or local WAIT vs Gemini CALL/PUT)
            else -> {
                val diff = geminiOpinion.confidencePercent - localSignal.confidencePercent
                if (diff >= OVERRIDE_CONFIDENCE_DIFF) {
                    val overrideConf = geminiOpinion.confidencePercent.coerceIn(MIN_DIRECTIONAL_CONF, MAX_CONF)
                    reasons.add(0, "Gemini override: ${geminiOpinion.reason}")
                    localSignal.copy(
                        direction = geminiOpinion.direction,
                        confidencePercent = overrideConf,
                        shortReason = geminiOpinion.reason,
                        reasons = reasons.take(3),
                        failedReasons = failedReasons.take(2),
                        proximityWarning = mergedWarning,
                    )
                } else {
                    val loweredConf = if (localSignal.direction == SignalDirection.WAIT) {
                        localSignal.confidencePercent
                    } else {
                        (localSignal.confidencePercent - DISAGREE_PENALTY_POINTS)
                            .coerceIn(MIN_DIRECTIONAL_CONF, MAX_CONF)
                    }
                    failedReasons.add(
                        0,
                        "Gemini sees ${geminiOpinion.direction.name} ${geminiOpinion.confidencePercent}%",
                    )
                    localSignal.copy(
                        confidencePercent = loweredConf,
                        failedReasons = failedReasons.take(2),
                        proximityWarning = mergedWarning,
                    )
                }
            }
        }
    }

    private fun mergePullbackWarning(
        existingWarning: String?,
        geminiFlagged: Boolean,
    ): String? {
        if (!geminiFlagged) return existingWarning
        if (existingWarning.isNullOrBlank()) return GEMINI_PULLBACK_WARNING
        return if (existingWarning.contains("pullback", ignoreCase = true)) {
            existingWarning
        } else {
            "$existingWarning • $GEMINI_PULLBACK_WARNING"
        }
    }
}

/**
 * Pure Kotlin helper formatting honest, concise status strings for the bubble overlay
 * and settings cards across Gemini and OpenRouter providers.
 */
object AiProviderStatusFormatter {
    const val OPENROUTER_PREFIX = "OPENROUTER • "
    const val COMBINED_PREFIX = "AI: "

    fun formatSuccessStatus(result: GeminiCallResult.Success): String {
        val model = result.modelUsed.trim()
        return when (result.provider) {
            GeminiCallResult.Success.PROVIDER_OPENROUTER -> {
                if (model.isNotEmpty()) "$OPENROUTER_PREFIX$model" else "OPENROUTER"
            }
            else -> {
                model.ifEmpty {
                    "${result.opinion.direction.name} ${result.opinion.confidencePercent}%"
                }
            }
        }
    }

    fun formatOpenRouterOnlyFailure(reason: String): String {
        return "$OPENROUTER_PREFIX${reason.trim().ifEmpty { "Request failed" }}"
    }

    fun formatCombinedFailure(geminiReason: String, openRouterReason: String): String {
        val g = compactReason(geminiReason)
        val o = compactReason(openRouterReason)
        return "${COMBINED_PREFIX}Gemini $g • OpenRouter $o"
    }

    internal fun compactReason(raw: String): String {
        val lower = raw.trim().lowercase()
        return when {
            lower.contains("quota") || lower.contains("rate limit") -> "quota"
            lower.contains("invalid") && lower.contains("key") -> "invalid key"
            lower.contains("key missing") -> "no key"
            lower.contains("model available") || lower.contains("model unavailable") || lower.contains("not found") ->
                "model unavailable"
            lower.contains("timed out") || lower.contains("timeout") -> "timeout"
            lower.contains("network") -> "network error"
            lower.contains("provider") || lower.contains("server busy") -> "provider error"
            lower.contains("bad response") -> "bad response"
            lower.isEmpty() -> "failed"
            else -> lower.take(22)
        }
    }
}
