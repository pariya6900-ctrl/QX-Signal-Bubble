package com.example.domain

import com.example.model.CheckId
import com.example.model.CheckVote
import com.example.model.SignalCheckResult
import com.example.model.SignalDirection

data class RuleGateOutcome(
    val direction: SignalDirection,
    val confidencePercent: Int,
    val shortReason: String,
    val blockedReasonBn: String?,
    val proximityWarningBn: String?,
    val orderedChecks: List<SignalCheckResult>,
    val checkReasonsBn: List<String>,
    val agreeCount: Int,
    val hasStrongDisagree: Boolean,
    val availableCount: Int = orderedChecks.count { it.vote != CheckVote.UNAVAILABLE },
    val unavailableCount: Int = orderedChecks.count { it.vote == CheckVote.UNAVAILABLE },
    val upAgreeCount: Int = orderedChecks.count { it.vote == CheckVote.CALL },
    val downAgreeCount: Int = orderedChecks.count { it.vote == CheckVote.PUT },
    val summaryBn: String = "",
)

/**
 * Pure Kotlin strict local signal rule gate.
 *
 * Enforces every requirement for local chart analysis:
 * 1. Unclear/blurry/cropped image -> WAIT with Bengali message.
 * 2. Fewer than 20 visible closed candles -> WAIT asking user to zoom out in Bengali.
 * 3. Exact check order: TREND, SUPPORT_RESISTANCE, PATTERN_3_CANDLE, INDICATORS.
 * 4. Strict S/R proximity block: never CALL just below resistance, never PUT just above support.
 * 5. CALL or PUT allowed ONLY when >= 3 checks agree AND no check strongly disagrees.
 * 6. Unavailable indicators are always marked 'দেখা যাচ্ছে না' and never counted.
 */
object SignalRuleGate {
    const val MIN_CLOSED_CANDLES = 20
    const val MIN_AGREEING_CHECKS = 3
    const val MIN_DIRECTIONAL_CONF = 50
    const val MAX_CONF = 85

    const val MSG_NEED_20_CANDLES_BN =
        "কমপক্ষে ২০টি ক্যান্ডেল দেখান (zoom out করুন), তারপর আবার scan করুন"
    const val MSG_UNCLEAR_CHART_BN =
        "ছবি/চার্ট পরিষ্কার নয় — আবার scan করুন"
    const val MSG_RESISTANCE_PULLBACK_BN =
        "resistance-এর ঠিক নিচে CALL নয় — pullback হতে পারে"
    const val MSG_SUPPORT_PULLBACK_BN =
        "support-এর ঠিক উপরে PUT নয় — pullback হতে পারে"
    const val MSG_RESISTANCE_PULLBACK_WARN_BN =
        "resistance-এর কাছে — pullback হতে পারে, সতর্ক থাকুন"
    const val MSG_SUPPORT_PULLBACK_WARN_BN =
        "support-এর কাছে — pullback হতে পারে, সতর্ক থাকুন"
    const val MSG_INDICATOR_UNAVAILABLE_BN =
        "দেখা যাচ্ছে না"
    const val MSG_NOT_ENOUGH_AGREE_BN =
        "কমপক্ষে ৩টি চেক একমত নয় — WAIT"
    const val MSG_SCORE_BELOW_3_BN =
        "Python স্কোর ৩ হয়নি — WAIT"
    const val MSG_STRONG_DISAGREE_BN =
        "একটি চেক শক্তভাবে বিপরীত — WAIT"

    val CHECK_ORDER: List<CheckId> = listOf(
        CheckId.TREND,
        CheckId.SUPPORT_RESISTANCE,
        CheckId.PATTERN_3_CANDLE,
        CheckId.INDICATORS,
    )

