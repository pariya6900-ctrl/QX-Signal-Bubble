package com.example.domain

import com.example.data.YahooChartClient
import com.example.model.Candle
import com.example.model.CandleTimeframe
import com.example.model.CheckId
import com.example.model.CheckVote
import com.example.model.SignalCheckResult
import com.example.model.SignalDirection
import kotlin.math.abs

sealed interface TradingViewAnalysisOutcome {
    data class Success(val result: TradingViewAnalysisResult) : TradingViewAnalysisOutcome
    data class Error(val messageBn: String) : TradingViewAnalysisOutcome
}

/**
 * Runs the exact same v1.16 balanced 3-factor confluence rules on real TradingView/Yahoo OHLC bars:
 * - EMA9 vs EMA21 (+1 UP / +1 DOWN)
 * - RSI(14): 52..68 inclusive = +1 UP, 32..48 inclusive = +1 DOWN, 48..52 exclusive = 0,
 *   >68 or <32 = forced WAIT (even at score 3)
 * - Last CLOSED candle body >60% of high-low range (+1 in candle direction)
 * - ADX(14): <20 (from 28+ closed candles) = forced WAIT, 20..<25 = caution (allowed),
 *   >=25 = strong trend, <28 candles = honest note (non-blocking)
 * - S/R (ATR-based distance): <=0.25 ATR = warning ONLY (never blocks score 3)
 * - Score 3/3 = CALL/PUT, otherwise WAIT
 *
 * Reuses [IndicatorEngine], [TrendAndSrMetrics], [LocalConfluenceScorer], and [SignalRuleGate]
 * directly so there is zero divergence from QX local logic.
 */
object TradingViewAnalyzer {

    private const val SCALED_RANGE_PX = 10_000
    private const val MIN_BODY_THRESHOLD_SCALED = 6_000 // > 60% requires >= 6001

