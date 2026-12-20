package com.example

import com.example.domain.AutoCandleScheduler
import com.example.domain.AutoTickAction
import com.example.model.CandleTimeframe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoCandleSchedulerTest {

    // Base epoch aligned to an exact 10-minute boundary (1000 * 60_000L = 100 * 10m)
    private val base10m = 1_000L * AutoCandleScheduler.MINUTE_MS
    private val oneMin = AutoCandleScheduler.MINUTE_MS

    @Test
    fun oneMinute_watchesSilentlyAndFiresExactlyOnceAtSecond50() {
        val scheduler = AutoCandleScheduler(initialTimeframe = CandleTimeframe.M1)
        scheduler.onAutoModeEnabled(base10m + 10_000L)

        // At 00:10 -> silent watch, 40s until 00:50
        val a10 = scheduler.nextAction(base10m + 10_000L)
        assertTrue(a10 is AutoTickAction.SilentWatch)
        assertEquals(40, (a10 as AutoTickAction.SilentWatch).secondsUntilSignal)
        assertEquals(CandleTimeframe.M1, a10.timeframe)

        // At 00:12 -> wait (watch interval is 5s)
        assertTrue(scheduler.nextAction(base10m + 12_000L) is AutoTickAction.Wait)

        // At 00:15 -> silent watch again
        assertTrue(scheduler.nextAction(base10m + 15_000L) is AutoTickAction.SilentWatch)

        // At 00:48 -> within 2.5s quiet window before 00:50
        val a48 = scheduler.nextAction(base10m + 48_000L)
        assertTrue(a48 is AutoTickAction.Wait)
        assertEquals(2, (a48 as AutoTickAction.Wait).secondsUntilSignal)

        // At 00:49.500 -> waits precisely 500ms to 00:50.000
        val a495 = scheduler.nextAction(base10m + 49_500L)
        assertTrue(a495 is AutoTickAction.Wait)
        assertEquals(500L, (a495 as AutoTickAction.Wait).nextDelayMs)

        // At 00:50.000 -> FIRE once for period base10m
        val fire = scheduler.nextAction(base10m + 50_000L)
        assertTrue(fire is AutoTickAction.FireFinalSignal)
        assertEquals(base10m, (fire as AutoTickAction.FireFinalSignal).periodStartMillis)
        assertTrue(scheduler.hasFiredForPeriod(CandleTimeframe.M1, base10m))

        // Re-entry / drift in the exact same candle MUST NOT fire again
        assertTrue(scheduler.nextAction(base10m + 50_010L) is AutoTickAction.Wait)
        assertTrue(scheduler.nextAction(base10m + 52_000L) is AutoTickAction.Wait)
        assertTrue(scheduler.nextAction(base10m + 55_000L) is AutoTickAction.Wait)

        // Next candle 01:00 starts silent watching, fires once at 01:50
        val watchNext = scheduler.nextAction(base10m + oneMin)
        assertTrue(watchNext is AutoTickAction.SilentWatch)
        assertEquals(base10m + oneMin, (watchNext as AutoTickAction.SilentWatch).periodStartMillis)

        val fireNext = scheduler.nextAction(base10m + oneMin + 50_000L)
        assertTrue(fireNext is AutoTickAction.FireFinalSignal)
        assertEquals(base10m + oneMin, (fireNext as AutoTickAction.FireFinalSignal).periodStartMillis)
    }

    @Test
    fun twoMinutes_signalsAt150And350_deduplicatedByPeriodStart() {
        val scheduler = AutoCandleScheduler(initialTimeframe = CandleTimeframe.M2)
        // Enable at 00:10 inside the 00:00-01:59 candle
        scheduler.onAutoModeEnabled(base10m + 10_000L)

        // Target is 01:50 (100 seconds away from 00:10)
        assertEquals(base10m + oneMin + 50_000L, scheduler.nextTargetMillis(base10m + 10_000L))

        val watch0 = scheduler.nextAction(base10m + 10_000L)
        assertTrue(watch0 is AutoTickAction.SilentWatch)
        assertEquals(100, (watch0 as AutoTickAction.SilentWatch).secondsUntilSignal)

        // At 00:50 (NOT T-10s for 2m!) -> must NOT fire
        val at050 = scheduler.nextAction(base10m + 50_000L)
        assertFalse(at050 is AutoTickAction.FireFinalSignal)

        // At 01:50.000 -> FIRE once for candle 00:00-01:59
        val fire1 = scheduler.nextAction(base10m + oneMin + 50_000L)
        assertTrue(fire1 is AutoTickAction.FireFinalSignal)
        assertEquals(base10m, (fire1 as AutoTickAction.FireFinalSignal).periodStartMillis)
        assertEquals(CandleTimeframe.M2, fire1.timeframe)

        // Re-entry at 01:51 -> waits for 03:50
        assertTrue(scheduler.nextAction(base10m + oneMin + 51_000L) is AutoTickAction.Wait)
        assertEquals(base10m + 3 * oneMin + 50_000L, scheduler.nextTargetMillis(base10m + oneMin + 51_000L))

        // At 03:50.000 -> FIRE once for candle 02:00-03:59
        val fire2 = scheduler.nextAction(base10m + 3 * oneMin + 50_000L)
        assertTrue(fire2 is AutoTickAction.FireFinalSignal)
        assertEquals(base10m + 2 * oneMin, (fire2 as AutoTickAction.FireFinalSignal).periodStartMillis)
    }

    @Test
    fun fiveMinutes_signalsAt450And950_deduplicatedByPeriodStart() {
        val scheduler = AutoCandleScheduler(initialTimeframe = CandleTimeframe.M5)
        // Enable at 00:30 inside the 00:00-04:59 candle
        scheduler.onAutoModeEnabled(base10m + 30_000L)

        // Target is 04:50
        assertEquals(base10m + 4 * oneMin + 50_000L, scheduler.nextTargetMillis(base10m + 30_000L))

        // Must NOT fire at 00:50, 01:50, 02:50, or 03:50
        assertFalse(scheduler.nextAction(base10m + 50_000L) is AutoTickAction.FireFinalSignal)
        assertFalse(scheduler.nextAction(base10m + oneMin + 50_000L) is AutoTickAction.FireFinalSignal)
        assertFalse(scheduler.nextAction(base10m + 2 * oneMin + 50_000L) is AutoTickAction.FireFinalSignal)
        assertFalse(scheduler.nextAction(base10m + 3 * oneMin + 50_000L) is AutoTickAction.FireFinalSignal)

        // At 04:50.000 -> FIRE once for candle 00:00-04:59
        val fire1 = scheduler.nextAction(base10m + 4 * oneMin + 50_000L)
        assertTrue(fire1 is AutoTickAction.FireFinalSignal)
        assertEquals(base10m, (fire1 as AutoTickAction.FireFinalSignal).periodStartMillis)
        assertEquals(CandleTimeframe.M5, fire1.timeframe)

        // Next target is 09:50
        assertEquals(base10m + 9 * oneMin + 50_000L, scheduler.nextTargetMillis(base10m + 4 * oneMin + 51_000L))

        // Duplicate check at 04:52
        assertTrue(scheduler.nextAction(base10m + 4 * oneMin + 52_000L) is AutoTickAction.Wait)

        // At 09:50.000 -> FIRE once for candle 05:00-09:59
        val fire2 = scheduler.nextAction(base10m + 9 * oneMin + 50_000L)
        assertTrue(fire2 is AutoTickAction.FireFinalSignal)
        assertEquals(base10m + 5 * oneMin, (fire2 as AutoTickAction.FireFinalSignal).periodStartMillis)
    }

    @Test
    fun enabledOrTimeframeChangedAfterTMinus10s_waitsForNextCandle() {
        val scheduler = AutoCandleScheduler(initialTimeframe = CandleTimeframe.M5)
        // Enabled at 04:50.000 (T-10s exact) -> skip 00:00-04:59, wait for 09:50
        scheduler.onAutoModeEnabled(base10m + 4 * oneMin + 50_000L)
        val at450 = scheduler.nextAction(base10m + 4 * oneMin + 50_000L)
        assertTrue(at450 is AutoTickAction.Wait)
        assertEquals(base10m + 9 * oneMin + 50_000L, scheduler.nextTargetMillis(base10m + 4 * oneMin + 50_000L))

        // Switching to 2m at 01:53 (after 2m's 01:50 T-10s) -> wait for 03:50
        scheduler.onTimeframeChanged(CandleTimeframe.M2, base10m + oneMin + 53_000L)
        assertEquals(base10m + 3 * oneMin + 50_000L, scheduler.nextTargetMillis(base10m + oneMin + 53_000L))
        assertTrue(scheduler.nextAction(base10m + oneMin + 53_000L) is AutoTickAction.Wait)

        // Switching to 1m at 01:54 (after 1m's 01:50) -> wait for 02:50
        scheduler.onTimeframeChanged(CandleTimeframe.M1, base10m + oneMin + 54_000L)
        assertEquals(base10m + 2 * oneMin + 50_000L, scheduler.nextTargetMillis(base10m + oneMin + 54_000L))
        assertTrue(scheduler.nextAction(base10m + oneMin + 54_000L) is AutoTickAction.Wait)
    }

    @Test
    fun switchingTimeframeAfterFiring_neverCausesDuplicateSignalInSameMinute() {
        val scheduler = AutoCandleScheduler(initialTimeframe = CandleTimeframe.M1)
        scheduler.onAutoModeEnabled(base10m + oneMin + 10_000L)

        // Fires 1m signal at 01:50.000
        assertTrue(scheduler.nextAction(base10m + oneMin + 50_000L) is AutoTickAction.FireFinalSignal)

        // Switch 1m -> 2m at 01:50.200: must NOT fire again at 01:50; targets 03:50
        scheduler.onTimeframeChanged(CandleTimeframe.M2, base10m + oneMin + 50_200L)
        assertTrue(scheduler.nextAction(base10m + oneMin + 50_200L) is AutoTickAction.Wait)
        assertEquals(base10m + 3 * oneMin + 50_000L, scheduler.nextTargetMillis(base10m + oneMin + 50_200L))

        // Switch 2m -> 1m at 01:51.000: must still NOT fire in 01:xx; targets 02:50
        scheduler.onTimeframeChanged(CandleTimeframe.M1, base10m + oneMin + 51_000L)
        assertTrue(scheduler.nextAction(base10m + oneMin + 51_000L) is AutoTickAction.Wait)
        assertEquals(base10m + 2 * oneMin + 50_000L, scheduler.nextTargetMillis(base10m + oneMin + 51_000L))

        // Switch to 5m at 01:51.000: current 5m candle ends at 04:50 (different minute, valid)
        scheduler.onTimeframeChanged(CandleTimeframe.M5, base10m + oneMin + 51_000L)
        assertEquals(base10m + 4 * oneMin + 50_000L, scheduler.nextTargetMillis(base10m + oneMin + 51_000L))
    }

    @Test
    fun togglingOffAndOnInSameCandleAfterFiring_doesNotFireTwice() {
        val scheduler = AutoCandleScheduler(initialTimeframe = CandleTimeframe.M2)
        scheduler.onAutoModeEnabled(base10m + 10_000L)

        // Fires at 01:50.000
        assertTrue(scheduler.nextAction(base10m + oneMin + 50_000L) is AutoTickAction.FireFinalSignal)

        // Toggle OFF then ON in same candle at 01:52
        scheduler.onAutoModeDisabled()
        scheduler.onAutoModeEnabled(base10m + oneMin + 52_000L)
        assertTrue(scheduler.nextAction(base10m + oneMin + 52_000L) is AutoTickAction.Wait)

        // Fires normally on next 2m candle at 03:50
        assertTrue(scheduler.nextAction(base10m + 3 * oneMin + 50_000L) is AutoTickAction.FireFinalSignal)
    }

    @Test
    fun missedPeriodAndLateWake_skipStaleSignalAndRetargetCleanly() {
        val scheduler = AutoCandleScheduler(initialTimeframe = CandleTimeframe.M5)
        scheduler.onAutoModeEnabled(base10m + 10_000L)

        // Device sleeps past 04:50 to 07:15
        val wokeAt = base10m + 7 * oneMin + 15_000L
        val action = scheduler.nextAction(wokeAt)
        assertTrue(action is AutoTickAction.SilentWatch || action is AutoTickAction.Wait)
        assertFalse(scheduler.hasFiredForPeriod(CandleTimeframe.M5, base10m))
        assertEquals(base10m + 9 * oneMin + 50_000L, scheduler.nextTargetMillis(wokeAt))

        // Late wake past max fire window at 09:57.500 skips to 14:50
        val late = base10m + 9 * oneMin + 57_500L
        assertTrue(scheduler.nextAction(late) is AutoTickAction.Wait)
        assertFalse(scheduler.hasFiredForPeriod(CandleTimeframe.M5, base10m + 5 * oneMin))
        assertEquals(base10m + 14 * oneMin + 50_000L, scheduler.nextTargetMillis(late))
    }
}
