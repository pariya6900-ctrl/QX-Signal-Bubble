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
 * 4. Python 3-factor score is decisive: score 3 -> CALL/PUT, below 3 -> WAIT.
 * 5. RSI(14) extreme gate: RSI > 68 (overbought) or RSI < 32 (oversold) forces WAIT.
 * 6. ADX(14) gate (when >=28 candles and valid): ADX < 20 forces WAIT even at score 3;
 *    ADX 20–<25 allows score 3 with a medium-trend caution; ADX >= 25 marks strong trend.
 * 7. S/R proximity and <=0.25 ATR distance WARN ONLY (never block score 3).
 * 8. Unavailable indicators/ADX/ATR are always honestly labeled in Bengali and never invented.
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
        adxState: AdxState? = null,
        srDistanceInfo: SrDistanceInfo? = null,
        rsi14: Double? = null,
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
            adxState = adxState,
            srDistanceInfo = srDistanceInfo,
            rsi14 = rsi14,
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

        // Balanced v1.16 Python 3-factor score path:
        // 1. RSI > 68 (overbought) or RSI < 32 (oversold) -> ALWAYS WAIT with Bengali reason.
        // 2. score_up >= 3 (down == 0) / score_down >= 3 (up == 0):
        //    - ADX(14) < 20 (when available from 28+ candles) -> WAIT.
        //    - ADX(14) 20–<25 -> ALLOW with medium-trend caution.
        //    - ADX(14) >= 25 -> ALLOW with strong-trend note.
        //    - Missing ADX (<28 candles) -> ALLOW with honest Bengali note.
        //    - S/R within 0.25 ATR or zone proximity -> WARNING ONLY (never blocks score 3).
        // 3. Score < 3 -> WAIT.
        if (pythonUpScore != null && pythonDownScore != null) {
            val validRsi = rsi14?.takeIf { it.isFinite() }
            if (validRsi != null && validRsi > LocalConfluenceScorer.RSI_OVERBOUGHT_WAIT) {
                val rsiFmt = TrendAndSrMetrics.formatOneDecimal(validRsi)
                val warn = existingPullbackWarningBn ?: when {
                    nearResistance && pythonUpScore > pythonDownScore -> MSG_RESISTANCE_PULLBACK_WARN_BN
                    nearSupport && pythonDownScore > pythonUpScore -> MSG_SUPPORT_PULLBACK_WARN_BN
                    else -> null
                }
                return RuleGateOutcome(
                    direction = SignalDirection.WAIT,
                    confidencePercent = 0,
                    shortReason = "rsi $rsiFmt overbought wait",
                    blockedReasonBn = "RSI(14) $rsiFmt (>68) — overbought, তাই WAIT",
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
            if (validRsi != null && validRsi < LocalConfluenceScorer.RSI_OVERSOLD_WAIT) {
                val rsiFmt = TrendAndSrMetrics.formatOneDecimal(validRsi)
                val warn = existingPullbackWarningBn ?: when {
                    nearResistance && pythonUpScore > pythonDownScore -> MSG_RESISTANCE_PULLBACK_WARN_BN
                    nearSupport && pythonDownScore > pythonUpScore -> MSG_SUPPORT_PULLBACK_WARN_BN
                    else -> null
                }
                return RuleGateOutcome(
                    direction = SignalDirection.WAIT,
                    confidencePercent = 0,
                    shortReason = "rsi $rsiFmt oversold wait",
                    blockedReasonBn = "RSI(14) $rsiFmt (<32) — oversold, তাই WAIT",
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

            return when {
                pythonUpScore >= MIN_AGREEING_CHECKS && pythonDownScore == 0 -> {
                    val strongResWarn = srDistanceInfo?.resistanceWarningBn()
                    val warn = strongResWarn
                        ?: if (nearResistance) MSG_RESISTANCE_PULLBACK_WARN_BN else existingPullbackWarningBn
                    val hasResCaution = strongResWarn != null || nearResistance
                    val adxAvailable = adxState as? AdxState.Available
                    if (adxAvailable != null && adxAvailable.regime == AdxRegime.SIDEWAYS) {
                        val adxFmt = TrendAndSrMetrics.formatOneDecimal(adxAvailable.value)
                        return RuleGateOutcome(
                            direction = SignalDirection.WAIT,
                            confidencePercent = 0,
                            shortReason = "adx $adxFmt sideways wait",
                            blockedReasonBn = "Python স্কোর UP $pythonUpScore/3 ছিল, কিন্তু ADX(14) $adxFmt (<20) — সাইডওয়েজ/দুর্বল ট্রেন্ড, তাই WAIT",
                            proximityWarningBn = warn,
                            orderedChecks = ordered,
                            checkReasonsBn = linesBn,
                            agreeCount = pythonUpScore,
                            hasStrongDisagree = false,
                            availableCount = availableCount,
                            unavailableCount = unavailableCount,
                            upAgreeCount = callVotes,
                            downAgreeCount = putVotes,
                            summaryBn = summaryBn,
                        )
                    }
                    val conf = (if (hasResCaution) proposedConfidence - 4 else proposedConfidence)
                        .coerceIn(MIN_DIRECTIONAL_CONF, MAX_CONF)
                    val adxTag = when (adxAvailable?.regime) {
                        AdxRegime.MEDIUM -> ", adx mid"
                        AdxRegime.STRONG -> ", adx strong"
                        else -> ""
                    }
                    val warnTag = if (hasResCaution) ", pullback warning" else ""
                    RuleGateOutcome(
                        direction = SignalDirection.CALL,
                        confidencePercent = conf,
                        shortReason = "score 3/3 up$adxTag$warnTag",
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
                        summaryBn = summaryBn,
                    )
                }
                pythonDownScore >= MIN_AGREEING_CHECKS && pythonUpScore == 0 -> {
                    val strongSupWarn = srDistanceInfo?.supportWarningBn()
                    val warn = strongSupWarn
                        ?: if (nearSupport) MSG_SUPPORT_PULLBACK_WARN_BN else existingPullbackWarningBn
                    val hasSupCaution = strongSupWarn != null || nearSupport
                    val adxAvailable = adxState as? AdxState.Available
                    if (adxAvailable != null && adxAvailable.regime == AdxRegime.SIDEWAYS) {
                        val adxFmt = TrendAndSrMetrics.formatOneDecimal(adxAvailable.value)
                        return RuleGateOutcome(
                            direction = SignalDirection.WAIT,
                            confidencePercent = 0,
                            shortReason = "adx $adxFmt sideways wait",
                            blockedReasonBn = "Python স্কোর DOWN $pythonDownScore/3 ছিল, কিন্তু ADX(14) $adxFmt (<20) — সাইডওয়েজ/দুর্বল ট্রেন্ড, তাই WAIT",
                            proximityWarningBn = warn,
                            orderedChecks = ordered,
                            checkReasonsBn = linesBn,
                            agreeCount = pythonDownScore,
                            hasStrongDisagree = false,
                            availableCount = availableCount,
                            unavailableCount = unavailableCount,
                            upAgreeCount = callVotes,
                            downAgreeCount = putVotes,
                            summaryBn = summaryBn,
                        )
                    }
                    val conf = (if (hasSupCaution) proposedConfidence - 4 else proposedConfidence)
                        .coerceIn(MIN_DIRECTIONAL_CONF, MAX_CONF)
                    val adxTag = when (adxAvailable?.regime) {
                        AdxRegime.MEDIUM -> ", adx mid"
                        AdxRegime.STRONG -> ", adx strong"
                        else -> ""
                    }
                    val warnTag = if (hasSupCaution) ", pullback warning" else ""
                    RuleGateOutcome(
                        direction = SignalDirection.PUT,
                        confidencePercent = conf,
                        shortReason = "score 3/3 down$adxTag$warnTag",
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
                        summaryBn = summaryBn,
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
        adxState: AdxState? = null,
        srDistanceInfo: SrDistanceInfo? = null,
        rsi14: Double? = null,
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

        val validRsi = rsi14?.takeIf { it.isFinite() }
        val rsiExtremeTag = when {
            validRsi != null && validRsi > LocalConfluenceScorer.RSI_OVERBOUGHT_WAIT ->
                "RSI(14) ${TrendAndSrMetrics.formatOneDecimal(validRsi)} >68"
            validRsi != null && validRsi < LocalConfluenceScorer.RSI_OVERSOLD_WAIT ->
                "RSI(14) ${TrendAndSrMetrics.formatOneDecimal(validRsi)} <32"
            else -> null
        }

        val adxAvailable = adxState as? AdxState.Available
        val adxShortTag = when {
            adxAvailable == null && adxState is AdxState.InsufficientCandles -> " • ADX নেই (<28 candle)"
            adxAvailable == null && adxState is AdxState.Unavailable -> " • ADX নেই"
            adxAvailable == null -> ""
            adxAvailable.regime == AdxRegime.SIDEWAYS ->
                " • ADX ${TrendAndSrMetrics.formatOneDecimal(adxAvailable.value)} (<20)"
            adxAvailable.regime == AdxRegime.MEDIUM ->
                " • ADX ${TrendAndSrMetrics.formatOneDecimal(adxAvailable.value)} (মাঝারি)"
            else ->
                " • ADX ${TrendAndSrMetrics.formatOneDecimal(adxAvailable.value)} (শক্তিশালী)"
        }

        val scoreLine = when {
            rsiExtremeTag != null ->
                "Python স্কোর: UP $pythonUpScore/3, DOWN $pythonDownScore/3 → WAIT ($rsiExtremeTag)$adxShortTag"
            pythonUpScore >= MIN_AGREEING_CHECKS && pythonDownScore == 0 -> {
                val hasWarn = nearResistance || srDistanceInfo?.isResistanceVeryClose == true
                val warnTag = if (hasWarn) " • ⚠️ resistance সতর্কতা" else ""
                if (adxAvailable != null && adxAvailable.regime == AdxRegime.SIDEWAYS) {
                    val fmt = TrendAndSrMetrics.formatOneDecimal(adxAvailable.value)
                    "Python স্কোর: UP $pythonUpScore/3 → WAIT (ADX(14) $fmt <20)$warnTag"
                } else {
                    "Python স্কোর: UP $pythonUpScore/3$adxShortTag$warnTag"
                }
            }
            pythonDownScore >= MIN_AGREEING_CHECKS && pythonUpScore == 0 -> {
                val hasWarn = nearSupport || srDistanceInfo?.isSupportVeryClose == true
                val warnTag = if (hasWarn) " • ⚠️ support সতর্কতা" else ""
                if (adxAvailable != null && adxAvailable.regime == AdxRegime.SIDEWAYS) {
                    val fmt = TrendAndSrMetrics.formatOneDecimal(adxAvailable.value)
                    "Python স্কোর: DOWN $pythonDownScore/3 → WAIT (ADX(14) $fmt <20)$warnTag"
                } else {
                    "Python স্কোর: DOWN $pythonDownScore/3$adxShortTag$warnTag"
                }
            }
            else -> "Python স্কোর: UP $pythonUpScore/3, DOWN $pythonDownScore/3 (৩ হয়নি — WAIT)$adxShortTag"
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