    fun analyze(
        pair: TradingViewPair,
        timeframe: CandleTimeframe,
        bars: List<Candle>,
        regularMarketTimeSec: Long?,
        nowMillis: Long,
        checkStaleness: Boolean = true,
    ): TradingViewAnalysisOutcome {
        if (bars.isEmpty()) {
            return TradingViewAnalysisOutcome.Error(TradingViewMessages.NETWORK_OR_DATA_ERROR_BN)
        }
        if (checkStaleness && YahooChartClient.isDataStale(bars, regularMarketTimeSec, timeframe, nowMillis)) {
            return TradingViewAnalysisOutcome.Error(TradingViewMessages.MARKET_CLOSED_OR_STALE_BN)
        }

        val split = YahooChartClient.splitClosedAndForming(bars, timeframe, nowMillis)
        val closedBars = split.closedBars.takeLast(IndicatorEngine.MAX_CLOSES)
        if (closedBars.size < IndicatorEngine.EMA_SLOW_PERIOD) {
            return TradingViewAnalysisOutcome.Error(
                TradingViewMessages.insufficientCandlesBn(
                    found = closedBars.size,
                    required = IndicatorEngine.EMA_SLOW_PERIOD,
                ),
            )
        }

        val closes = closedBars.map { it.close }
        val ema9 = IndicatorEngine.computeEma(closes, IndicatorEngine.EMA_FAST_PERIOD)
        val ema21 = IndicatorEngine.computeEma(closes, IndicatorEngine.EMA_SLOW_PERIOD)
        val rsi14 = IndicatorEngine.computeRsi14(closes)
        val macd = IndicatorEngine.computeMacd(closes)

        val ohlcBars = closedBars.map {
            RelativeOhlcBar(
                open = it.open,
                high = it.high,
                low = it.low,
                close = it.close,
            )
        }
        val adxState = when {
            ohlcBars.size < TrendAndSrMetrics.ADX_MIN_BARS -> AdxState.InsufficientCandles(ohlcBars.size)
            else -> TrendAndSrMetrics.computeAdx14(ohlcBars)
        }
        val srDistanceInfo = TrendAndSrMetrics.computeSrDistance(ohlcBars)

        val lastClosed = closedBars.last()
        val body = abs(lastClosed.close - lastClosed.open)
        val range = (lastClosed.high - lastClosed.low).coerceAtLeast(0.0)
        val ratio = if (range > 0.0) (body / range).coerceIn(0.0, 1.0) else 0.0
        val lastClosedIsGreen: Boolean? = when {
            lastClosed.close > lastClosed.open -> true
            lastClosed.close < lastClosed.open -> false
            else -> null
        }
        val scaledBodyPx = when {
            range <= 0.0 || body <= 0.0 || lastClosedIsGreen == null -> 0
            ratio > LocalConfluenceScorer.STRONG_BODY_RATIO_THRESHOLD ->
                maxOf(MIN_BODY_THRESHOLD_SCALED + 1, (ratio * SCALED_RANGE_PX).toInt().coerceAtMost(SCALED_RANGE_PX))
            else -> minOf(MIN_BODY_THRESHOLD_SCALED, (ratio * SCALED_RANGE_PX).toInt().coerceAtLeast(1))
        }

        val confluence = LocalConfluenceScorer.evaluate(
            ema9 = ema9,
            ema21 = ema21,
            rsi14 = rsi14,
            lastClosedIsGreen = lastClosedIsGreen,
            lastClosedBodyHeightPx = scaledBodyPx,
            lastClosedTotalRangePx = if (range > 0.0) SCALED_RANGE_PX else 0,
            macd = macd,
            isFromExtractedCandles = false,
            closeCount = closedBars.size,
        )

        val srTarget = when (confluence.direction) {
            SignalDirection.CALL -> SrTargetDirection.UP
            SignalDirection.PUT -> SrTargetDirection.DOWN
            SignalDirection.WAIT -> SrTargetDirection.NEUTRAL
        }
        val srDistReasonBn = srDistanceInfo.reasonBnForSetup(srTarget)
        val srStrongWarnBn = srDistanceInfo.warningBnForSetup(srTarget)

        val trendCheck = buildTrendCheck(ema9, ema21)
        val srCheck = SignalCheckResult(
            id = CheckId.SUPPORT_RESISTANCE,
            vote = CheckVote.NEUTRAL,
            strongDisagree = false,
            reasonBn = srStrongWarnBn ?: srDistReasonBn,
        )
        val bodyCheck = SignalCheckResult(
            id = CheckId.PATTERN_3_CANDLE,
            vote = when (confluence.lastCandleCheck.vote) {
                ConfluenceVote.UP -> CheckVote.CALL
                ConfluenceVote.DOWN -> CheckVote.PUT
                ConfluenceVote.NONE -> CheckVote.NEUTRAL
                ConfluenceVote.UNAVAILABLE -> CheckVote.UNAVAILABLE
            },
            strongDisagree = false,
            reasonBn = confluence.lastCandleCheck.reasonBn,
        )
        val indicatorCheck = confluence.indicatorCheck.copy(
            reasonBn = "${confluence.indicatorCheck.reasonBn} • ${adxState.reasonBn}",
        )

        val orderedChecks = listOf(trendCheck, srCheck, bodyCheck, indicatorCheck)
        val nearResistance = srDistanceInfo.isResistanceVeryClose
        val nearSupport = srDistanceInfo.isSupportVeryClose

        val rawConfidence = when (confluence.direction) {
            SignalDirection.CALL, SignalDirection.PUT -> when (adxState) {
                is AdxState.Available -> if (adxState.regime == AdxRegime.STRONG) 78 else 72
                else -> 70
            }
            SignalDirection.WAIT -> 0
        }

        val gate = SignalRuleGate.evaluate(
            visibleClosedCandles = closedBars.size,
            isChartClear = true,
            nearResistance = nearResistance && confluence.direction == SignalDirection.CALL,
            nearSupport = nearSupport && confluence.direction == SignalDirection.PUT,
            checks = orderedChecks,
            proposedDirection = confluence.direction,
            proposedConfidence = rawConfidence,
            existingPullbackWarningBn = srStrongWarnBn,
            pythonUpScore = confluence.upScore,
            pythonDownScore = confluence.downScore,
            adxState = adxState,
            srDistanceInfo = srDistanceInfo,
            rsi14 = rsi14,
        )

        val periodMs = timeframe.periodMs
        val signalStartMs = Math.floorDiv(nowMillis, periodMs) * periodMs
        val signalEndMs = signalStartMs + periodMs

        val entryPrice = split.signalCandleBar?.open?.takeIf { it.isFinite() && it > 0.0 }
        val entryMissingMsg = if (entryPrice == null && gate.direction != SignalDirection.WAIT) {
            TradingViewMessages.ENTRY_OPEN_UNAVAILABLE_BN
        } else {
            null
        }

        val reasons = buildList {
            gate.blockedReasonBn?.let { add(it) }
            add(confluence.emaCheck.reasonBn)
            add(confluence.rsiCheck.reasonBn)
            add(confluence.lastCandleCheck.reasonBn)
            add(adxState.reasonBn)
            add(srDistReasonBn)
        }.distinct()

        return TradingViewAnalysisOutcome.Success(
            TradingViewAnalysisResult(
                pair = pair,
                timeframe = timeframe,
                direction = gate.direction,
                scoreUp = confluence.upScore,
                scoreDown = confluence.downScore,
                ema9 = ema9,
                ema21 = ema21,
                rsi14 = rsi14,
                adxState = adxState,
                lastClosedBodyPercent = confluence.bodyRatioPercent,
                srWarningBn = srStrongWarnBn,
                srDistanceReasonBn = srDistReasonBn,
                gateSummaryBn = gate.summaryBn,
                blockedReasonBn = gate.blockedReasonBn,
                reasonsBn = reasons,
                closedCandleCount = closedBars.size,
                analyzedAtMillis = nowMillis,
                signalCandleStartMillis = signalStartMs,
                signalCandleEndMillis = signalEndMs,
                entryPrice = entryPrice,
                entryPriceMissingMessageBn = entryMissingMsg,
                isResultPending = gate.direction != SignalDirection.WAIT && entryPrice != null,
            ),
        )
    }

    private fun buildTrendCheck(ema9: Double?, ema21: Double?): SignalCheckResult {
        if (ema9 == null || ema21 == null || !ema9.isFinite() || !ema21.isFinite()) {
            return SignalCheckResult(
                id = CheckId.TREND,
                vote = CheckVote.UNAVAILABLE,
                strongDisagree = false,
                reasonBn = SignalRuleGate.MSG_INDICATOR_UNAVAILABLE_BN,
            )
        }
        return when {
            ema9 > ema21 -> SignalCheckResult(
                id = CheckId.TREND,
                vote = CheckVote.CALL,
                strongDisagree = false,
                reasonBn = "আপট্রেন্ড (EMA9 > EMA21)",
            )
            ema9 < ema21 -> SignalCheckResult(
                id = CheckId.TREND,
                vote = CheckVote.PUT,
                strongDisagree = false,
                reasonBn = "ডাউনট্রেন্ড (EMA9 < EMA21)",
            )
            else -> SignalCheckResult(
                id = CheckId.TREND,
                vote = CheckVote.NEUTRAL,
                strongDisagree = false,
                reasonBn = "সাইডওয়েজ (EMA9 = EMA21)",
            )
        }
    }
}
