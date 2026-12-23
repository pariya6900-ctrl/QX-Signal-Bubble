package com.example.domain

import com.example.model.CandleTimeframe
import kotlin.math.ceil
import kotlin.math.min

sealed interface AutoTickAction {
    /** Silently sample momentum during the candle without changing final signal or speaking. */
    data class SilentWatch(
        val periodStartMillis: Long,
        val timeframe: CandleTimeframe,
        val secondsUntilSignal: Int,
        val nextDelayMs: Long,
    ) : AutoTickAction

    /** Emitted at most once per candle period at T-5 seconds before candle close. */
    data class FireFinalSignal(
        val periodStartMillis: Long,
        val timeframe: CandleTimeframe,
        val targetMillis: Long,
    ) : AutoTickAction

    /** Idle countdown tick waiting for the next silent watch sample or next candle's T-5s mark. */
    data class Wait(
        val periodStartMillis: Long,
        val timeframe: CandleTimeframe,
        val secondsUntilSignal: Int,
        val nextDelayMs: Long,
    ) : AutoTickAction
}

/**
 * Wall-clock scheduler supporting 1m, 2m, and 5m candles and guaranteeing at most one
 * Auto Mode final signal per candle period, fired 5 seconds before close (T-5s):
 * - 1m: signals at :55 of each minute (00:55, 01:55, 02:55, ...)
 * - 2m: signals at 1:55 of each 2-minute boundary (01:55, 03:55, 05:55, ...)
 * - 5m: signals at 4:55 of each 5-minute boundary (04:55, 09:55, 14:55, ...)
 *
 * Rules:
 * - Deduplicates by candle-period start (`periodStartMillis`) per timeframe AND prevents
 *   firing twice in the same wall-clock minute across timeframe changes.
 * - If Auto Mode is enabled (or timeframe is changed) at or after the T-5s point of the
 *   current candle, skips that candle and waits for the next candle's T-5s.
 */