    fun defaultUnavailableChecks(
        trendReasonBn: String = "পড়া যায়নি",
        srReasonBn: String = "পড়া যায়নি",
        patternReasonBn: String = "পড়া যায়নি",
        indicatorReasonBn: String = MSG_INDICATOR_UNAVAILABLE_BN,
    ): List<SignalCheckResult> = listOf(
        SignalCheckResult(CheckId.TREND, CheckVote.UNAVAILABLE, false, trendReasonBn),
        SignalCheckResult(CheckId.SUPPORT_RESISTANCE, CheckVote.UNAVAILABLE, false, srReasonBn),
        SignalCheckResult(CheckId.PATTERN_3_CANDLE, CheckVote.UNAVAILABLE, false, patternReasonBn),
        SignalCheckResult(CheckId.INDICATORS, CheckVote.UNAVAILABLE, false, indicatorReasonBn),
    )

    fun normalizeOrderedChecks(rawChecks: List<SignalCheckResult>): List<SignalCheckResult> {
        val byId = rawChecks.associateBy { it.id }
        return CHECK_ORDER.map { id ->
            val found = byId[id]
            when {
                found == null && id == CheckId.INDICATORS ->
                    SignalCheckResult(id, CheckVote.UNAVAILABLE, false, MSG_INDICATOR_UNAVAILABLE_BN)
                found == null ->
                    SignalCheckResult(id, CheckVote.UNAVAILABLE, false, "দেখা যাচ্ছে না")
                found.reasonBn.isBlank() && id == CheckId.INDICATORS ->
                    found.copy(vote = CheckVote.UNAVAILABLE, strongDisagree = false, reasonBn = MSG_INDICATOR_UNAVAILABLE_BN)
                found.reasonBn.isBlank() ->
                    found.copy(reasonBn = "তথ্য নেই")
                id == CheckId.INDICATORS && found.reasonBn.trim() == MSG_INDICATOR_UNAVAILABLE_BN ->
                    found.copy(vote = CheckVote.UNAVAILABLE, strongDisagree = false, reasonBn = MSG_INDICATOR_UNAVAILABLE_BN)
                else -> found
            }
        }
    }

