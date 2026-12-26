package com.example.domain

import com.example.model.AnalysisSource
import com.example.model.CheckId
import com.example.model.CheckVote
import com.example.model.SignalCheckResult
import com.example.model.SignalDirection
import com.example.model.SignalResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.max
import kotlin.math.roundToInt

data class GeminiOpinion(
    val direction: SignalDirection,
    val confidencePercent: Int,
    val reason: String,
    val pullbackWarning: Boolean,
    val periodKey: String? = null,
    val receivedAtMillis: Long = 0L,
    val chartClear: Boolean = true,
    val candleCount: Int? = null,
    val nearResistance: Boolean = false,
    val nearSupport: Boolean = false,
    val indicatorVisible: Boolean = false,
    val hasStructuredChecks: Boolean = false,
    val checks: List<SignalCheckResult> = emptyList(),
)

sealed interface GeminiCallResult {
    data class Success(
        val opinion: GeminiOpinion,
        val modelUsed: String = "",
        val provider: String = PROVIDER_GEMINI,
        val elapsedMillis: Long = 0L,
    ) : GeminiCallResult {
        companion object {
            const val PROVIDER_GEMINI = "GEMINI"
            const val PROVIDER_OPENROUTER = "OPENROUTER"
        }
    }
    data class Failure(val userMessage: String) : GeminiCallResult
}

/**
 * Pure Kotlin parser for Gemini / OpenRouter strict JSON opinion response.
 * Tolerates markdown code fences and surrounding prose, clamps confidence to 0..85,
 * parses v1.9 structured Bengali checks, and rejects malformed payloads without throwing.
 */
object GeminiJsonParser {
    const val MIN_CONFIDENCE = 0
    const val MAX_CONFIDENCE = 85
    private const val MAX_REASON_LENGTH = 64
    private const val MAX_CHECK_REASON_BN_LENGTH = 96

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
        val pullbackWarning = parseBool(fields["pullback_warning"], defaultValue = false)
        val chartClear = parseBool(fields["chart_clear"], defaultValue = true)
        val nearResistance = parseBool(fields["near_resistance"], defaultValue = false)
        val nearSupport = parseBool(fields["near_support"], defaultValue = false)
        val candleCount = parseNullableNonNegInt(fields["candle_count"])

        val hasStructuredChecks = fields.containsKey("trend_vote") ||
            fields.containsKey("sr_vote") ||
            fields.containsKey("pattern_vote") ||
            fields.containsKey("trend_reason_bn") ||
            fields.containsKey("sr_reason_bn") ||
            fields.containsKey("pattern_reason_bn")

        val indicatorVisibleRaw = parseBool(fields["indicator_visible"], defaultValue = false)
        val indicatorReasonRaw = sanitizeCheckReasonBn(fields["indicator_reason_bn"].orEmpty())
        val indicatorVoteRaw = parseVote(fields["indicator_vote"], defaultVote = CheckVote.UNAVAILABLE)
        val indicatorUsable = indicatorVisibleRaw &&
            indicatorReasonRaw.isNotEmpty() &&
            indicatorReasonRaw != SignalRuleGate.MSG_INDICATOR_UNAVAILABLE_BN &&
            indicatorVoteRaw != CheckVote.UNAVAILABLE

