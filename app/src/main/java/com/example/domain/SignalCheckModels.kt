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
)

/**
 * Pure Kotlin strict v1.9 signal rule gate.
 *
 * Enforces every requirement regardless of AI or pattern output:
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
    const val MSG_INDICATOR_UNAVAILABLE_BN =
        "দেখা যাচ্ছে না"
    const val MSG_NOT_ENOUGH_AGREE_BN =
        "কমপক্ষে ৩টি চেক একমত নয় — WAIT"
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
    ): RuleGateOutcome {
        val ordered = normalizeOrderedChecks(checks)
        val linesBn = ordered.map { it.formatLineBn() }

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
            )
        }

        // Determine candidate direction from proposed direction, or majority vote if proposed is WAIT
        val callVotes = ordered.count { it.vote == CheckVote.CALL }
        val putVotes = ordered.count { it.vote == CheckVote.PUT }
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
                nearResistance && callVotes > putVotes -> MSG_RESISTANCE_PULLBACK_BN
                nearSupport && putVotes > callVotes -> MSG_SUPPORT_PULLBACK_BN
                else -> null
            }
            return RuleGateOutcome(
                direction = SignalDirection.WAIT,
                confidencePercent = proposedConfidence.coerceIn(0, 49),
                shortReason = "waiting for clear setup",
                blockedReasonBn = warn ?: MSG_NOT_ENOUGH_AGREE_BN,
                proximityWarningBn = warn,
                orderedChecks = ordered,
                checkReasonsBn = linesBn,
                agreeCount = maxOf(callVotes, putVotes),
                hasStrongDisagree = false,
            )
        }

        val targetVote = if (candidate == SignalDirection.CALL) CheckVote.CALL else CheckVote.PUT
        val oppositeVote = if (candidate == SignalDirection.CALL) CheckVote.PUT else CheckVote.CALL

        // Gate 3: Strict S/R proximity block (no CALL just below resistance, no PUT just above support)
        if (candidate == SignalDirection.CALL && nearResistance) {
            return RuleGateOutcome(
                direction = SignalDirection.WAIT,
                confidencePercent = 0,
                shortReason = "near resistance",
                blockedReasonBn = MSG_RESISTANCE_PULLBACK_BN,
                proximityWarningBn = MSG_RESISTANCE_PULLBACK_BN,
                orderedChecks = ordered,
                checkReasonsBn = linesBn,
                agreeCount = ordered.count { it.vote == targetVote },
                hasStrongDisagree = true,
            )
        }
        if (candidate == SignalDirection.PUT && nearSupport) {
            return RuleGateOutcome(
                direction = SignalDirection.WAIT,
                confidencePercent = 0,
                shortReason = "near support",
                blockedReasonBn = MSG_SUPPORT_PULLBACK_BN,
                proximityWarningBn = MSG_SUPPORT_PULLBACK_BN,
                orderedChecks = ordered,
                checkReasonsBn = linesBn,
                agreeCount = ordered.count { it.vote == targetVote },
                hasStrongDisagree = true,
            )
        }

        // Gate 4: At least 3 agreeing checks AND zero strongly disagreeing checks
        val agreeCount = ordered.count { it.vote == targetVote }
        val hasStrongDisagree = ordered.any {
            it.vote != CheckVote.UNAVAILABLE &&
                it.vote != targetVote &&
                (it.strongDisagree || (it.vote == oppositeVote && it.strongDisagree))
        }

        if (hasStrongDisagree) {
            return RuleGateOutcome(
                direction = SignalDirection.WAIT,
                confidencePercent = 0,
                shortReason = "strong check conflict",
                blockedReasonBn = MSG_STRONG_DISAGREE_BN,
                proximityWarningBn = existingPullbackWarningBn,
                orderedChecks = ordered,
                checkReasonsBn = linesBn,
                agreeCount = agreeCount,
                hasStrongDisagree = true,
            )
        }

        if (agreeCount < MIN_AGREEING_CHECKS) {
            return RuleGateOutcome(
                direction = SignalDirection.WAIT,
                confidencePercent = 0,
                shortReason = "under 3 checks agree",
                blockedReasonBn = "$MSG_NOT_ENOUGH_AGREE_BN (${toBengaliDigits(agreeCount)}/৪)",
                proximityWarningBn = existingPullbackWarningBn,
                orderedChecks = ordered,
                checkReasonsBn = linesBn,
                agreeCount = agreeCount,
                hasStrongDisagree = false,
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
            proximityWarningBn = existingPullbackWarningBn,
            orderedChecks = ordered,
            checkReasonsBn = linesBn,
            agreeCount = agreeCount,
            hasStrongDisagree = false,
        )
    }

    fun toBengaliDigits(number: Int): String {
        val bnDigits = charArrayOf('০', '১', '২', '৩', '৪', '৫', '৬', '৭', '৮', '৯')
        return number.toString().map { ch ->
            if (ch in '0'..'9') bnDigits[ch - '0'] else ch
        }.joinToString("")
    }
}
