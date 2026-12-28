package com.example.domain

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

import com.example.data.SignalHistoryMath

object PairOcrDetector {
    const val UNKNOWN_PAIR_LABEL = "Unknown"

    private val PAIR_SLASH_REGEX = Regex(
        """\b([A-Za-z]{3})\s*[/|\-]\s*([A-Za-z]{3})(?:\s*\(?\s*([O0]TC)\s*\)?)?\b""",
        RegexOption.IGNORE_CASE,
    )

    private val PAIR_SPACE_REGEX = Regex(
        """\b([A-Za-z]{3})\s+([A-Za-z]{3})(?:\s*\(?\s*([O0]TC)\s*\)?)?\b""",
        RegexOption.IGNORE_CASE,
    )

    private val TRAILING_OTC_REGEX = Regex("""^\s*\(?\s*[O0]TC\s*\)?\b""", RegexOption.IGNORE_CASE)

    private val NON_PAIR_TOKENS = setOf(
        "UTC", "GMT", "MIN", "SEC", "MAX", "AVG", "EMA", "RSI", "BUY", "PUT",
        "THE", "AND", "FOR", "NOT", "YES", "ALL", "CALL", "HIGH", "LOW", "OPEN",
        "DEMO", "REAL", "LIVE", "TIME", "DATE", "USER", "PAGE", "MENU", "TOP",
        "NEW", "ONE", "TWO", "BAR", "RUN", "OFF", "SET",
    )

    private val KNOWN_CURRENCIES = setOf(
        "EUR", "USD", "GBP", "JPY", "AUD", "CAD", "CHF", "NZD",
        "BRL", "INR", "IDR", "MXN", "TRY", "ZAR", "SGD", "HKD",
        "CNH", "CNY", "SEK", "NOK", "KRW", "PLN", "AED", "EGP",
        "PHP", "VND", "THB", "ARS", "NGN", "BDT", "PKR", "COP",
        "CLP", "PEN", "ILS", "RUB", "KZT",
    )

    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    data class ScoredCandidate(
        val pairLabel: String,
        val isBottomLeft: Boolean,
        val isTop: Boolean,
        val score: Int,
    )

    data class PairDetectionResult(
        val pairLabel: String,
        val hasRoundNumberLevel: Boolean,
    )

    suspend fun detectPairLabel(fullFrame: Bitmap): String = detectPairAndAxis(fullFrame).pairLabel