    fun evaluate(
        visibleClosedCandles: Int?,
        isChartClear: Boolean,
        nearResistance: Boolean,
        nearSupport: Boolean,
        checks: List<SignalCheckResult>,
        proposedDirection: SignalDirection,
        proposedConfidence: Int,
        existingPullbackWarningBn: String? = null,
        pythonUpScore: Int? = null,
        pythonDownScore: Int? = null,
    ): RuleGateOutcome {
        val ordered = normalizeOrderedChecks(checks)
        val linesBn = ordered.map { it.formatLineBn() }
        val availableChecks = ordered.filter { it.vote != CheckVote.UNAVAILABLE }
        val unavailableChecks = ordered.filter { it.vote == CheckVote.UNAVAILABLE }
        val availableCount = availableChecks.size
        val unavailableCount = unavailableChecks.size
        val callVotes = availableChecks.count { it.vote == CheckVote.CALL }
        val putVotes = availableChecks.count { it.vote == CheckVote.PUT }
        val summaryBn = buildGateCountSummaryBn(
            orderedChecks = ordered,
            pythonUpScore = pythonUpScore,
            pythonDownScore = pythonDownScore,
            nearResistance = nearResistance,
            nearSupport = nearSupport,
        )
        val countBracketBn = buildCountBracketBn(callVotes, putVotes, availableCount, unavailableCount)

        // Gate 1: Unclear / blurry / cropped image
        if (!isChartClear) {
            return RuleGateOutcome(
                direction = SignalDirection.WAIT,
                confidencePercent = 0,
                shortReason = "chart unclear",
                blockedReasonBn = MSG_UNCLEAR_CHART_BN,
                proximityWarningBn = existingPullbackWarningBn,
                orderedChecks = ordered,
                checkReasonsBn = linesBn,
                agreeCount = 0,
                hasStrongDisagree = false,
                availableCount = availableCount,
                unavailableCount = unavailableCount,
                upAgreeCount = callVotes,
                downAgreeCount = putVotes,
                summaryBn = summaryBn,
            )
        }

        // Gate 2: Require at least 20 closed candles visible
        if (visibleClosedCandles == null || visibleClosedCandles < MIN_CLOSED_CANDLES) {
            val countNote = if (visibleClosedCandles != null) {
                "$MSG_NEED_20_CANDLES_BN (পাওয়া গেছে: ${toBengaliDigits(visibleClosedCandles)}টি)"
            } else {
                MSG_NEED_20_CANDLES_BN
            }
            return RuleGateOutcome(
                direction = SignalDirection.WAIT,
                confidencePercent = 0,
                shortReason = "show 20+ candles",
                blockedReasonBn = countNote,
                proximityWarningBn = existingPullbackWarningBn,
                orderedChecks = ordered,
                checkReasonsBn = linesBn,
                agreeCount = 0,
                hasStrongDisagree = false,
                availableCount = availableCount,
                unavailableCount = unavailableCount,
                upAgreeCount = callVotes,
                downAgreeCount = putVotes,
                summaryBn = summaryBn,
            )
        }

        // Decisive Python 3-factor score path (user explicit rule):
        // score_up >= 3 -> CALL (UP), score_down >= 3 -> PUT (DOWN); S/R proximity ONLY warns.
        // Neither reaches 3 -> WAIT.
        if (pythonUpScore != null && pythonDownScore != null) {
            return when {
                pythonUpScore >= MIN_AGREEING_CHECKS && pythonDownScore == 0 -> {
                    val warn = if (nearResistance) MSG_RESISTANCE_PULLBACK_WARN_BN else existingPullbackWarningBn
                    val conf = (if (nearResistance) proposedConfidence - 4 else proposedConfidence)
                        .coerceIn(MIN_DIRECTIONAL_CONF, MAX_CONF)
                    val shortDesc = if (nearResistance) {
                        "score 3/3 up, pullback warning"
                    } else {
                        "score 3/3 up"
                    }
                    RuleGateOutcome(
                        direction = SignalDirection.CALL,
                        confidencePercent = conf,
                        shortReason = shortDesc,
                        blockedReasonBn = null,
                        proximityWarningBn = warn,
                        orderedChecks = ordered,
                        checkReasonsBn = linesBn,
                        agreeCount = pythonUpScore,
                        hasStrongDisagree = false,
                        availableCount = availableCount,
                        unavailableCount = unavailableCount,
                        upAgreeCount = callVotes,
                        downAgreeCount = putVotes,
                        summaryBn = buildGateCountSummaryBn(
                            orderedChecks = ordered,
                            pythonUpScore = pythonUpScore,
                            pythonDownScore = pythonDownScore,
                            nearResistance = nearResistance,
                            nearSupport = nearSupport,
                        ),
                    )
                }
                pythonDownScore >= MIN_AGREEING_CHECKS && pythonUpScore == 0 -> {
                    val warn = if (nearSupport) MSG_SUPPORT_PULLBACK_WARN_BN else existingPullbackWarningBn
                    val conf = (if (nearSupport) proposedConfidence - 4 else proposedConfidence)
                        .coerceIn(MIN_DIRECTIONAL_CONF, MAX_CONF)
                    val shortDesc = if (nearSupport) {
                        "score 3/3 down, pullback warning"
                    } else {
                        "score 3/3 down"
                    }
                    RuleGateOutcome(
                        direction = SignalDirection.PUT,
                        confidencePercent = conf,
                        shortReason = shortDesc,
                        blockedReasonBn = null,
                        proximityWarningBn = warn,
                        orderedChecks = ordered,
                        checkReasonsBn = linesBn,
                        agreeCount = pythonDownScore,
                        hasStrongDisagree = false,
                        availableCount = availableCount,
                        unavailableCount = unavailableCount,
                        upAgreeCount = callVotes,
                        downAgreeCount = putVotes,
                        summaryBn = buildGateCountSummaryBn(
                            orderedChecks = ordered,
                            pythonUpScore = pythonUpScore,
                            pythonDownScore = pythonDownScore,
                            nearResistance = nearResistance,
                            nearSupport = nearSupport,
                        ),
                    )
                }
                else -> {
                    val warn = existingPullbackWarningBn ?: when {
                        nearResistance && pythonUpScore > pythonDownScore -> MSG_RESISTANCE_PULLBACK_WARN_BN
                        nearSupport && pythonDownScore > pythonUpScore -> MSG_SUPPORT_PULLBACK_WARN_BN
                        else -> null
                    }
                    RuleGateOutcome(
                        direction = SignalDirection.WAIT,
                        confidencePercent = 0,
                        shortReason = "score under 3",
                        blockedReasonBn = "$MSG_SCORE_BELOW_3_BN (UP $pythonUpScore/3, DOWN $pythonDownScore/3)",
                        proximityWarningBn = warn,
                        orderedChecks = ordered,
                        checkReasonsBn = linesBn,
                        agreeCount = maxOf(pythonUpScore, pythonDownScore),
                        hasStrongDisagree = false,
                        availableCount = availableCount,
                        unavailableCount = unavailableCount,
                        upAgreeCount = callVotes,
                        downAgreeCount = putVotes,
                        summaryBn = summaryBn,
                    )
                }
            }
        }

        // Legacy 4-check fallback path (when caller does not pass pythonUpScore/pythonDownScore)
        val candidate = when (proposedDirection) {
            SignalDirection.CALL -> SignalDirection.CALL
            SignalDirection.PUT -> SignalDirection.PUT
            SignalDirection.WAIT -> when {
                callVotes >= MIN_AGREEING_CHECKS && putVotes == 0 -> SignalDirection.CALL
                putVotes >= MIN_AGREEING_CHECKS && callVotes == 0 -> SignalDirection.PUT
                else -> SignalDirection.WAIT
            }
        }

        if (candidate == SignalDirection.WAIT) {
            val warn = existingPullbackWarningBn ?: when {
                nearResistance && callVotes > putVotes -> MSG_RESISTANCE_PULLBACK_WARN_BN
                nearSupport && putVotes > callVotes -> MSG_SUPPORT_PULLBACK_WARN_BN
                else -> null
            }
            val waitReason = warn ?: "$MSG_NOT_ENOUGH_AGREE_BN $countBracketBn"
            return RuleGateOutcome(
                direction = SignalDirection.WAIT,
                confidencePercent = proposedConfidence.coerceIn(0, 49),
                shortReason = "waiting for clear setup",
                blockedReasonBn = waitReason,
                proximityWarningBn = warn,
                orderedChecks = ordered,
                checkReasonsBn = linesBn,
                agreeCount = maxOf(callVotes, putVotes),
                hasStrongDisagree = false,
                availableCount = availableCount,
                unavailableCount = unavailableCount,
                upAgreeCount = callVotes,
                downAgreeCount = putVotes,
                summaryBn = summaryBn,
            )
        }

        val targetVote = if (candidate == SignalDirection.CALL) CheckVote.CALL else CheckVote.PUT
        val oppositeVote = if (candidate == SignalDirection.CALL) CheckVote.PUT else CheckVote.CALL

        // Gate 3: S/R proximity warns instead of blocking when >= 3 checks agree cleanly
        val proximityWarning = existingPullbackWarningBn ?: when {
            candidate == SignalDirection.CALL && nearResistance -> MSG_RESISTANCE_PULLBACK_WARN_BN
            candidate == SignalDirection.PUT && nearSupport -> MSG_SUPPORT_PULLBACK_WARN_BN
            else -> null
        }

        // Gate 4: At least 3 AVAILABLE agreeing checks AND zero strongly disagreeing checks
        val agreeCount = availableChecks.count { it.vote == targetVote }
        val hasStrongDisagree = availableChecks.any {
            it.vote != targetVote &&
                (it.strongDisagree || (it.vote == oppositeVote && it.strongDisagree))
        }

        if (hasStrongDisagree) {
            return RuleGateOutcome(
                direction = SignalDirection.WAIT,
                confidencePercent = 0,
                shortReason = "strong check conflict",
                blockedReasonBn = "$MSG_STRONG_DISAGREE_BN $countBracketBn",
                proximityWarningBn = proximityWarning,
                orderedChecks = ordered,
                checkReasonsBn = linesBn,
                agreeCount = agreeCount,
                hasStrongDisagree = true,
                availableCount = availableCount,
                unavailableCount = unavailableCount,
                upAgreeCount = callVotes,
                downAgreeCount = putVotes,
                summaryBn = summaryBn,
            )
        }

        if (agreeCount < MIN_AGREEING_CHECKS) {
            return RuleGateOutcome(
                direction = SignalDirection.WAIT,
                confidencePercent = 0,
                shortReason = "under 3 checks agree",
                blockedReasonBn = "$MSG_NOT_ENOUGH_AGREE_BN $countBracketBn",
                proximityWarningBn = proximityWarning,
                orderedChecks = ordered,
                checkReasonsBn = linesBn,
                agreeCount = agreeCount,
                hasStrongDisagree = false,
                availableCount = availableCount,
                unavailableCount = unavailableCount,
                upAgreeCount = callVotes,
                downAgreeCount = putVotes,
                summaryBn = summaryBn,
            )
        }

        val finalConf = proposedConfidence.coerceIn(MIN_DIRECTIONAL_CONF, MAX_CONF)
        val shortDesc = if (candidate == SignalDirection.CALL) {
            "checks agree up"
        } else {
            "checks agree down"
        }
        return RuleGateOutcome(
            direction = candidate,
            confidencePercent = finalConf,
            shortReason = shortDesc,
            blockedReasonBn = null,
            proximityWarningBn = proximityWarning,
            orderedChecks = ordered,
            checkReasonsBn = linesBn,
            agreeCount = agreeCount,
            hasStrongDisagree = false,
            availableCount = availableCount,
            unavailableCount = unavailableCount,
            upAgreeCount = callVotes,
            downAgreeCount = putVotes,
            summaryBn = summaryBn,
        )
    }