        val checks = if (hasStructuredChecks || fields.containsKey("indicator_visible")) {
            listOf(
                SignalCheckResult(
                    id = CheckId.TREND,
                    vote = parseVote(fields["trend_vote"], CheckVote.UNAVAILABLE),
                    strongDisagree = parseBool(fields["trend_strong_disagree"], false),
                    reasonBn = sanitizeCheckReasonBn(fields["trend_reason_bn"].orEmpty())
                        .ifEmpty { SignalRuleGate.MSG_INDICATOR_UNAVAILABLE_BN },
                ),
                SignalCheckResult(
                    id = CheckId.SUPPORT_RESISTANCE,
                    vote = parseVote(fields["sr_vote"], CheckVote.UNAVAILABLE),
                    strongDisagree = parseBool(fields["sr_strong_disagree"], false),
                    reasonBn = sanitizeCheckReasonBn(fields["sr_reason_bn"].orEmpty())
                        .ifEmpty { SignalRuleGate.MSG_INDICATOR_UNAVAILABLE_BN },
                ),
                SignalCheckResult(
                    id = CheckId.PATTERN_3_CANDLE,
                    vote = parseVote(fields["pattern_vote"], CheckVote.UNAVAILABLE),
                    strongDisagree = parseBool(fields["pattern_strong_disagree"], false),
                    reasonBn = sanitizeCheckReasonBn(fields["pattern_reason_bn"].orEmpty())
                        .ifEmpty { SignalRuleGate.MSG_INDICATOR_UNAVAILABLE_BN },
                ),
                SignalCheckResult(
                    id = CheckId.INDICATORS,
                    vote = if (indicatorUsable) indicatorVoteRaw else CheckVote.UNAVAILABLE,
                    strongDisagree = if (indicatorUsable) {
                        parseBool(fields["indicator_strong_disagree"], false)
                    } else {
                        false
                    },
                    reasonBn = if (indicatorUsable) {
                        indicatorReasonRaw
                    } else {
                        SignalRuleGate.MSG_INDICATOR_UNAVAILABLE_BN
                    },
                ),
            )
        } else {
            emptyList()
        }

