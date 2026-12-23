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
    fun oneMinute_watchesSilentlyAndFiresExactlyOnceAtSecond55() {
        val scheduler = AutoCandleScheduler(initialTimeframe = CandleTimeframe.M1)
        scheduler.onAutoModeEnabled(base10m + 10_000L)

        // At 00:10 -> silent watch, 45s until 00:55
        val a10 = scheduler.nextAction(base10m + 10_000L)
        assertTrue(a10 is AutoTickAction.SilentWatch)
        assertEquals(45, (a10 as AutoTickAction.SilentWatch).secondsUntilSignal)
        assertEquals(CandleTimeframe.M1, a10.timeframe)

        // At 00:12 -> wait (watch interval is 5s)
        assertTrue(scheduler.nextAction(base10m + 12_000L) is AutoTickAction.Wait)

        // At 00:15 -> silent watch again
        assertTrue(scheduler.nextAction(base10m + 15_000L) is AutoTickAction.SilentWatch)

        // At 00:50 -> MUST NOT fire at old T-10s mark
        assertFalse(scheduler.nextAction(base10m + 50_000L) is AutoTickAction.FireFinalSignal)

        // At 00:53 -> within 2.5s quiet window before 00:55
        val a53 = scheduler.nextAction(base10m + 53_000L)
        assertTrue(a53 is AutoTickAction.Wait)
        assertEquals(2, (a53 as AutoTickAction.Wait).secondsUntilSignal)

        // At 00:54.500 -> waits precisely 500ms to 00:55.000
        val a545 = scheduler.nextAction(base10m + 54_500L)
        assertTrue(a545 is AutoTickAction.Wait)
        assertEquals(500L, (a545 as AutoTickAction.Wait).nextDelayMs)

        // At 00:55.000 -> FIRE once for period base10m
        val fire = scheduler.nextAction(base10m + 55_000L)
        assertTrue(fire is AutoTickAction.FireFinalSignal)
        assertEquals(base10m, (fire as AutoTickAction.FireFinalSignal).periodStartMillis)
        assertTrue(scheduler.hasFiredForPeriod(CandleTimeframe.M1, base10m))

        // Re-entry / drift in the exact same candle MUST NOT fire again
        assertTrue(scheduler.nextAction(base10m + 55_010L) is AutoTickAction.Wait)
        assertTrue(scheduler.nextAction(base10m + 56_500L) is AutoTickAction.Wait)
        assertTrue(scheduler.nextAction(base10m + 58_000L) is AutoTickAction.Wait)

        // Next candle 01:00 starts silent watching, fires once at 01:55
        val watchNext = scheduler.nextAction(base10m + oneMin)
        assertTrue(watchNext is AutoTickAction.SilentWatch)
        assertEquals(base10m + oneMin, (watchNext as AutoTickAction.SilentWatch).periodStartMillis)

        val fireNext = scheduler.nextAction(base10m + oneMin + 55_000L)
        assertTrue(fireNext is AutoTickAction.FireFinalSignal)
        assertEquals(base10m + oneMin, (fireNext as AutoTickAction.FireFinalSignal).periodStartMillis)
    }

    @Test
    fun twoMinutes_signalsAt155And355_deduplicatedByPeriodStart() {
        val scheduler = AutoCandleScheduler(initialTimeframe = CandleTimeframe.M2)
        // Enable at 00:10 inside the 00:00-01:59 candle
        scheduler.onAutoModeEnabled(base10m + 10_000L)

        // Target is 01:55 (105 seconds away from 00:10)
        assertEquals(base10m + oneMin + 55_000L, scheduler.nextTargetMillis(base10m + 10_000L))

        val watch0 = scheduler.nextAction(base10m + 10_000L)
        assertTrue(watch0 is AutoTickAction.SilentWatch)
        assertEquals(105, (watch0 as AutoTickAction.SilentWatch).secondsUntilSignal)

        // At 00:55 and 01:50 (NOT T-5s for 2m!) -> must NOT fire
        assertFalse(scheduler.nextAction(base10m + 55_000L) is AutoTickAction.FireFinalSignal)
        assertFalse(scheduler.nextAction(base10m + oneMin + 50_000L) is AutoTickAction.FireFinalSignal)

        // At 01:55.000 -> FIRE once for candle 00:00-01:59
        val fire1 = scheduler.nextAction(base10m + oneMin + 55_000L)
        assertTrue(fire1 is AutoTickAction.FireFinalSignal)
        assertEquals(base10m, (fire1 as AutoTickAction.FireFinalSignal).periodStartMillis)
        assertEquals(CandleTimeframe.M2, fire1.timeframe)

        // Re-entry at 01:56 -> waits for 03:55
        assertTrue(scheduler.nextAction(base10m + oneMin + 56_000L) is AutoTickAction.Wait)
        assertEquals(base10m + 3 * oneMin + 55_000L, scheduler.nextTargetMillis(base10m + oneMin + 56_000L))

        // At 03:55.000 -> FIRE once for candle 02:00-03:59
        val fire2 = scheduler.nextAction(base10m + 3 * oneMin + 55_000L)
        assertTrue(fire2 is AutoTickAction.FireFinalSignal)
        assertEquals(base10m + 2 * oneMin, (fire2 as AutoTickAction.FireFinalSignal).periodStartMillis)
    }

    @Test
    fun fiveMinutes_signalsAt455And955_deduplicatedByPeriodStart() {
        val scheduler = AutoCandleScheduler(initialTimeframe = CandleTimeframe.M5)
        // Enable at 00:30 inside the 00:00-04:59 candle
        scheduler.onAutoModeEnabled(base10m + 30_000L)

        // Target is 04:55
        assertEquals(base10m + 4 * oneMin + 55_000L, scheduler.nextTargetMillis(base10m + 30_000L))

        // Must NOT fire at 00:55, 01:55, 02:55, 03:55, or 04:50
        assertFalse(scheduler.nextAction(base10m + 55_000L) is AutoTickAction.FireFinalSignal)
        assertFalse(scheduler.nextAction(base10m + oneMin + 55_000L) is AutoTickAction.FireFinalSignal)
        assertFalse(scheduler.nextAction(base10m + 2 * oneMin + 55_000L) is AutoTickAction.FireFinalSignal)
        assertFalse(scheduler.nextAction(base10m + 3 * oneMin + 55_000L) is AutoTickAction.FireFinalSignal)
        assertFalse(scheduler.nextAction(base10m + 4 * oneMin + 50_000L) is AutoTickAction.FireFinalSignal)

        // At 04:55.000 -> FIRE once for candle 00:00-04:59
        val fire1 = scheduler.nextAction(base10m + 4 * oneMin + 55_000L)
        assertTrue(fire1 is AutoTickAction.FireFinalSignal)
        assertEquals(base10m, (fire1 as AutoTickAction.FireFinalSignal).periodStartMillis)
        assertEquals(CandleTimeframe.M5, fire1.timeframe)

        // Next target is 09:55
        assertEquals(base10m + 9 * oneMin + 55_000L, scheduler.nextTargetMillis(base10m + 4 * oneMin + 56_000L))

        // Duplicate check at 04:57
        assertTrue(scheduler.nextAction(base10m + 4 * oneMin + 57_000L) is AutoTickAction.Wait)

        // At 09:55.000 -> FIRE once for candle 05:00-09:59
        val fire2 = scheduler.nextAction(base10m + 9 * oneMin + 55_000L)
        assertTrue(fire2 is AutoTickAction.FireFinalSignal)
        assertEquals(base10m + 5 * oneMin, (fire2 as AutoTickAction.FireFinalSignal).periodStartMillis)
    }

    @Test
    fun enabledOrTimeframeChangedAfterTMinus5s_waitsForNextCandle() {
        val scheduler = AutoCandleScheduler(initialTimeframe = CandleTimeframe.M5)
        // Enabled at 04:55.000 (T-5s exact) -> skip 00:00-04:59, wait for 09:55
        scheduler.onAutoModeEnabled(base10m + 4 * oneMin + 55_000L)
        val at455 = scheduler.nextAction(base10m + 4 * oneMin + 55_000L)
        assertTrue(at455 is AutoTickAction.Wait)
        assertEquals(base10m + 9 * oneMin + 55_000L, scheduler.nextTargetMillis(base10m + 4 * oneMin + 55_000L))

        // Switching to 2m at 01:56 (after 2m's 01:55 T-5s) -> wait for 03:55
        scheduler.onTimeframeChanged(CandleTimeframe.M2, base10m + oneMin + 56_000L)
        assertEquals(base10m + 3 * oneMin + 55_000L, scheduler.nextTargetMillis(base10m + oneMin + 56_000L))
        assertTrue(scheduler.nextAction(base10m + oneMin + 56_000L) is AutoTickAction.Wait)

        // Switching to 1m at 01:57 (after 1m's 01:55) -> wait for 02:55
        scheduler.onTimeframeChanged(CandleTimeframe.M1, base10m + oneMin + 57_000L)
        assertEquals(base10m + 2 * oneMin + 55_000L, scheduler.nextTargetMillis(base10m + oneMin + 57_000L))
        assertTrue(scheduler.nextAction(base10m + oneMin + 57_000L) is AutoTickAction.Wait)
    }

    @Test
    fun switchingTimeframeAfterFiring_neverCausesDuplicateSignalInSameMinute() {
        val scheduler = AutoCandleScheduler(initialTimeframe = CandleTimeframe.M1)
        scheduler.onAutoModeEnabled(base10m + oneMin + 10_000L)

        // Fires 1m signal at 01:55.000
        assertTrue(scheduler.nextAction(base10m + oneMin + 55_000L) is AutoTickAction.FireFinalSignal)

        // Switch 1m -> 2m at 01:55.200: must NOT fire again at 01:55; targets 03:55
        scheduler.onTimeframeChanged(CandleTimeframe.M2, base10m + oneMin + 55_200L)
        assertTrue(scheduler.nextAction(base10m + oneMin + 55_200L) is AutoTickAction.Wait)
        assertEquals(base10m + 3 * oneMin + 55_000L, scheduler.nextTargetMillis(base10m + oneMin + 55_200L))

        // Switch 2m -> 1m at 01:56.000: must still NOT fire in 01:xx; targets 02:55
        scheduler.onTimeframeChanged(CandleTimeframe.M1, base10m + oneMin + 56_000L)
        assertTrue(scheduler.nextAction(base10m + oneMin + 56_000L) is AutoTickAction.Wait)
        assertEquals(base10m + 2 * oneMin + 55_000L, scheduler.nextTargetMillis(base10m + oneMin + 56_000L))

        // Switch to 5m at 01:56.000: current 5m candle ends at 04:55 (different minute, valid)
        scheduler.onTimeframeChanged(CandleTimeframe.M5, base10m + oneMin + 56_000L)
        assertEquals(base10m + 4 * oneMin + 55_000L, scheduler.nextTargetMillis(base10m + oneMin + 56_000L))
    }

    @Test
    fun togglingOffAndOnInSameCandleAfterFiring_doesNotFireTwice() {
        val scheduler = AutoCandleScheduler(initialTimeframe = CandleTimeframe.M2)
        scheduler.onAutoModeEnabled(base10m + 10_000L)

        // Fires at 01:55.000
        assertTrue(scheduler.nextAction(base10m + oneMin + 55_000L) is AutoTickAction.FireFinalSignal)

        // Toggle OFF then ON in same candle at 01:57
        scheduler.onAutoModeDisabled()
        scheduler.onAutoModeEnabled(base10m + oneMin + 57_000L)
        assertTrue(scheduler.nextAction(base10m + oneMin + 57_000L) is AutoTickAction.Wait)

        // Fires normally on next 2m candle at 03:55
        assertTrue(scheduler.nextAction(base10m + 3 * oneMin + 55_000L) is AutoTickAction.FireFinalSignal)
    }

    @Test
    fun missedPeriodAndLateWake_skipStaleSignalAndRetargetCleanly() {
        val scheduler = AutoCandleScheduler(initialTimeframe = CandleTimeframe.M5)
        scheduler.onAutoModeEnabled(base10m + 10_000L)

        // Device sleeps past 04:55 to 07:15
        val wokeAt = base10m + 7 * oneMin + 15_000L
        val action = scheduler.nextAction(wokeAt)
        assertTrue(action is AutoTickAction.SilentWatch || action is AutoTickAction.Wait)
        assertFalse(scheduler.hasFiredForPeriod(CandleTimeframe.M5, base10m))
        assertEquals(base10m + 9 * oneMin + 55_000L, scheduler.nextTargetMillis(wokeAt))

        // Late wake past 3.5s max fire window at 09:59.000 skips to 14:55 (no late signal at :59!)
        val late = base10m + 9 * oneMin + 59_000L
        assertTrue(scheduler.nextAction(late) is AutoTickAction.Wait)
        assertFalse(scheduler.hasFiredForPeriod(CandleTimeframe.M5, base10m + 5 * oneMin))
        assertEquals(base10m + 14 * oneMin + 55_000L, scheduler.nextTargetMillis(late))
    }

    @Test
    fun geminiPrefetch_oneMinute_firesOnceAtTMinus40sAndRespectsTMinus6sDeadline() {
        val scheduler = AutoCandleScheduler(initialTimeframe = CandleTimeframe.M1)
        scheduler.onAutoModeEnabled(base10m + 5_000L)

        // 1m candle starts AI at T-40s = 00:20, deadline = T-6s = 00:54, latest start = 00:51
        assertEquals(base10m + 54_000L, scheduler.aiDeadlineMillis(base10m, CandleTimeframe.M1))
        assertEquals(null, scheduler.shouldTriggerGeminiNow(base10m + 19_999L))
        assertEquals(base10m, scheduler.shouldTriggerGeminiNow(base10m + 20_000L))

        // Re-entry in same candle -> null (deduplicated)
        assertEquals(null, scheduler.shouldTriggerGeminiNow(base10m + 30_000L))
        assertEquals(null, scheduler.shouldTriggerGeminiNow(base10m + 44_000L))

        // T-5s final signal STILL fires strictly on time at 00:55
        val fire = scheduler.nextAction(base10m + 55_000L)
        assertTrue(fire is AutoTickAction.FireFinalSignal)
        assertEquals(base10m, (fire as AutoTickAction.FireFinalSignal).periodStartMillis)

        // Next candle 01:00 -> at 01:51 (only 3s before 01:54 deadline), skip late AI call
        assertEquals(null, scheduler.shouldTriggerGeminiNow(base10m + oneMin + 51_000L))
        assertTrue(scheduler.nextAction(base10m + oneMin + 55_000L) is AutoTickAction.FireFinalSignal)
    }

    @Test
    fun geminiPrefetch_twoMinutesAndFiveMinutes_matchExactStartTimesAndDeadlines() {
        // 2m candle: T-80s = 0:40, deadline = 1:54, latest start = 1:51
        val s2 = AutoCandleScheduler(initialTimeframe = CandleTimeframe.M2)
        s2.onAutoModeEnabled(base10m + 5_000L)
        assertEquals(base10m + oneMin + 54_000L, s2.aiDeadlineMillis(base10m, CandleTimeframe.M2))
        assertEquals(null, s2.shouldTriggerGeminiNow(base10m + 39_999L))
        assertEquals(base10m, s2.shouldTriggerGeminiNow(base10m + 40_000L))
        assertEquals(null, s2.shouldTriggerGeminiNow(base10m + oneMin + 20_000L))
        assertTrue(s2.nextAction(base10m + oneMin + 55_000L) is AutoTickAction.FireFinalSignal)
        // Next 2m candle (02:00 - 03:59) triggers at 02:40
        assertEquals(base10m + 2 * oneMin, s2.shouldTriggerGeminiNow(base10m + 2 * oneMin + 40_000L))
        assertEquals(null, s2.shouldTriggerGeminiNow(base10m + 2 * oneMin + 50_000L))

        // 5m candle: T-150s = 2:30, deadline = 4:54, latest start = 4:51
        val s5 = AutoCandleScheduler(initialTimeframe = CandleTimeframe.M5)
        s5.onAutoModeEnabled(base10m + 5_000L)
        assertEquals(base10m + 4 * oneMin + 54_000L, s5.aiDeadlineMillis(base10m, CandleTimeframe.M5))
        assertEquals(null, s5.shouldTriggerGeminiNow(base10m + 2 * oneMin + 29_999L))
        assertEquals(base10m, s5.shouldTriggerGeminiNow(base10m + 2 * oneMin + 30_000L))
        assertEquals(null, s5.shouldTriggerGeminiNow(base10m + 3 * oneMin))
        assertTrue(s5.nextAction(base10m + 4 * oneMin + 55_000L) is AutoTickAction.FireFinalSignal)
        // Next 5m candle (05:00 - 09:59) triggers at 07:30
        assertEquals(base10m + 5 * oneMin, s5.shouldTriggerGeminiNow(base10m + 7 * oneMin + 30_000L))
    }

    @Test
    fun geminiPrefetch_enabledAfterTMinus5s_doesNotRequestForSkippedCandle() {
        val scheduler = AutoCandleScheduler(initialTimeframe = CandleTimeframe.M1)
        scheduler.onAutoModeEnabled(base10m + 56_000L)
        assertEquals(null, scheduler.shouldTriggerGeminiNow(base10m + 56_000L))
        // Skips to next minute's candle 01:00 -> T-40s = 01:20
        assertEquals(null, scheduler.shouldTriggerGeminiNow(base10m + oneMin + 19_000L))
        assertEquals(base10m + oneMin, scheduler.shouldTriggerGeminiNow(base10m + oneMin + 20_000L))
    }
}
