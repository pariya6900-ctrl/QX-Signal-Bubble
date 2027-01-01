package com.example

import com.example.data.SignalHistoryCodec
import com.example.data.SignalHistoryEntry
import com.example.data.SignalHistoryMath
import com.example.data.SignalHistoryOrigin
import com.example.data.SignalOutcomeMark
import com.example.data.YahooChartClient
import com.example.data.YahooChartFetchResult
import com.example.domain.AdxRegime
import com.example.domain.AdxState
import com.example.domain.IndicatorEngine
import com.example.domain.LocalConfluenceScorer
import com.example.domain.SignalRuleGate
import com.example.domain.TradingViewAnalysisOutcome
import com.example.domain.TradingViewAnalyzer
import com.example.domain.TradingViewMessages
import com.example.domain.TradingViewPair
import com.example.domain.TradingViewResultEvaluator
import com.example.domain.TradingViewTradeOutcome
import com.example.domain.TradingViewUrls
import com.example.domain.formatForexPrice
import com.example.domain.tradingViewInterval
import com.example.domain.yahooInterval
import com.example.model.Candle
import com.example.model.CandleTimeframe
import com.example.model.CheckId
import com.example.model.CheckVote
import com.example.model.SignalCheckResult
import com.example.model.SignalDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TradingViewFeatureTest {

    @Test
    fun `exact 10 forex pairs map to expected TradingView and Yahoo symbols`() {
        assertEquals(10, TradingViewPair.entries.size)
        val expected = mapOf(
            "EUR/JPY" to ("FX:EURJPY" to "EURJPY=X"),
            "EUR/USD" to ("FX:EURUSD" to "EURUSD=X"),
            "USD/JPY" to ("FX:USDJPY" to "JPY=X"),
            "GBP/JPY" to ("FX:GBPJPY" to "GBPJPY=X"),
            "GBP/USD" to ("FX:GBPUSD" to "GBPUSD=X"),
            "AUD/USD" to ("FX:AUDUSD" to "AUDUSD=X"),
            "USD/CHF" to ("FX:USDCHF" to "CHF=X"),
            "USD/CAD" to ("FX:USDCAD" to "CAD=X"),
            "NZD/USD" to ("FX:NZDUSD" to "NZDUSD=X"),
            "EUR/GBP" to ("FX:EURGBP" to "EURGBP=X"),
        )
        assertEquals(expected.keys, TradingViewPair.entries.map { it.displaySymbol }.toSet())
        for (pair in TradingViewPair.entries) {
            val (tv, yahoo) = expected.getValue(pair.displaySymbol)
            assertEquals(tv, pair.tvSymbol)
            assertEquals(yahoo, pair.yahooSymbol)
            val expectedDecimals = if (pair.displaySymbol.endsWith("JPY")) 3 else 5
            assertEquals(expectedDecimals, pair.priceDecimals)
        }
    }

    @Test
    fun `timeframe intervals and URLs map accurately for 1m 2m and 5m`() {
        assertEquals("1", CandleTimeframe.M1.tradingViewInterval())
        assertEquals("2", CandleTimeframe.M2.tradingViewInterval())
        assertEquals("5", CandleTimeframe.M5.tradingViewInterval())
        assertEquals("1m", CandleTimeframe.M1.yahooInterval())
        assertEquals("2m", CandleTimeframe.M2.yahooInterval())
        assertEquals("5m", CandleTimeframe.M5.yahooInterval())

        for (tf in CandleTimeframe.entries) {
            val tvUrl = TradingViewUrls.widgetEmbedUrl(TradingViewPair.EUR_JPY, tf)
            assertTrue(tvUrl.contains("symbol=FX:EURJPY"))
            assertTrue(tvUrl.contains("interval=${tf.minutes}"))
            assertTrue(tvUrl.contains("theme=dark"))

            val yhUrl = TradingViewUrls.yahooChartUrl(TradingViewPair.USD_JPY, tf)
            assertTrue(yhUrl.contains("/JPY=X?"))
            assertTrue(yhUrl.contains("interval=${tf.shortLabel}"))
            assertTrue(yhUrl.contains("range=5d"))
        }
    }

    @Test
    fun `yahoo parser drops null invalid high-less-than-low bars deduplicates and sorts ascending`() {
        val json = """
            {
              "chart": {
                "result": [
                  {
                    "meta": { "symbol": "EURUSD=X", "regularMarketTime": 1700000600 },
                    "timestamp": [1700000180, 1700000060, 1700000120, 1700000240, 1700000300, 1700000120],
                    "indicators": {
                      "quote": [
                        {
                          "open":  [1.1000, 1.0990, 1.0995, null,   1.1010, 1.0996],
                          "high":  [1.1005, 1.0998, 1.1002, 1.1012, 1.0990, 1.1003],
                          "low":   [1.0998, 1.0989, 1.0992, 1.1001, 1.1005, 1.0993],
                          "close": [1.1002, 1.0995, 1.1000, 1.1008, 1.1000, 1.1001]
                        }
                      ]
                    }
                  }
                ],
                "error": null
              }
            }
        """.trimIndent()

        val result = YahooChartClient.parseChartJson(json, "EURUSD=X")
        assertTrue(result is YahooChartFetchResult.Success)
        val ok = result as YahooChartFetchResult.Success
        assertEquals("EURUSD=X", ok.symbol)
        assertEquals(1700000600L, ok.regularMarketTimeSec)
        assertEquals(3, ok.bars.size)
        assertEquals(listOf(1700000060L, 1700000120L, 1700000180L), ok.bars.map { it.timestampSec })
        // Duplicate timestamp keeps latest
        assertEquals(1.1001, ok.bars[1].close, 1e-9)
    }

    @Test
    fun `yahoo parser handles empty malformed and api error payloads`() {
        assertTrue(YahooChartClient.parseChartJson("") is YahooChartFetchResult.Error)
        assertTrue(YahooChartClient.parseChartJson("{bad json") is YahooChartFetchResult.Error)
        val errJson = """{"chart":{"result":null,"error":{"code":"Not Found"}}}"""
        assertTrue(YahooChartClient.parseChartJson(errJson) is YahooChartFetchResult.Error)
    }

    @Test
    fun `splitClosedAndForming excludes currently forming candle and detects signal candle`() {
        val periodSec = 60L
        val baseSec = 1700000400L // aligned to 60s
        val bars = (0..4).map { i ->
            Candle(baseSec + i * periodSec, 1.1000, 1.1010, 1.0995, 1.1005)
        }
        // Now is 15s inside candle #4 (start = baseSec + 4 * 60)
        val nowMs = (baseSec + 4 * periodSec) * 1000L + 15_000L
        val split = YahooChartClient.splitClosedAndForming(bars, CandleTimeframe.M1, nowMs)
        assertEquals(4, split.closedBars.size)
        assertEquals(baseSec + 3 * periodSec, split.closedBars.last().timestampSec)
        assertNotNull(split.signalCandleBar)
        assertEquals(baseSec + 4 * periodSec, split.signalCandleBar?.timestampSec)
    }

    @Test
    fun `stale data detection flags market closed or old bars`() {
        val nowMs = 1_700_000_000_000L
        val freshBar = Candle((nowMs / 1000L) - 60L, 1.1, 1.11, 1.09, 1.105)
        val staleBar = Candle((nowMs / 1000L) - 3_600L, 1.1, 1.11, 1.09, 1.105)

        assertFalse(YahooChartClient.isDataStale(listOf(freshBar), nowMs / 1000L - 30L, CandleTimeframe.M1, nowMs))
        assertTrue(YahooChartClient.isDataStale(listOf(staleBar), nowMs / 1000L - 3_600L, CandleTimeframe.M1, nowMs))
    }

    @Test
    fun `findClosedCandleForPeriod returns candle only after end time`() {
        val startSec = 1_700_000_400L
        val startMs = startSec * 1000L
        val bar = Candle(startSec, 1.1000, 1.1010, 1.0995, 1.1008)

        assertNull(
            YahooChartClient.findClosedCandleForPeriod(
                bars = listOf(bar),
                timeframe = CandleTimeframe.M1,
                signalStartMs = startMs,
                nowMillis = startMs + 59_000L,
            ),
        )
        val found = YahooChartClient.findClosedCandleForPeriod(
            bars = listOf(bar),
            timeframe = CandleTimeframe.M1,
            signalStartMs = startMs,
            nowMillis = startMs + 60_500L,
        )
        assertNotNull(found)
        assertEquals(1.1008, found!!.close, 1e-9)
    }

    @Test
    fun `analyzer returns Bengali error on insufficient closed candles and stale data`() {
        val nowMs = 1_700_000_400_000L + 10_000L
        val baseSec = 1_700_000_400L
        val fewBars = (1..15).map { i ->
            Candle(baseSec - i * 60L, 1.1000, 1.1010, 1.0990, 1.1005)
        }.reversed()

        val insufficient = TradingViewAnalyzer.analyze(
            pair = TradingViewPair.EUR_USD,
            timeframe = CandleTimeframe.M1,
            bars = fewBars,
            regularMarketTimeSec = nowMs / 1000L,
            nowMillis = nowMs,
        )
        assertTrue(insufficient is TradingViewAnalysisOutcome.Error)
        assertTrue((insufficient as TradingViewAnalysisOutcome.Error).messageBn.contains("21"))

        val stale = TradingViewAnalyzer.analyze(
            pair = TradingViewPair.EUR_USD,
            timeframe = CandleTimeframe.M1,
            bars = fewBars.map { it.copy(timestampSec = it.timestampSec - 7_200L) },
            regularMarketTimeSec = (nowMs / 1000L) - 7_200L,
            nowMillis = nowMs,
        )
        assertTrue(stale is TradingViewAnalysisOutcome.Error)
        assertEquals(TradingViewMessages.MARKET_CLOSED_OR_STALE_BN, (stale as TradingViewAnalysisOutcome.Error).messageBn)
    }

    @Test
    fun `analyzer uses v1_16 rules for UP signal with real entry open and warns when missing`() {
        val signalStartSec = 1_700_000_400L
        val nowMs = signalStartSec * 1000L + 10_000L

        // Build 25 closed bars that rise with healthy pullbacks so RSI lands inside 52..68 and EMA9 > EMA21
        val closes = listOf(
            1.1000, 1.1003, 1.1000, 1.1004, 1.1001,
            1.1005, 1.1002, 1.1006, 1.1003, 1.1007,
            1.1004, 1.1008, 1.1005, 1.1009, 1.1006,
            1.1010, 1.1006, 1.1010, 1.1007, 1.1011,
            1.1007, 1.1010, 1.1006, 1.1009, 1.1015,
        )
        val rsi = IndicatorEngine.computeRsi14(closes)!!
        assertTrue("Expected RSI in 52..68 but was $rsi", rsi in 52.0..68.0)

        val closedBars = closes.mapIndexed { idx, close ->
            val open = if (idx == 0) close - 0.0002 else closes[idx - 1]
            val isLast = idx == closes.lastIndex
            val high = maxOf(open, close) + if (isLast) 0.00002 else 0.0001
            val low = minOf(open, close) - if (isLast) 0.00002 else 0.0001
            Candle(signalStartSec - (closes.size - idx) * 60L, open, high, low, close)
        }
        val formingBar = Candle(signalStartSec, 1.10185, 1.10190, 1.10180, 1.10188)

        val okWithEntry = TradingViewAnalyzer.analyze(
            pair = TradingViewPair.EUR_USD,
            timeframe = CandleTimeframe.M1,
            bars = closedBars + formingBar,
            regularMarketTimeSec = signalStartSec + 5L,
            nowMillis = nowMs,
        ) as TradingViewAnalysisOutcome.Success

        assertEquals(SignalDirection.CALL, okWithEntry.result.direction)
        assertEquals(3, okWithEntry.result.scoreUp)
        assertEquals(1.10185, okWithEntry.result.entryPrice!!, 1e-9)
        assertTrue(okWithEntry.result.isResultPending)
        assertNull(okWithEntry.result.entryPriceMissingMessageBn)

        // Without forming bar, never invent entry price!
        val okNoEntry = TradingViewAnalyzer.analyze(
            pair = TradingViewPair.EUR_USD,
            timeframe = CandleTimeframe.M1,
            bars = closedBars,
            regularMarketTimeSec = signalStartSec + 5L,
            nowMillis = nowMs,
        ) as TradingViewAnalysisOutcome.Success

        assertEquals(SignalDirection.CALL, okNoEntry.result.direction)
        assertNull(okNoEntry.result.entryPrice)
        assertFalse(okNoEntry.result.isResultPending)
        assertEquals(TradingViewMessages.ENTRY_OPEN_UNAVAILABLE_BN, okNoEntry.result.entryPriceMissingMessageBn)
    }

    @Test
    fun `v1_16 gate enforces RSI extremes and ADX 20-25 caution vs under-20 WAIT`() {
        val dummyChecks = listOf(
            SignalCheckResult(CheckId.TREND, CheckVote.CALL, false, "UP"),
            SignalCheckResult(CheckId.PATTERN_3_CANDLE, CheckVote.CALL, false, "UP"),
            SignalCheckResult(CheckId.INDICATORS, CheckVote.CALL, false, "UP"),
        )
        // RSI > 68 forces WAIT even at score 3
        val overbought = SignalRuleGate.evaluate(
            visibleClosedCandles = 30,
            isChartClear = true,
            nearResistance = false,
            nearSupport = false,
            checks = dummyChecks,
            proposedDirection = SignalDirection.CALL,
            proposedConfidence = 75,
            pythonUpScore = 3,
            pythonDownScore = 0,
            adxState = AdxState.Available(value = 30.0, plusDi = 28.0, minusDi = 12.0, barCount = 30),
            rsi14 = 68.5,
        )
        assertEquals(SignalDirection.WAIT, overbought.direction)

        // ADX < 20 forces WAIT
        val weakAdx = SignalRuleGate.evaluate(
            visibleClosedCandles = 30,
            isChartClear = true,
            nearResistance = false,
            nearSupport = false,
            checks = dummyChecks,
            proposedDirection = SignalDirection.CALL,
            proposedConfidence = 75,
            pythonUpScore = 3,
            pythonDownScore = 0,
            adxState = AdxState.Available(value = 18.5, plusDi = 16.0, minusDi = 14.0, barCount = 30),
            rsi14 = 60.0,
        )
        assertEquals(SignalDirection.WAIT, weakAdx.direction)

        // ADX 22 (20..<25) allows score 3 signal
        val mediumAdx = SignalRuleGate.evaluate(
            visibleClosedCandles = 30,
            isChartClear = true,
            nearResistance = false,
            nearSupport = false,
            checks = dummyChecks,
            proposedDirection = SignalDirection.CALL,
            proposedConfidence = 75,
            pythonUpScore = 3,
            pythonDownScore = 0,
            adxState = AdxState.Available(value = 22.0, plusDi = 24.0, minusDi = 15.0, barCount = 30),
            rsi14 = 60.0,
        )
        assertEquals(SignalDirection.CALL, mediumAdx.direction)

        // RSI 50 (48..52 exclusive) gives no RSI point
        val neutralRsi = LocalConfluenceScorer.evaluate(
            ema9 = 1.2,
            ema21 = 1.1,
            rsi14 = 50.0,
            lastClosedIsGreen = true,
            lastClosedBodyHeightPx = 80,
            lastClosedTotalRangePx = 100,
        )
        assertEquals(2, neutralRsi.upScore)
        assertEquals(SignalDirection.WAIT, neutralRsi.direction)
    }

    @Test
    fun `result evaluator grades UP DOWN DRAW and WAIT accurately`() {
        assertEquals(TradingViewTradeOutcome.WIN, TradingViewResultEvaluator.evaluate(SignalDirection.CALL, 1.1000, 1.1005))
        assertEquals(TradingViewTradeOutcome.LOSS, TradingViewResultEvaluator.evaluate(SignalDirection.CALL, 1.1000, 1.0995))
        assertEquals(TradingViewTradeOutcome.DRAW, TradingViewResultEvaluator.evaluate(SignalDirection.CALL, 1.1000, 1.1000))

        assertEquals(TradingViewTradeOutcome.WIN, TradingViewResultEvaluator.evaluate(SignalDirection.PUT, 150.250, 150.200))
        assertEquals(TradingViewTradeOutcome.LOSS, TradingViewResultEvaluator.evaluate(SignalDirection.PUT, 150.250, 150.300))
        assertEquals(TradingViewTradeOutcome.DRAW, TradingViewResultEvaluator.evaluate(SignalDirection.PUT, 150.250, 150.250))

        assertEquals(TradingViewTradeOutcome.NONE, TradingViewResultEvaluator.evaluate(SignalDirection.WAIT, 1.1000, 1.1010))
        assertEquals("150.250", formatForexPrice(150.25, TradingViewPair.USD_JPY))
        assertEquals("1.10050", formatForexPrice(1.1005, TradingViewPair.EUR_USD))
    }

    @Test
    fun `history codec round trips legacy QX and TradingView entries with origin-aware dedupe`() {
        val legacyJson = """[{"id":"qx1","ts":1700000405000,"pair":"EUR/USD","tf":"1m","dir":"CALL","conf":78,"outcome":"WIN","checks":["ok"]}]"""
        val decodedLegacy = SignalHistoryCodec.decode(legacyJson)
        assertEquals(1, decodedLegacy.size)
        assertEquals(SignalHistoryOrigin.QX_LOCAL, decodedLegacy[0].origin)
        assertNull(decodedLegacy[0].entryPrice)
        assertFalse(decodedLegacy[0].resultPending)

        val tvEntry = SignalHistoryEntry(
            id = "tv1",
            timestampMillis = 1700000410000L,
            pairLabel = "EUR/USD",
            timeframeLabel = "1m",
            direction = SignalDirection.CALL,
            confidencePercent = 72,
            checkReasonsBn = listOf("আপট্রেন্ড"),
            outcome = SignalOutcomeMark.DRAW,
            origin = SignalHistoryOrigin.TRADING_VIEW,
            entryTimeMillis = 1700000400000L,
            endTimeMillis = 1700000460000L,
            entryPrice = 1.10050,
            closePrice = 1.10050,
            resultPending = false,
            pairSymbol = "EUR/USD",
        )
        val encoded = SignalHistoryCodec.encode(decodedLegacy + tvEntry)
        val roundTripped = SignalHistoryCodec.decode(encoded)
        assertEquals(2, roundTripped.size)

        val qxLoaded = roundTripped.first { it.id == "qx1" }
        val tvLoaded = roundTripped.first { it.id == "tv1" }
        assertEquals(SignalHistoryOrigin.QX_LOCAL, qxLoaded.origin)
        assertEquals(SignalHistoryOrigin.TRADING_VIEW, tvLoaded.origin)
        assertEquals(SignalOutcomeMark.DRAW, tvLoaded.outcome)
        assertEquals(1.10050, tvLoaded.entryPrice!!, 1e-9)
        assertEquals(1.10050, tvLoaded.closePrice!!, 1e-9)

        // Origin-aware dedupe keys keep QX and TV separate on the same candle
        assertNotEquals(
            SignalHistoryMath.dedupeKey(qxLoaded),
            SignalHistoryMath.dedupeKey(tvLoaded),
        )

        // DRAW is excluded from win rate percentage
        val stats = SignalHistoryMath.computePairWinRates(roundTripped)
        assertEquals(1, stats.size)
        assertEquals(1, stats[0].wins)
        assertEquals(0, stats[0].losses)
        assertEquals(100, stats[0].winPercent)
    }
}