        return GeminiOpinion(
            direction = direction,
            confidencePercent = confidence,
            reason = reasonClean,
            pullbackWarning = pullbackWarning,
            periodKey = periodKey,
            receivedAtMillis = receivedAtMillis,
            chartClear = chartClear,
            candleCount = candleCount,
            nearResistance = nearResistance,
            nearSupport = nearSupport,
            indicatorVisible = indicatorUsable,
            hasStructuredChecks = hasStructuredChecks,
            checks = checks,
        )
    }

    private fun parseBool(raw: String?, defaultValue: Boolean): Boolean {
        return when (raw?.trim()?.lowercase()) {
            "true" -> true
            "false" -> false
            else -> defaultValue
        }
    }

    private fun parseNullableNonNegInt(raw: String?): Int? {
        val trimmed = raw?.trim()?.lowercase() ?: return null
        if (trimmed.isEmpty() || trimmed == "null") return null
        val parsed = trimmed.toDoubleOrNull() ?: return null
        if (parsed.isNaN() || parsed.isInfinite()) return null
        val intVal = parsed.roundToInt()
        return intVal.takeIf { it >= 0 }
    }

    private fun parseVote(raw: String?, defaultVote: CheckVote): CheckVote {
        return when (raw?.trim()?.uppercase()) {
            "CALL", "UP" -> CheckVote.CALL
            "PUT", "DOWN" -> CheckVote.PUT
            "NEUTRAL", "WAIT", "FLAT", "MIXED" -> CheckVote.NEUTRAL
            "UNAVAILABLE", "NONE", "N/A", "NULL" -> CheckVote.UNAVAILABLE
            else -> defaultVote
        }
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
                        'u' -> {
                            if (idx + 4 < input.length) {
                                val hex = input.substring(idx + 1, idx + 5)
                                val code = hex.toIntOrNull(16)
                                if (code != null) {
                                    idx += 4
                                    code.toChar()
                                } else {
                                    'u'
                                }
                            } else {
                                'u'
                            }
                        }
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

    private fun sanitizeCheckReasonBn(raw: String): String {
        val cleaned = raw
            .replace(Regex("[\\r\\n\\t]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.isEmpty() || cleaned.equals("null", ignoreCase = true)) return ""
        return if (cleaned.length > MAX_CHECK_REASON_BN_LENGTH) {
            cleaned.take(MAX_CHECK_REASON_BN_LENGTH).trimEnd()
        } else {
            cleaned
        }
    }
}

/**
 * Combines the on-device local signal with an optional Gemini / OpenRouter opinion
 * while strictly enforcing ALL v1.9 rules in Kotlin regardless of AI output:
 *
 * 1. Unclear chart (local or AI) -> WAIT with Bengali message.
 * 2. Fewer than 20 visible closed candles (local or AI) -> WAIT asking for 20 candles in Bengali.
 * 3. Exact 4-check order: TREND, SUPPORT_RESISTANCE, PATTERN_3_CANDLE, INDICATORS.
 * 4. Check (d) INDICATORS uses AI reading ONLY when visibly readable; else 'দেখা যাচ্ছে না'.
 * 5. CALL just below resistance or PUT just above support -> WAIT + Bengali pullback warning.
 * 6. CALL/PUT ONLY when >= 3 checks agree AND zero checks strongly disagree; else WAIT.
 */
object GeminiSignalCombiner {
    const val AGREE_BOOST_POINTS = 6
    const val DISAGREE_PENALTY_POINTS = 10
    const val OVERRIDE_CONFIDENCE_DIFF = 25
    const val MIN_DIRECTIONAL_CONF = 50
    const val MAX_CONF = 85
    const val GEMINI_PULLBACK_WARNING = "Pullback হতে পারে — সতর্ক থাকুন"

    fun combine(
        localSignal: SignalResult,
        geminiOpinion: GeminiOpinion?,
    ): SignalResult {
        if (geminiOpinion == null) return localSignal

        // If local image is unclear or explicitly has <20 closed candles, NEVER let AI override it.
        if (!localSignal.isChartClear) {
            return localSignal.copy(
                direction = SignalDirection.WAIT,
                confidencePercent = 0,
                failedReasons = listOf(SignalRuleGate.MSG_UNCLEAR_CHART_BN),
                shortReason = "chart unclear",
            )
        }
        if (localSignal.source == AnalysisSource.SCREEN_ANALYSIS &&
            localSignal.visibleClosedCandleCount != null &&
            localSignal.visibleClosedCandleCount < SignalRuleGate.MIN_CLOSED_CANDLES
        ) {
            return localSignal.copy(
                direction = SignalDirection.WAIT,
                confidencePercent = 0,
                shortReason = "show 20+ candles",
            )
        }

        // If AI says chart is unclear -> force WAIT
        if (!geminiOpinion.chartClear) {
            val checks = if (geminiOpinion.checks.isNotEmpty()) {
                SignalRuleGate.normalizeOrderedChecks(geminiOpinion.checks)
            } else {
                SignalRuleGate.normalizeOrderedChecks(localSignal.checkResults)
            }
            return localSignal.copy(
                direction = SignalDirection.WAIT,
                confidencePercent = 0,
                reasons = emptyList(),
                failedReasons = listOf(SignalRuleGate.MSG_UNCLEAR_CHART_BN),
                shortReason = "chart unclear",
                isChartClear = false,
                checkResults = checks,
                checkReasonsBn = checks.map { it.formatLineBn() },
            )
        }

        // If AI reports <20 closed candles -> force WAIT with Bengali prompt
        if (geminiOpinion.candleCount != null &&
            geminiOpinion.candleCount < SignalRuleGate.MIN_CLOSED_CANDLES
        ) {
            val countBn = SignalRuleGate.toBengaliDigits(geminiOpinion.candleCount)
            val msg = "${SignalRuleGate.MSG_NEED_20_CANDLES_BN} (পাওয়া গেছে: ${countBn}টি)"
            val checks = if (geminiOpinion.checks.isNotEmpty()) {
                SignalRuleGate.normalizeOrderedChecks(geminiOpinion.checks)
            } else {
                SignalRuleGate.normalizeOrderedChecks(localSignal.checkResults)
            }
            return localSignal.copy(
                direction = SignalDirection.WAIT,
                confidencePercent = 0,
                reasons = emptyList(),
                failedReasons = listOf(msg),
                shortReason = "show 20+ candles",
                visibleClosedCandleCount = geminiOpinion.candleCount,
                checkResults = checks,
                checkReasonsBn = checks.map { it.formatLineBn() },
            )
        }

        val mergedChecks = mergeChecks(localSignal.checkResults, geminiOpinion)
        val mergedNearResistance = localSignal.nearResistance || geminiOpinion.nearResistance
        val mergedNearSupport = localSignal.nearSupport || geminiOpinion.nearSupport
        val mergedWarning = mergePullbackWarning(
            existingWarning = localSignal.proximityWarning,
            geminiFlagged = geminiOpinion.pullbackWarning,
            nearResistance = mergedNearResistance,
            nearSupport = mergedNearSupport,
        )

        val effectiveCandleCount = localSignal.visibleClosedCandleCount ?: geminiOpinion.candleCount

        // Choose candidate direction & raw confidence before running strict v1.9 gate
        val (proposedDir, proposedConf, baseReasons, baseFailed, baseShortReason) =
            resolveCandidate(localSignal, geminiOpinion, mergedChecks)

        val gate = SignalRuleGate.evaluate(
            visibleClosedCandles = effectiveCandleCount,
            isChartClear = true,
            nearResistance = mergedNearResistance,
            nearSupport = mergedNearSupport,
            checks = mergedChecks,
            proposedDirection = proposedDir,
            proposedConfidence = proposedConf,
            existingPullbackWarningBn = mergedWarning,
        )

        val finalReasons = if (gate.direction != SignalDirection.WAIT) {
            baseReasons.take(3)
        } else {
            emptyList()
        }
        val finalFailed = if (gate.direction == SignalDirection.WAIT) {
            listOfNotNull(gate.blockedReasonBn)
                .ifEmpty { baseFailed.ifEmpty { listOf(SignalRuleGate.MSG_NOT_ENOUGH_AGREE_BN) } }
                .take(2)
        } else {
            baseFailed.take(2)
        }
        val finalShortReason = if (gate.direction == SignalDirection.WAIT) {
            gate.shortReason
        } else {
            baseShortReason.ifBlank { gate.shortReason }
        }

        return localSignal.copy(
            direction = gate.direction,
            confidencePercent = gate.confidencePercent,
            shortReason = finalShortReason,
            reasons = finalReasons,
            failedReasons = finalFailed,
            proximityWarning = gate.proximityWarningBn,
            checkResults = gate.orderedChecks,
            checkReasonsBn = gate.checkReasonsBn,
            visibleClosedCandleCount = effectiveCandleCount,
            isChartClear = true,
            nearResistance = mergedNearResistance,
            nearSupport = mergedNearSupport,
        )
    }

    private fun mergeChecks(
        localChecks: List<SignalCheckResult>,
        opinion: GeminiOpinion,
    ): List<SignalCheckResult> {
        val localById = localChecks.associateBy { it.id }
        val aiById = opinion.checks.associateBy { it.id }

        return SignalRuleGate.CHECK_ORDER.map { id ->
            val local = localById[id]
            val ai = aiById[id]
            when (id) {
                CheckId.INDICATORS -> {
                    // Check (d) uses AI ONLY when visibly readable on chart image; never invent/compute.
                    if (opinion.indicatorVisible &&
                        ai != null &&
                        ai.vote != CheckVote.UNAVAILABLE &&
                        ai.reasonBn.isNotBlank() &&
                        ai.reasonBn.trim() != SignalRuleGate.MSG_INDICATOR_UNAVAILABLE_BN
                    ) {
                        ai
                    } else {
                        SignalCheckResult(
                            id = CheckId.INDICATORS,
                            vote = CheckVote.UNAVAILABLE,
                            strongDisagree = false,
                            reasonBn = SignalRuleGate.MSG_INDICATOR_UNAVAILABLE_BN,
                        )
                    }
                }
                else -> {
                    when {
                        opinion.hasStructuredChecks && ai != null && ai.vote != CheckVote.UNAVAILABLE -> {
                            val combinedStrongDisagree = ai.strongDisagree || (local?.strongDisagree == true)
                            ai.copy(strongDisagree = combinedStrongDisagree)
                        }
                        local != null -> local
                        ai != null -> ai
                        else -> SignalCheckResult(
                            id = id,
                            vote = CheckVote.UNAVAILABLE,
                            strongDisagree = false,
                            reasonBn = SignalRuleGate.MSG_INDICATOR_UNAVAILABLE_BN,
                        )
                    }
                }
            }
        }
    }

    private data class CandidateBundle(
        val direction: SignalDirection,
        val confidence: Int,
        val reasons: List<String>,
        val failedReasons: List<String>,
        val shortReason: String,
    )

    private fun resolveCandidate(
        localSignal: SignalResult,
        opinion: GeminiOpinion,
        mergedChecks: List<SignalCheckResult>,
    ): CandidateBundle {
        val reasons = localSignal.reasons.toMutableList()
        val failedReasons = localSignal.failedReasons.toMutableList()

        if (opinion.direction == SignalDirection.WAIT) {
            return CandidateBundle(
                direction = localSignal.direction,
                confidence = localSignal.confidencePercent,
                reasons = reasons,
                failedReasons = failedReasons,
                shortReason = localSignal.shortReason.orEmpty(),
            )
        }

        val callVotes = mergedChecks.count { it.vote == CheckVote.CALL }
        val putVotes = mergedChecks.count { it.vote == CheckVote.PUT }

        return when {
            localSignal.direction == opinion.direction -> {
                val avg = (localSignal.confidencePercent + opinion.confidencePercent) / 2
                val boosted = max(
                    localSignal.confidencePercent + AGREE_BOOST_POINTS,
                    avg + AGREE_BOOST_POINTS,
                ).coerceIn(MIN_DIRECTIONAL_CONF, MAX_CONF)
                reasons.add(0, "AI agrees: ${opinion.reason}")
                CandidateBundle(
                    direction = opinion.direction,
                    confidence = boosted,
                    reasons = reasons,
                    failedReasons = failedReasons,
                    shortReason = opinion.reason,
                )
            }
            opinion.hasStructuredChecks &&
                ((opinion.direction == SignalDirection.CALL && callVotes >= SignalRuleGate.MIN_AGREEING_CHECKS) ||
                    (opinion.direction == SignalDirection.PUT && putVotes >= SignalRuleGate.MIN_AGREEING_CHECKS)) -> {
                val conf = opinion.confidencePercent.coerceIn(MIN_DIRECTIONAL_CONF, MAX_CONF)
                reasons.add(0, "AI structured checks: ${opinion.reason}")
                CandidateBundle(
                    direction = opinion.direction,
                    confidence = conf,
                    reasons = reasons,
                    failedReasons = failedReasons,
                    shortReason = opinion.reason,
                )
            }
            else -> {
                val diff = opinion.confidencePercent - localSignal.confidencePercent
                if (diff >= OVERRIDE_CONFIDENCE_DIFF) {
                    val overrideConf = opinion.confidencePercent.coerceIn(MIN_DIRECTIONAL_CONF, MAX_CONF)
                    reasons.add(0, "AI override: ${opinion.reason}")
                    CandidateBundle(
                        direction = opinion.direction,
                        confidence = overrideConf,
                        reasons = reasons,
                        failedReasons = failedReasons,
                        shortReason = opinion.reason,
                    )
                } else {
                    val loweredConf = if (localSignal.direction == SignalDirection.WAIT) {
                        0
                    } else {
                        (localSignal.confidencePercent - DISAGREE_PENALTY_POINTS)
                            .coerceIn(MIN_DIRECTIONAL_CONF, MAX_CONF)
                    }
                    failedReasons.add(
                        0,
                        "AI sees ${opinion.direction.name} ${opinion.confidencePercent}%",
                    )
                    CandidateBundle(
                        direction = localSignal.direction,
                        confidence = loweredConf,
                        reasons = reasons,
                        failedReasons = failedReasons,
                        shortReason = localSignal.shortReason.orEmpty(),
                    )
                }
            }
        }
    }

    private fun mergePullbackWarning(
        existingWarning: String?,
        geminiFlagged: Boolean,
        nearResistance: Boolean,
        nearSupport: Boolean,
    ): String? {
        if (!existingWarning.isNullOrBlank()) {
            if (!geminiFlagged || existingWarning.contains("pullback", ignoreCase = true)) {
                return existingWarning
            }
            return "$existingWarning • $GEMINI_PULLBACK_WARNING"
        }
        return when {
            nearResistance -> SignalRuleGate.MSG_RESISTANCE_PULLBACK_BN
            nearSupport -> SignalRuleGate.MSG_SUPPORT_PULLBACK_BN
            geminiFlagged -> GEMINI_PULLBACK_WARNING
            else -> null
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
    const val OPENROUTER_SUCCESS_PREFIX = "AI: OpenRouter "

    fun formatElapsedSeconds(elapsedMillis: Long): Long =
        ((elapsedMillis.coerceAtLeast(0L) + 500L) / 1_000L).coerceAtLeast(1L)

    fun formatSuccessStatus(result: GeminiCallResult.Success): String {
        val model = result.modelUsed.trim()
        val elapsedSec = formatElapsedSeconds(result.elapsedMillis)
        return when (result.provider) {
            GeminiCallResult.Success.PROVIDER_OPENROUTER -> {
                val label = model.ifEmpty { "OpenRouter" }
                if (model.isNotEmpty()) {
                    "$OPENROUTER_SUCCESS_PREFIX$label • ${elapsedSec}s"
                } else {
                    "${COMBINED_PREFIX}OpenRouter • ${elapsedSec}s"
                }
            }
            else -> {
                val label = model.ifEmpty {
                    "${result.opinion.direction.name} ${result.opinion.confidencePercent}%"
                }
                "$COMBINED_PREFIX$label • ${elapsedSec}s"
            }
        }
    }

    fun formatOpenRouterOnlyFailure(reason: String): String {
        return "${COMBINED_PREFIX}OpenRouter ${compactReason(reason)}"
    }

    fun formatCombinedFailure(geminiReason: String, openRouterReason: String): String {
        val g = compactReason(geminiReason)
        val o = compactReason(openRouterReason)
        return "${COMBINED_PREFIX}Gemini $g • OpenRouter $o"
    }

    fun formatGeminiOnlyFailure(reason: String): String {
        return "${COMBINED_PREFIX}Gemini ${compactReason(reason)}"
    }

    fun isWarningStatusText(rawStatusText: String): Boolean {
        val lower = rawStatusText.trim().lowercase()
        if (lower.isEmpty() || lower == "off" || lower == "ready" || lower == "checking...") {
            return false
        }
        return lower.contains("missing") ||
            lower.contains("invalid") ||
            lower.contains("quota") ||
            lower.contains("limit") ||
            lower.contains("error") ||
            lower.contains("timed out") ||
            lower.contains("timeout") ||
            lower.contains("unavailable") ||
            lower.contains("no gemini model") ||
            lower.contains("no openrouter model") ||
            lower.contains("busy") ||
            lower.contains("bad response") ||
            lower.contains("failed") ||
            lower.contains("could not prepare")
    }

    internal fun compactReason(raw: String): String {
        val lower = raw.trim().lowercase()
        return when {
            lower.contains("quota") || lower.contains("rate limit") -> "quota"
            lower.contains("invalid") && lower.contains("key") -> "invalid key"
            lower.contains("key missing") || lower.contains("no key") -> "no key"
            lower.contains("model available") || lower.contains("model unavailable") || lower.contains("not found") ->
                "model unavailable"
            lower.contains("timed out") || lower.contains("timeout") -> "timeout"
            lower.contains("network") -> "network error"
            lower.contains("provider") || lower.contains("server busy") -> "provider error"
            lower.contains("bad response") -> "bad response"
            lower.contains("could not prepare") -> "image error"
            lower.isEmpty() -> "failed"
            else -> lower.take(22)
        }
    }
}

/**
 * Races up to two AI providers (Gemini & OpenRouter) in parallel.
 * Returns the first valid [GeminiCallResult.Success] immediately and cancels the losing job.
 * If both fail or miss [deadlineMillis], returns a failure with an honest combined status line.
 */
suspend fun raceAiProviders(
    deadlineMillis: Long,
    nowMillis: () -> Long = System::currentTimeMillis,
    geminiCall: (suspend () -> GeminiCallResult)?,
    openRouterCall: (suspend () -> GeminiCallResult)?,
): Pair<GeminiCallResult?, String> = coroutineScope {
    val active = mutableListOf<Pair<String, suspend () -> GeminiCallResult>>()
    if (geminiCall != null) active.add(GeminiCallResult.Success.PROVIDER_GEMINI to geminiCall)
    if (openRouterCall != null) active.add(GeminiCallResult.Success.PROVIDER_OPENROUTER to openRouterCall)

    if (active.isEmpty()) return@coroutineScope null to "OFF"

    val remainingMs = (deadlineMillis - nowMillis()).coerceAtLeast(0L)
    if (remainingMs <= 0L) {
        val status = when {
            geminiCall != null && openRouterCall != null ->
                AiProviderStatusFormatter.formatCombinedFailure("timeout", "timeout")
            geminiCall != null ->
                AiProviderStatusFormatter.formatGeminiOnlyFailure("timeout")
            else ->
                AiProviderStatusFormatter.formatOpenRouterOnlyFailure("timeout")
        }
        return@coroutineScope GeminiCallResult.Failure("timeout") to status
    }

    val channel = Channel<Pair<String, GeminiCallResult>>(capacity = active.size)
    val jobs = active.map { (provider, block) ->
        provider to async {
            val outcome = try {
                block()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                GeminiCallResult.Failure("request failed")
            }
            channel.trySend(provider to outcome)
            outcome
        }
    }

    val failures = mutableMapOf<String, String>()
    var winner: GeminiCallResult.Success? = null

    val timedResult = withTimeoutOrNull(remainingMs) {
        var received = 0
        while (received < jobs.size) {
            val (provider, outcome) = channel.receive()
            received++
            if (outcome is GeminiCallResult.Success) {
                winner = outcome
                break
            } else if (outcome is GeminiCallResult.Failure) {
                failures[provider] = outcome.userMessage
            }
        }
        true
    }

    jobs.forEach { (_, job) ->
        if (job.isActive) job.cancel()
    }
    channel.close()

    winner?.let { win ->
        return@coroutineScope win to AiProviderStatusFormatter.formatSuccessStatus(win)
    }

    val gReason = failures[GeminiCallResult.Success.PROVIDER_GEMINI]
        ?: if (timedResult == null) "timeout" else "failed"
    val oReason = failures[GeminiCallResult.Success.PROVIDER_OPENROUTER]
        ?: if (timedResult == null) "timeout" else "failed"

    val status = when {
        geminiCall != null && openRouterCall != null ->
            AiProviderStatusFormatter.formatCombinedFailure(gReason, oReason)
        geminiCall != null ->
            AiProviderStatusFormatter.formatGeminiOnlyFailure(gReason)
        else ->
            AiProviderStatusFormatter.formatOpenRouterOnlyFailure(oReason)
    }
    GeminiCallResult.Failure(status) to status
}