class AutoCandleScheduler(
    initialTimeframe: CandleTimeframe = CandleTimeframe.DEFAULT,
    private val watchIntervalMs: Long = WATCH_INTERVAL_MS,
    private val maxFireLatenessMs: Long = MAX_FIRE_LATENESS_MS,
    private val preFireQuietWindowMs: Long = PRE_FIRE_QUIET_WINDOW_MS,
) {
    private var timeframe: CandleTimeframe = initialTimeframe
    private var targetPeriodStartMillis: Long? = null
    private val firedPeriodStartByTimeframe = mutableMapOf<CandleTimeframe, Long>()
    private val geminiRequestedPeriodStartByTimeframe = mutableMapOf<CandleTimeframe, Long>()
    private var lastFiredMinuteIndex: Long = Long.MIN_VALUE
    private var lastWatchAtMillis: Long = Long.MIN_VALUE

    @Synchronized
    fun currentTimeframe(): CandleTimeframe = timeframe

    @Synchronized
    fun onAutoModeEnabled(nowMillis: Long) {
        armNextTargetLocked(nowMillis)
        lastWatchAtMillis = Long.MIN_VALUE
    }

    @Synchronized
    fun onAutoModeDisabled() {
        // Keep fired records so toggling OFF/ON inside the same candle cannot double-fire.
        targetPeriodStartMillis = null
        lastWatchAtMillis = Long.MIN_VALUE
    }

    @Synchronized
    fun onTimeframeChanged(newTimeframe: CandleTimeframe, nowMillis: Long) {
        if (timeframe == newTimeframe && targetPeriodStartMillis != null) return
        timeframe = newTimeframe
        armNextTargetLocked(nowMillis)
        lastWatchAtMillis = Long.MIN_VALUE
    }

    @Synchronized
    fun nextTargetMillis(nowMillis: Long): Long {
        val targetStart = ensureTargetPeriodStartLocked(nowMillis)
        return targetStart + timeframe.triggerOffsetMs
    }

    @Synchronized
    fun hasFiredForPeriod(tf: CandleTimeframe, periodStartMillis: Long): Boolean =
        firedPeriodStartByTimeframe[tf] == periodStartMillis

    @Synchronized
    fun isLockedForCurrentPeriod(nowMillis: Long): Boolean {
        val currentStart = periodStartOf(nowMillis, timeframe)
        val offset = nowMillis - currentStart
        val targetMinute = minuteOf(currentStart + timeframe.triggerOffsetMs)
        return firedPeriodStartByTimeframe[timeframe] == currentStart ||
            offset >= timeframe.triggerOffsetMs ||
            lastFiredMinuteIndex == targetMinute
    }

    /**
     * Returns the current candle's `periodStartMillis` at most ONCE per candle period+timeframe
     * when it is time to pre-fetch an AI vision opinion (1m: T-40s, 2m: T-80s, 5m: T-150s),
     * leaving at least [AI_MIN_START_BUFFER_BEFORE_DEADLINE_MS] before the T-6s AI deadline.
     * Never delays or blocks [nextAction].
     */
    @Synchronized
    fun shouldTriggerGeminiNow(nowMillis: Long): Long? {
        val tf = timeframe
        val currentStart = periodStartOf(nowMillis, tf)
        val targetStart = ensureTargetPeriodStartLocked(nowMillis)
        if (targetStart != currentStart) return null
        if (firedPeriodStartByTimeframe[tf] == currentStart) return null
        if (geminiRequestedPeriodStartByTimeframe[tf] == currentStart) return null

        val offsetInPeriod = nowMillis - currentStart
        val deadlineOffset = tf.periodMs - tf.aiDeadlineBeforeCloseMs
        val latestSafeOffset = deadlineOffset - AI_MIN_START_BUFFER_BEFORE_DEADLINE_MS
        if (offsetInPeriod < tf.geminiOffsetMs || offsetInPeriod >= latestSafeOffset) {
            return null
        }

        geminiRequestedPeriodStartByTimeframe[tf] = currentStart
        return currentStart
    }

    /** Exact wall-clock deadline by which Auto Mode AI must finish for the given candle (T-6s). */
    fun aiDeadlineMillis(periodStartMillis: Long, timeframe: CandleTimeframe): Long =
        periodStartMillis + timeframe.periodMs - timeframe.aiDeadlineBeforeCloseMs

    @Synchronized
    fun nextAction(nowMillis: Long): AutoTickAction {
        val tf = timeframe
        val periodMs = tf.periodMs
        val currentStart = periodStartOf(nowMillis, tf)
        var targetStart = ensureTargetPeriodStartLocked(nowMillis)

        // Device slept past an earlier candle period: skip missed signal and retarget cleanly.
        if (targetStart < currentStart) {
            targetStart = computeArmedPeriodStartLocked(nowMillis, tf)
            targetPeriodStartMillis = targetStart
            lastWatchAtMillis = Long.MIN_VALUE
        }

        val targetMillis = targetStart + tf.triggerOffsetMs

        // If we drifted past the max fire window of the current target candle, skip to next candle.
        if (currentStart == targetStart && nowMillis > targetMillis + maxFireLatenessMs) {
            targetStart = currentStart + periodMs
            targetPeriodStartMillis = targetStart
            lastWatchAtMillis = Long.MIN_VALUE
            val nextTarget = targetStart + tf.triggerOffsetMs
            val msUntilNext = (nextTarget - nowMillis).coerceAtLeast(MIN_WAIT_MS)
            return AutoTickAction.Wait(
                periodStartMillis = targetStart,
                timeframe = tf,
                secondsUntilSignal = secondsCeil(msUntilNext),
                nextDelayMs = min(COUNTDOWN_TICK_MS, msUntilNext),
            )
        }

        // Exact T-5s fire window of the armed candle (deduplicated by periodStart & minute).
        val currentMinute = minuteOf(nowMillis)
        if (currentStart == targetStart &&
            nowMillis >= targetMillis &&
            nowMillis <= targetMillis + maxFireLatenessMs &&
            firedPeriodStartByTimeframe[tf] != currentStart &&
            lastFiredMinuteIndex != currentMinute
        ) {
            firedPeriodStartByTimeframe[tf] = currentStart
            lastFiredMinuteIndex = currentMinute
            targetPeriodStartMillis = currentStart + periodMs
            lastWatchAtMillis = Long.MIN_VALUE
            return AutoTickAction.FireFinalSignal(
                periodStartMillis = currentStart,
                timeframe = tf,
                targetMillis = targetMillis,
            )
        }

        val msUntilTarget = (targetMillis - nowMillis).coerceAtLeast(MIN_WAIT_MS)
        val secsUntil = secondsCeil(msUntilTarget)

        // Waiting for the next candle period (enabled/changed after T-5s or already fired).
        if (targetStart > currentStart) {
            return AutoTickAction.Wait(
                periodStartMillis = targetStart,
                timeframe = tf,
                secondsUntilSignal = secsUntil,
                nextDelayMs = min(COUNTDOWN_TICK_MS, msUntilTarget),
            )
        }

        // Inside the active candle before T-5s: silently sample momentum at ~5s cadence.
        val watchDue = lastWatchAtMillis == Long.MIN_VALUE ||
            (nowMillis - lastWatchAtMillis) >= watchIntervalMs
        val safeFromFinalWindow = msUntilTarget >= preFireQuietWindowMs

        return if (watchDue && safeFromFinalWindow) {
            lastWatchAtMillis = nowMillis
            AutoTickAction.SilentWatch(
                periodStartMillis = currentStart,
                timeframe = tf,
                secondsUntilSignal = secsUntil,
                nextDelayMs = min(COUNTDOWN_TICK_MS, msUntilTarget),
            )
        } else {
            AutoTickAction.Wait(
                periodStartMillis = currentStart,
                timeframe = tf,
                secondsUntilSignal = secsUntil,
                nextDelayMs = min(COUNTDOWN_TICK_MS, msUntilTarget),
            )
        }
    }

    private fun armNextTargetLocked(nowMillis: Long) {
        targetPeriodStartMillis = computeArmedPeriodStartLocked(nowMillis, timeframe)
    }

    private fun ensureTargetPeriodStartLocked(nowMillis: Long): Long {
        val existing = targetPeriodStartMillis
        if (existing != null) return existing
        val computed = computeArmedPeriodStartLocked(nowMillis, timeframe)
        targetPeriodStartMillis = computed
        return computed
    }

    private fun computeArmedPeriodStartLocked(nowMillis: Long, tf: CandleTimeframe): Long {
        val currentStart = periodStartOf(nowMillis, tf)
        val offsetInPeriod = nowMillis - currentStart
        val targetMinute = minuteOf(currentStart + tf.triggerOffsetMs)
        return if (offsetInPeriod >= tf.triggerOffsetMs ||
            firedPeriodStartByTimeframe[tf] == currentStart ||
            lastFiredMinuteIndex == targetMinute
        ) {
            currentStart + tf.periodMs
        } else {
            currentStart
        }
    }

    private fun secondsCeil(delayMs: Long): Int =
        ceil(delayMs.coerceAtLeast(0L) / 1_000.0).toInt()

    companion object {
        const val MINUTE_MS = 60_000L
        const val TRIGGER_BEFORE_CLOSE_MS = 5_000L
        const val WATCH_INTERVAL_MS = 5_000L
        const val MAX_FIRE_LATENESS_MS = 3_500L
        const val PRE_FIRE_QUIET_WINDOW_MS = 2_500L
        const val AI_DEADLINE_BEFORE_CLOSE_MS = 6_000L
        const val AI_MIN_START_BUFFER_BEFORE_DEADLINE_MS = 3_000L
        const val COUNTDOWN_TICK_MS = 1_000L
        private const val MIN_WAIT_MS = 50L

        fun minuteOf(epochMillis: Long): Long = Math.floorDiv(epochMillis, MINUTE_MS)

        fun periodStartOf(epochMillis: Long, timeframe: CandleTimeframe): Long =
            Math.floorDiv(epochMillis, timeframe.periodMs) * timeframe.periodMs
    }
}
