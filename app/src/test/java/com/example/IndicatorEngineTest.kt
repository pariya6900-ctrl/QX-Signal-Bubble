package com.example

import com.example.domain.IndicatorBias
import com.example.domain.IndicatorEngine
import com.example.domain.LiveIndicatorSnapshot
import com.example.domain.MacdResult
import com.example.model.AnalysisSource
import com.example.model.CandleTimeframe
import com.example.model.SignalDirection
import com.example.model.SignalResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IndicatorEngineTest {

    private fun baseSignal(
        direction: SignalDirection = SignalDirection.CALL,
        confidence: Int = 62,
        shortReason: String = "buy momentum strong",
        proximityWarning: String? = null,
    ) = SignalResult(
        detectedPairLabel = "EUR/USD (OTC)",
        direction = direction,
        confidencePercent = confidence,
        signalTimeMillis = 1_000_000L,
        enterAtMillis = 1_005_000L,
        endsAtMillis = 1_065_000L,
        expiryLabel = "1 minute",
        isLiveData = true,
        lastCandleTimeSec = 1_000L,
        lastCandlePrice = 1.0842,
        reasons = listOf("Closed candle bullish"),
        failedReasons = emptyList(),
        source = AnalysisSource.SCREEN_ANALYSIS,
        proximityWarning = proximityWarning,
        shortReason = shortReason,
    )

    @Test
    fun computeEma_matchesKnownSeries() {
        val values = listOf(10.0, 11.0, 12.0, 13.0, 14.0, 15.0, 16.0, 17.0, 18.0, 19.0)
        // Too short for EMA9
        assertNull(IndicatorEngine.computeEma(values.take(8), 9))
        // First 9 values -> SMA = 14.0
        assertEquals(14.0, IndicatorEngine.computeEma(values.take(9), 9)!!, 1e-6)
        // 10th value = 19 -> k = 2/10 = 0.2 -> (19-14)*0.2 + 14 = 15.0
        assertEquals(15.0, IndicatorEngine.computeEma(values, 9)!!, 1e-6)
    }

    @Test
    fun computeRsi14_handlesWarmUpAllGainsAllLossesAndMixed() {
        val tooShort = (1..14).map { it.toDouble() }
        assertNull(IndicatorEngine.computeRsi14(tooShort))

        val strictlyUp = (1..20).map { it.toDouble() }
        assertEquals(100.0, IndicatorEngine.computeRsi14(strictlyUp)!!, 1e-6)

        val strictlyDown = (20 downTo 1).map { it.toDouble() }
        assertEquals(0.0, IndicatorEngine.computeRsi14(strictlyDown)!!, 1e-6)

        val flat = List(20) { 100.0 }
        assertEquals(50.0, IndicatorEngine.computeRsi14(flat)!!, 1e-6)

        // Balanced alternating +/-1 moves over 15 closes (7 gains, 7 losses) -> RSI 50
        val alternating = (0..14).map { if (it % 2 == 0) 100.0 else 101.0 }
        assertEquals(50.0, IndicatorEngine.computeRsi14(alternating)!!, 1e-6)
    }

    @Test
    fun computeMacd_requires35ClosesAndDetectsPositiveAndNegativeMomentum() {
        val rising = (1..34).map { 100.0 + it * 0.5 }
        assertNull(IndicatorEngine.computeMacd(rising))

        // Accelerating rally produces positive MACD line and positive histogram
        val acceleratingUp = (0 until 45).map { i -> 100.0 + (i * i) * 0.05 }
        val macdUp = IndicatorEngine.computeMacd(acceleratingUp)
        assertNotNull(macdUp)
        assertTrue(macdUp!!.macd > 0.0)
        assertTrue(macdUp.histogram > 0.0)
        assertEquals(IndicatorBias.BULLISH, macdUp.bias)

        // Accelerating drop produces negative MACD line and negative histogram
        val acceleratingDown = (0 until 45).map { i -> 200.0 - (i * i) * 0.05 }
        val macdDown = IndicatorEngine.computeMacd(acceleratingDown)
        assertNotNull(macdDown)
        assertTrue(macdDown!!.macd < 0.0)
        assertTrue(macdDown.histogram < 0.0)
        assertEquals(IndicatorBias.BEARISH, macdDown.bias)
    }

    @Test
    fun recordingCloses_dedupesPerCandleReportsCollectingAndResetsOnPairChangeOrGap() {
        val engine = IndicatorEngine()
        val minute = CandleTimeframe.M1.periodMs
        val t0 = 1_000L * minute

        // 0 closes -> collecting 0/15, no contribution
        val s0 = engine.snapshot(CandleTimeframe.M1)
        assertFalse(s0.hasAnyIndicator)
        assertEquals("Indicators: collecting 0/15", s0.formatSummary())
        val sig = baseSignal()
        assertEquals(sig, IndicatorEngine.applyToSignal(sig, s0))

        // Feed 7 completed candles with multiple OCR reads inside each candle (must dedupe!)
        for (c in 0..6) {
            val base = t0 + c * minute
            engine.recordPrice(CandleTimeframe.M1, "EUR/USD (OTC)", 1.0800 + c * 0.001, base + 10_000L)
            engine.recordPrice(CandleTimeframe.M1, "EUR/USD (OTC)", 1.0805 + c * 0.001, base + 30_000L)
            engine.recordPrice(CandleTimeframe.M1, "EUR/USD (OTC)", 1.0802 + c * 0.001, base + 50_000L)
        }
        // Advancing from 0..6 commits 0..5 = 6 completed closes (6 is pending)
        val s6 = engine.snapshot(CandleTimeframe.M1)
        assertEquals(6, s6.closeCount)
        assertEquals("Indicators: collecting 6/15", s6.formatSummary())

        // Unknown pair OCR blip must NOT reset existing series
        engine.recordPrice(CandleTimeframe.M1, "Unknown pair", 1.0880, t0 + 7 * minute + 10_000L)
        assertEquals(7, engine.snapshot(CandleTimeframe.M1).closeCount)

        // Known pair change resets series cleanly
        engine.recordPrice(CandleTimeframe.M1, "GBP/JPY (OTC)", 192.50, t0 + 7 * minute + 20_000L)
        assertEquals(0, engine.snapshot(CandleTimeframe.M1).closeCount)

        // Populate a few candles on GBP/JPY, then introduce a gap > 2 minutes -> resets series
        for (c in 8..11) {
            engine.recordPrice(CandleTimeframe.M1, "GBP/JPY (OTC)", 192.50 + c * 0.1, t0 + c * minute + 10_000L)
        }
        assertEquals(4, engine.snapshot(CandleTimeframe.M1).closeCount)

        engine.recordPrice(CandleTimeframe.M1, "GBP/JPY (OTC)", 194.00, t0 + 15 * minute + 10_000L)
        assertEquals(0, engine.snapshot(CandleTimeframe.M1).closeCount)
    }

    @Test
    fun applyToSignal_boostsAlignedCapsDeltaPreservesWaitLessAndWarnsAtExtremes() {
        val bullishSnap = LiveIndicatorSnapshot(
            timeframe = CandleTimeframe.M1,
            pairLabel = "EUR/USD (OTC)",
            closeCount = 40,
            ema9 = 1.0860,
            ema21 = 1.0840,
            rsi14 = 62.0,
            macd = MacdResult(macd = 0.0005, signal = 0.0002, histogram = 0.0003),
        )
        assertEquals("EMA ↑ • RSI 62 • MACD ↑", bullishSnap.formatSummary())

        val aligned = IndicatorEngine.applyToSignal(baseSignal(SignalDirection.CALL, 62), bullishSnap)
        assertEquals(SignalDirection.CALL, aligned.direction)
        assertEquals(70, aligned.confidencePercent) // +3 EMA +3 MACD +2 RSI = +8 (cap)
        assertTrue(aligned.reasons.first().contains("Indicators agree"))
        assertTrue(aligned.shortReason!!.contains("EMA ↑"))

        // Opposing PUT signal lowers confidence (capped -10) and NEVER turns into WAIT
        val opposed = IndicatorEngine.applyToSignal(baseSignal(SignalDirection.PUT, 55), bullishSnap)
        assertEquals(SignalDirection.PUT, opposed.direction)
        assertEquals(50, opposed.confidencePercent) // clamped to MIN_DIRECTIONAL_CONF 50
        assertTrue(opposed.failedReasons.first().contains("Indicators mixed"))

        // Overbought RSI near resistance adds pullback warning and lowers CALL confidence
        val obSnap = LiveIndicatorSnapshot(
            timeframe = CandleTimeframe.M1,
            pairLabel = "EUR/USD (OTC)",
            closeCount = 40,
            ema9 = 1.0860,
            ema21 = 1.0840,
            rsi14 = 74.0,
            macd = MacdResult(macd = 0.0005, signal = 0.0002, histogram = 0.0003),
        )
        val obCall = IndicatorEngine.applyToSignal(
            baseSignal(SignalDirection.CALL, 66, proximityWarning = "Near resistance"),
            obSnap,
        )
        assertEquals(SignalDirection.CALL, obCall.direction)
        assertTrue(obCall.proximityWarning!!.contains(IndicatorEngine.OVERBOUGHT_PULLBACK_WARNING))
        // +3 EMA +3 MACD -5 RSI OB = +1
        assertEquals(67, obCall.confidencePercent)

        // Oversold RSI near support adds pullback warning and lowers PUT confidence
        val osSnap = LiveIndicatorSnapshot(
            timeframe = CandleTimeframe.M1,
            pairLabel = "EUR/USD (OTC)",
            closeCount = 40,
            ema9 = 1.0810,
            ema21 = 1.0830,
            rsi14 = 25.0,
            macd = MacdResult(macd = -0.0005, signal = -0.0002, histogram = -0.0003),
        )
        val osPut = IndicatorEngine.applyToSignal(
            baseSignal(SignalDirection.PUT, 66, proximityWarning = "Near support"),
            osSnap,
        )
        assertEquals(SignalDirection.PUT, osPut.direction)
        assertTrue(osPut.proximityWarning!!.contains(IndicatorEngine.OVERSOLD_PULLBACK_WARNING))
        assertEquals(67, osPut.confidencePercent)
    }
}
