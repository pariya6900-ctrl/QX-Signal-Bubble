package com.example

import com.example.domain.SignalAnalyzer
import com.example.model.Candle
import com.example.model.SignalDirection
import com.example.model.TradingPair
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalEngineTest {

    @Test
    fun analyze_returnsWaitUnavailable_whenCandlesInsufficient() {
        val fewCandles = (0 until 20).map { i ->
            Candle(1700000000L + i * 60L, 161.0, 161.1, 160.9, 161.05)
        }
        val result = SignalAnalyzer.analyze(TradingPair.EUR_JPY, fewCandles, nowMillis = 1700002000_000L)
        assertEquals(SignalDirection.WAIT, result.direction)
        assertFalse(result.isLiveData)
        assertTrue(result.failedReasons.any { it.contains("Live data unavailable") })
    }

    @Test
    fun analyze_steadyUptrend_producesCallUnder90Confidence() {
        val baseTs = 1700000000L
        val candles = (0 until 75).map { i ->
            val close = 160.0 + i * 0.03
            Candle(
                timestampSec = baseTs + i * 60L,
                open = close - 0.02,
                high = close + 0.02,
                low = close - 0.03,
                close = close,
            )
        }
        val nowMillis = (baseTs + 75 * 60L + 15L) * 1000L
        val result = SignalAnalyzer.analyze(TradingPair.EUR_JPY, candles, nowMillis = nowMillis)

        assertEquals(SignalDirection.CALL, result.direction)
        assertTrue(result.isLiveData)
        assertTrue(result.confidencePercent in 55..89)
        assertEquals(result.enterAtMillis + 60_000L, result.endsAtMillis)
        assertTrue(result.reasons.isNotEmpty())
    }

    @Test
    fun analyze_steadyDowntrend_producesPutUnder90Confidence() {
        val baseTs = 1700000000L
        val candles = (0 until 75).map { i ->
            val close = 1.3000 - i * 0.0004
            Candle(
                timestampSec = baseTs + i * 60L,
                open = close + 0.0002,
                high = close + 0.0003,
                low = close - 0.0002,
                close = close,
            )
        }
        val nowMillis = (baseTs + 75 * 60L + 20L) * 1000L
        val result = SignalAnalyzer.analyze(TradingPair.GBP_USD, candles, nowMillis = nowMillis)

        assertEquals(SignalDirection.PUT, result.direction)
        assertTrue(result.isLiveData)
        assertTrue(result.confidencePercent in 55..89)
        assertTrue(result.reasons.isNotEmpty())
    }

    @Test
    fun analyze_choppyBlockedResistance_producesWaitWithFailedReasons() {
        val baseTs = 1700000000L
        val candles = (0 until 75).map { i ->
            val basePrice = when {
                i < 55 -> 162.0 - i * 0.03
                i == 68 -> 160.80
                else -> 160.30 + (i - 55) * 0.02
            }
            val high = if (i == 68) 160.82 else basePrice + 0.04
            val low = basePrice - 0.04
            Candle(
                timestampSec = baseTs + i * 60L,
                open = basePrice - 0.01,
                high = high,
                low = low,
                close = basePrice,
            )
        }.toMutableList()

        val lastIdx = candles.lastIndex
        candles[lastIdx - 1] = candles[lastIdx - 1].copy(close = 160.79, high = 160.81, low = 160.70)
        candles[lastIdx] = candles[lastIdx].copy(close = 160.75, high = 160.78, low = 160.71)

        val result = SignalAnalyzer.analyze(TradingPair.EUR_JPY, candles)
        assertEquals(SignalDirection.WAIT, result.direction)
        assertTrue(result.isLiveData)
        assertTrue(result.confidencePercent < 55)
        assertTrue(result.failedReasons.isNotEmpty())
    }
}