    suspend fun detectPairAndAxis(fullFrame: Bitmap): PairDetectionResult {
        val width = fullFrame.width
        val height = fullFrame.height
        if (width < 40 || height < 40) return PairDetectionResult(UNKNOWN_PAIR_LABEL, false)

        return try {
            withTimeoutOrNull(2800L) {
                coroutineScope {
                    // Task 1: Whole Frame OCR
                    val wholeFrameJob = async {
                        val inputImage = InputImage.fromBitmap(fullFrame, 0)
                        recognizeTextSafe(inputImage)
                    }

                    // Task 2: Dedicated Bottom-Left Crop (upscaled 2x for crisp small font & flag handling)
                    val bottomLeftJob = async {
                        val cropX = 0
                        val cropY = (height * 0.44f).toInt().coerceIn(0, height - 1)
                        val cropW = (width * 0.68f).toInt().coerceIn(1, width)
                        val cropH = (height * 0.50f).toInt().coerceIn(1, height - cropY)

                        var blCrop: Bitmap? = null
                        var blScaled: Bitmap? = null
                        try {
                            blCrop = Bitmap.createBitmap(fullFrame, cropX, cropY, cropW, cropH)
                            blScaled = Bitmap.createScaledBitmap(blCrop, cropW * 2, cropH * 2, true)
                            val blInput = InputImage.fromBitmap(blScaled, 0)
                            recognizeTextSafe(blInput)
                        } catch (_: Exception) {
                            null
                        } finally {
                            if (blScaled != null && blScaled != blCrop && !blScaled.isRecycled) {
                                blScaled.recycle()
                            }
                            if (blCrop != null && !blCrop.isRecycled) {
                                blCrop.recycle()
                            }
                        }
                    }

                    val wholeTextResult = wholeFrameJob.await()
                    val blTextResult = bottomLeftJob.await()

                    val candidates = mutableListOf<ScoredCandidate>()

                    // Process Whole Frame Lines with geometric bounding box weighting
                    if (wholeTextResult != null) {
                        for (block in wholeTextResult.textBlocks) {
                            for (line in block.lines) {
                                val box = line.boundingBox
                                val isBottomLeft = box != null &&
                                    box.left < width * 0.65f &&
                                    box.bottom > height * 0.45f &&
                                    box.top < height * 0.96f
                                val isTop = box != null && box.top < height * 0.35f
                                extractCandidateList(line.text, isBottomLeft, isTop).forEach {
                                    candidates += it
                                }
                            }
                        }
                        // Also inspect full recognized text
                        extractCandidateList(wholeTextResult.text, isBottomLeft = false, isTop = false).forEach {
                            candidates += it
                        }
                    }

                    // Process Bottom-Left Crop Results (high priority)
                    if (blTextResult != null) {
                        for (block in blTextResult.textBlocks) {
                            for (line in block.lines) {
                                extractCandidateList(line.text, isBottomLeft = true, isTop = false).forEach {
                                    candidates += it
                                }
                            }
                        }
                        extractCandidateList(blTextResult.text, isBottomLeft = true, isTop = false).forEach {
                            candidates += it
                        }
                    }

                    val bestMatch = candidates.maxByOrNull { it.score }
                    val pair = bestMatch?.pairLabel ?: UNKNOWN_PAIR_LABEL

                    // Detect if axis/price text ends with 00 (e.g. 160.00, 1.0800, 155.000)
                    val roundRegex = Regex("""\b\d+[\.,]\d*00\b""")
                    val hasRound = wholeTextResult?.text?.let { roundRegex.containsMatchIn(it) } == true ||
                        blTextResult?.text?.let { roundRegex.containsMatchIn(it) } == true

                    PairDetectionResult(
                        pairLabel = pair,
                        hasRoundNumberLevel = hasRound,
                    )
                }
            } ?: PairDetectionResult(UNKNOWN_PAIR_LABEL, false)
        } catch (_: Exception) {
            PairDetectionResult(UNKNOWN_PAIR_LABEL, false)
        }
    }

    private suspend fun recognizeTextSafe(image: InputImage): Text? =
        suspendCancellableCoroutine { cont ->
            recognizer.process(image)
                .addOnSuccessListener { result ->
                    if (cont.isActive) cont.resume(result)
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume(null)
                }
        }

    fun extractCandidateList(rawText: String, isBottomLeft: Boolean, isTop: Boolean): List<ScoredCandidate> {
        if (rawText.isBlank()) return emptyList()
        val results = mutableListOf<ScoredCandidate>()

        val candidateLines = rawText.lines() + rawText
        for (chunk in candidateLines) {
            // Check slash/pipe/dash regex first
            PAIR_SLASH_REGEX.findAll(chunk).forEach { match ->
                val base = match.groupValues[1].uppercase()
                val quote = match.groupValues[2].uppercase()
                val isOtc = hasLocalOtcSuffix(chunk, match)
                if (isValidCurrencyCode(base) && isValidCurrencyCode(quote) &&
                    (base in KNOWN_CURRENCIES || quote in KNOWN_CURRENCIES || isOtc)
                ) {
                    val label = if (isOtc) "$base/$quote (OTC)" else "$base/$quote"
                    results += ScoredCandidate(
                        pairLabel = label,
                        isBottomLeft = isBottomLeft,
                        isTop = isTop,
                        score = calculateScore(label, isBottomLeft, isTop, isOtc, base, quote),
                    )
                }
            }

            // Check space-separated regex (e.g. "EUR JPY (OTC)")
            PAIR_SPACE_REGEX.findAll(chunk).forEach { match ->
                val base = match.groupValues[1].uppercase()
                val quote = match.groupValues[2].uppercase()
                val isOtc = hasLocalOtcSuffix(chunk, match)
                // Require known currency or OTC confirmation for space-separated pairs to avoid normal words
                if (isValidCurrencyCode(base) && isValidCurrencyCode(quote) &&
                    (isOtc || (base in KNOWN_CURRENCIES && quote in KNOWN_CURRENCIES))
                ) {
                    val label = if (isOtc) "$base/$quote (OTC)" else "$base/$quote"
                    results += ScoredCandidate(
                        pairLabel = label,
                        isBottomLeft = isBottomLeft,
                        isTop = isTop,
                        score = calculateScore(label, isBottomLeft, isTop, isOtc, base, quote),
                    )
                }
            }
        }
        return results
    }