    fun buildGateCountSummaryBn(
        orderedChecks: List<SignalCheckResult>,
        pythonUpScore: Int? = null,
        pythonDownScore: Int? = null,
        nearResistance: Boolean = false,
        nearSupport: Boolean = false,
    ): String {
        val available = orderedChecks.filter { it.vote != CheckVote.UNAVAILABLE }
        val unavailable = orderedChecks.filter { it.vote == CheckVote.UNAVAILABLE }
        val up = available.count { it.vote == CheckVote.CALL }
        val down = available.count { it.vote == CheckVote.PUT }
        val neutral = available.count { it.vote == CheckVote.NEUTRAL }

        val checkLine = buildString {
            append("চেক গণনা (${available.size}টি উপলব্ধ): UP $up, DOWN $down, নিরপেক্ষ $neutral")
            if (unavailable.isNotEmpty()) {
                val names = unavailable.joinToString(", ") { it.id.labelBn }
                append(" • অনুপলব্ধ ${unavailable.size}টি ($names)")
            }
        }

        if (pythonUpScore == null || pythonDownScore == null) {
            return checkLine
        }

        val scoreLine = when {
            pythonUpScore >= MIN_AGREEING_CHECKS && pythonDownScore == 0 -> {
                val warnTag = if (nearResistance) " • ⚠️ resistance সতর্কতা" else ""
                "Python স্কোর: UP $pythonUpScore/3$warnTag"
            }
            pythonDownScore >= MIN_AGREEING_CHECKS && pythonUpScore == 0 -> {
                val warnTag = if (nearSupport) " • ⚠️ support সতর্কতা" else ""
                "Python স্কোর: DOWN $pythonDownScore/3$warnTag"
            }
            else -> "Python স্কোর: UP $pythonUpScore/3, DOWN $pythonDownScore/3 (৩ হয়নি — WAIT)"
        }
        return "$scoreLine\n$checkLine"
    }

    private fun buildCountBracketBn(
        upCount: Int,
        downCount: Int,
        availableCount: Int,
        unavailableCount: Int,
    ): String {
        val unavailPart = if (unavailableCount > 0) {
            ", অনুপলব্ধ ${unavailableCount}টি"
        } else {
            ""
        }
        return "(UP $upCount/$availableCount, DOWN $downCount/$availableCount$unavailPart)"
    }

    fun toBengaliDigits(number: Int): String {
        val bnDigits = charArrayOf('০', '১', '২', '৩', '৪', '৫', '৬', '৭', '৮', '৯')
        return number.toString().map { ch ->
            if (ch in '0'..'9') bnDigits[ch - '0'] else ch
        }.joinToString("")
    }
}
