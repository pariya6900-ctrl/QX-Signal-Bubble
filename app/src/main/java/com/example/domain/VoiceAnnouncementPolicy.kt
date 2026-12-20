package com.example.domain

import com.example.model.AnalysisSource
import com.example.model.SignalDirection
import com.example.model.SignalResult
import kotlin.math.abs

/**
 * Decides when to announce a signal via TextToSpeech so Auto Mode never repeats
 * the same CALL/PUT/WAIT signal over and over.
 *
 * Rules:
 * - Speaks "UP, <conf> percent" for CALL and "DOWN, <conf> percent" for PUT.
 * - Speaks immediately on first actionable signal or whenever direction changes.
 * - If direction stays the same, stays silent until at least [REPEAT_COOLDOWN_MS] (60s)
 *   has passed AND the setup is clearly new (pair, candle sequence, pattern, or >=6% conf shift).
 * - Never repeats WAIT; speaks "WAIT" only once when transitioning from CALL/PUT to WAIT.
 */
class VoiceAnnouncementPolicy(
    private val repeatCooldownMs: Long = REPEAT_COOLDOWN_MS,
    private val confidenceChangeThreshold: Int = CONFIDENCE_CHANGE_THRESHOLD,
    private val directionFlipDebounceMs: Long = DIRECTION_FLIP_DEBOUNCE_MS,
) {
    private var lastDirection: SignalDirection? = null
    private var lastPair: String? = null
    private var lastConfidence: Int? = null
    private var lastCandleSeq: String? = null
    private var lastPatternName: String? = null
    private var lastAnnouncedAtMillis: Long = Long.MIN_VALUE
    private var lastScheduledMinuteIndex: Long = Long.MIN_VALUE
    private var lastScheduledPeriodKey: String? = null

    /**
     * Evaluates a scheduled once-per-candle Auto Mode signal (fired at T-10s).
     * Guarantees at most one spoken announcement per candle period ([periodKey]) and per
     * wall-clock [minuteIndex], even if consecutive candles share the same CALL/PUT direction.
     */
    @Synchronized
    fun evaluateScheduledCandle(
        signal: SignalResult,
        minuteIndex: Long,
        nowMillis: Long = System.currentTimeMillis(),
        periodKey: String = "1m:$minuteIndex",
    ): String? {
        if (signal.source == AnalysisSource.UNAVAILABLE) {
            return null
        }
        if (lastScheduledPeriodKey == periodKey || lastScheduledMinuteIndex == minuteIndex) {
            return null
        }
        lastScheduledPeriodKey = periodKey
        lastScheduledMinuteIndex = minuteIndex

        if (signal.direction == SignalDirection.WAIT) {
            val previous = lastDirection
            return if (previous == SignalDirection.CALL || previous == SignalDirection.PUT) {
                record(signal, nowMillis)
                "WAIT"
            } else {
                null
            }
        }

        record(signal, nowMillis)
        return formatDirectionalSpeech(signal)
    }

    @Synchronized
    fun evaluate(signal: SignalResult, nowMillis: Long = System.currentTimeMillis()): String? {
        if (signal.source == AnalysisSource.UNAVAILABLE) {
            return null
        }

        if (signal.direction == SignalDirection.WAIT) {
            val previous = lastDirection
            return if (previous == SignalDirection.CALL || previous == SignalDirection.PUT) {
                record(signal, nowMillis)
                "WAIT"
            } else {
                // Stay silent on initial WAIT or repeated WAIT signals
                null
            }
        }

        val elapsedMs = if (lastAnnouncedAtMillis == Long.MIN_VALUE) {
            Long.MAX_VALUE
        } else {
            nowMillis - lastAnnouncedAtMillis
        }

        val isFirstActionable = lastDirection == null
        val directionChanged = lastDirection != signal.direction

        if (isFirstActionable) {
            record(signal, nowMillis)
            return formatDirectionalSpeech(signal)
        }

        if (directionChanged) {
            val isNoisyFlip = signal.shortReason?.contains("fighting", ignoreCase = true) == true ||
                signal.confidencePercent < MIN_CLEAR_SHIFT_CONFIDENCE
            if (elapsedMs < directionFlipDebounceMs && isNoisyFlip) {
                return null
            }
            record(signal, nowMillis)
            return formatDirectionalSpeech(signal)
        }

        // Same CALL/PUT direction: require >= 60s cooldown AND a clearly new setup
        if (elapsedMs < repeatCooldownMs) {
            return null
        }

        val pairChanged = signal.detectedPairLabel != lastPair
        val sequenceChanged = signal.detectedCandleSequence != null &&
            signal.detectedCandleSequence != lastCandleSeq
        val patternChanged = signal.matchedPatternName != lastPatternName
        val confidenceShifted = lastConfidence != null &&
            abs(signal.confidencePercent - lastConfidence!!) >= confidenceChangeThreshold

        return if (pairChanged || sequenceChanged || patternChanged || confidenceShifted) {
            record(signal, nowMillis)
            formatDirectionalSpeech(signal)
        } else {
            null
        }
    }

    @Synchronized
    fun reset() {
        lastDirection = null
        lastPair = null
        lastConfidence = null
        lastCandleSeq = null
        lastPatternName = null
        lastAnnouncedAtMillis = Long.MIN_VALUE
        lastScheduledMinuteIndex = Long.MIN_VALUE
        lastScheduledPeriodKey = null
    }

    private fun record(signal: SignalResult, nowMillis: Long) {
        lastDirection = signal.direction
        lastPair = signal.detectedPairLabel
        lastConfidence = signal.confidencePercent
        lastCandleSeq = signal.detectedCandleSequence
        lastPatternName = signal.matchedPatternName
        lastAnnouncedAtMillis = nowMillis
    }

    private fun formatDirectionalSpeech(signal: SignalResult): String {
        val word = when (signal.direction) {
            SignalDirection.CALL -> "UP"
            SignalDirection.PUT -> "DOWN"
            SignalDirection.WAIT -> "WAIT"
        }
        val base = if (signal.confidencePercent > 0) {
            "$word, ${signal.confidencePercent} percent"
        } else {
            word
        }
        val reason = signal.shortReason?.trim()?.takeIf { it.isNotEmpty() }
        return if (reason != null) "$base, $reason" else base
    }

    companion object {
        const val REPEAT_COOLDOWN_MS = 60_000L
        const val DIRECTION_FLIP_DEBOUNCE_MS = 10_000L
        const val MIN_CLEAR_SHIFT_CONFIDENCE = 56
        const val CONFIDENCE_CHANGE_THRESHOLD = 6
    }
}