    private fun hasLocalOtcSuffix(chunk: String, match: MatchResult): Boolean {
        if (match.groupValues[3].isNotBlank()) return true
        val afterStart = match.range.last + 1
        if (afterStart >= chunk.length) return false
        val lineEnd = chunk.indexOf('\n', afterStart).let { if (it == -1) chunk.length else it }
        val snippet = chunk.substring(afterStart, minOf(lineEnd, afterStart + 12))
        return TRAILING_OTC_REGEX.containsMatchIn(snippet)
    }

    private fun calculateScore(
        label: String,
        isBottomLeft: Boolean,
        isTop: Boolean,
        isOtc: Boolean,
        base: String,
        quote: String,
    ): Int {
        var s = 0
        if (isBottomLeft) s += 100
        else if (isTop) s += 50
        else s += 20

        if (base in KNOWN_CURRENCIES && quote in KNOWN_CURRENCIES) s += 30
        if (isOtc) s += 15
        if (label.contains("/")) s += 10
        return s
    }

    private fun isValidCurrencyCode(token: String): Boolean {
        if (token.length != 3) return false
        if (token in NON_PAIR_TOKENS) return false
        return token.all { it in 'A'..'Z' }
    }

    /**
     * Direct string extractor for unit testing and simple string matching.
     */
    fun extractPairFromOcrText(rawText: String): String? {
        val candidates = extractCandidateList(rawText, isBottomLeft = false, isTop = false)
        return candidates.maxByOrNull { it.score }?.pairLabel
    }
}

/**
 * Hysteresis stabilizer preventing rapid OCR flicker between a base pair and its OTC variant
 * (e.g. "USD/BRL (OTC)" <-> "USD/BRL") within a short window unless confirmed repeatedly.
 */
class PairOcrStabilizer(
    private val hysteresisWindowMs: Long = DEFAULT_HYSTERESIS_WINDOW_MS,
    private val confirmCount: Int = DEFAULT_CONFIRM_COUNT,
) {
    private var confirmedLabel: String? = null
    private var confirmedBase: String? = null
    private var confirmedAtMillis: Long = 0L
    private var pendingLabel: String? = null
    private var pendingCount: Int = 0

    @Synchronized
    fun stabilize(rawPairLabel: String, nowMillis: Long): String {
        val normalized = SignalHistoryMath.normalizePair(rawPairLabel)
        val base = SignalHistoryMath.basePairKey(normalized)
        if (base == SignalHistoryMath.UNKNOWN_PAIR) {
            return PairOcrDetector.UNKNOWN_PAIR_LABEL
        }

        val currentLabel = confirmedLabel
        val currentBase = confirmedBase
        val withinWindow = currentLabel != null && (nowMillis - confirmedAtMillis) in 0..hysteresisWindowMs

        if (currentLabel == null || currentBase == null || currentBase != base || !withinWindow) {
            confirmedLabel = normalized
            confirmedBase = base
            confirmedAtMillis = nowMillis
            pendingLabel = null
            pendingCount = 0
            return normalized
        }

        // Same base pair within hysteresis window
        if (normalized.equals(currentLabel, ignoreCase = true)) {
            confirmedAtMillis = nowMillis
            pendingLabel = null
            pendingCount = 0
            return currentLabel
        }

        // Different OTC suffix for the same base pair: require confirmation reads before switching
        if (pendingLabel != null && pendingLabel.equals(normalized, ignoreCase = true)) {
            pendingCount++
        } else {
            pendingLabel = normalized
            pendingCount = 1
        }

        if (pendingCount >= confirmCount) {
            confirmedLabel = normalized
            confirmedBase = base
            confirmedAtMillis = nowMillis
            pendingLabel = null
            pendingCount = 0
            return normalized
        }
        return currentLabel
    }

    @Synchronized
    fun reset() {
        confirmedLabel = null
        confirmedBase = null
        confirmedAtMillis = 0L
        pendingLabel = null
        pendingCount = 0
    }

    companion object {
        const val DEFAULT_HYSTERESIS_WINDOW_MS = 90_000L
        const val DEFAULT_CONFIRM_COUNT = 2
    }
}
