package com.example.domain

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.suspendCancellableCoroutine

/** A price exactly as read from the chart, keeping the decimals that were shown. */
data class DetectedPrice(val value: Double, val label: String)

/** One OCR price candidate with where it was found on the screenshot. */
data class PriceCandidate(
    val value: Double,
    val label: String,
    val centerX: Float,
    val centerY: Float,
    /** Fraction of strongly coloured pixels around the text (the blue price label). */
    val colorScore: Float = 0f,
)

/**
 * Pure price-text parsing and current-price selection, kept separate from OCR
 * so it can be unit tested. A price is only returned when it was actually read;
 * anything doubtful yields null so the UI can honestly show "PRICE: --".
 */
object PriceTextParser {

    // Generic decimal price: 18395.29 (USD/IDR), 184.123 (EUR/JPY), 1.08452 (EUR/USD).
    // Also accepts grouped thousands such as 18,395.29 or 18 395.29.
    private val priceRegex =
        Regex("""(?<![\d.,])(\d{1,3}(?:[ ,]\d{3})+|\d{1,7})([.,])(\d{2,5})(?!\d)""")

    fun parseCandidates(rawText: String): List<DetectedPrice> {
        val text = normalizeOcrDigits(rawText.trim())
        if (text.isEmpty()) return emptyList()
        // Reject payouts, amounts, times and labelled text; a price label is a bare number.
        if (text.any { it == '%' || it == '$' || it == ':' || it.isLetter() }) return emptyList()
        return priceRegex.findAll(text).mapNotNull { match ->
            val integerRaw = match.groupValues[1]
            val separator = match.groupValues[2]
            val fraction = match.groupValues[3]
            // "18,395" is a thousands group with no decimals, not the price 18.395.
            if (separator == "," && fraction.length == 3) return@mapNotNull null
            val integerPart = integerRaw.replace(" ", "").replace(",", "")
            if (integerPart.isEmpty() || integerPart.length > 7) return@mapNotNull null
            val label = integerPart + "." + fraction
            val value = label.toDoubleOrNull() ?: return@mapNotNull null
            if (value <= 0.0) null else DetectedPrice(value = value, label = label)
        }.toList()
    }

    fun parsePriceToken(rawText: String): DetectedPrice? =
        parseCandidates(rawText).singleOrNull()

    /** Common OCR digit confusions, only when touching a digit or decimal point. */
    private fun normalizeOcrDigits(text: String): String {
        val zeroFixed = Regex("""(?<=[\d.])[Oo]|[Oo](?=[\d.])""").replace(text, "0")
        return Regex("""(?<=[\d.])[lI|]|[lI|](?=[\d.])""").replace(zeroFixed, "1")
    }

    /**
     * Picks the current-price label out of the right-side candidates, which also
     * include the regular price-axis labels. Preference order:
     * 1. a candidate sitting on a strongly coloured background (the blue label);
     * 2. a single candidate;
     * 3. a candidate that breaks the evenly spaced axis-label sequence at the
     *    height its value belongs to.
     * Otherwise null: an axis label must never be passed off as the current price.
     */
    fun chooseCurrentPrice(candidates: List<PriceCandidate>): DetectedPrice? {
        if (candidates.isEmpty()) return null

        val deduped = mutableListOf<PriceCandidate>()
        for (candidate in candidates.sortedByDescending { it.colorScore }) {
            val duplicate = deduped.any {
                it.label == candidate.label && abs(it.centerY - candidate.centerY) < 14f
            }
            if (!duplicate) deduped.add(candidate)
        }

        // Drop wild outliers (trade amount, balance) when the axis gives a scale.
        val plausible = if (deduped.size >= 4) {
            val medianValue = median(deduped.map { it.value })
            val filtered = deduped.filter { it.value >= medianValue / 3.0 && it.value <= medianValue * 3.0 }
            if (filtered.isEmpty()) deduped else filtered
        } else {
            deduped
        }

        val coloured = plausible.filter { it.colorScore >= 0.20f }
        if (coloured.isNotEmpty()) {
            val best = coloured.maxWithOrNull(compareBy({ it.colorScore }, { it.centerX }))
            if (best != null) return DetectedPrice(best.value, best.label)
        }

        if (plausible.size == 1) {
            val only = plausible.first()
            return DetectedPrice(only.value, only.label)
        }

        if (plausible.size < 4) return null
        val sorted = plausible.sortedBy { it.centerY }
        val gaps = sorted.zipWithNext { a, b -> b.centerY - a.centerY }.filter { it > 4f }
        if (gaps.isEmpty()) return null
        val typicalGap = median(gaps.map { it.toDouble() }).toFloat()
        if (typicalGap <= 0f) return null

        var best: PriceCandidate? = null
        var bestError = Float.MAX_VALUE
        for (index in 1 until sorted.lastIndex) {
            val previous = sorted[index - 1]
            val candidate = sorted[index]
            val next = sorted[index + 1]
            val previousGap = candidate.centerY - previous.centerY
            val nextGap = next.centerY - candidate.centerY
            val betweenValues =
                (previous.value > candidate.value && candidate.value > next.value) ||
                    (previous.value < candidate.value && candidate.value < next.value)
            if (!betweenValues) continue
            if (previousGap >= typicalGap * 0.82f || nextGap >= typicalGap * 0.82f) continue
            val error = abs(previousGap + nextGap - typicalGap)
            if (error < typicalGap * 0.38f && error < bestError) {
                best = candidate
                bestError = error
            }
        }
        return best?.let { DetectedPrice(it.value, it.label) }
    }

    private fun median(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2.0
    }
}

/**
 * OCRs the right side of a chart screenshot, where the current-price label and
 * the price axis live, and returns the current price if it can be read reliably.
 */
object PriceOcrDetector {
    private const val TAG = "PriceOcrDetector"

    suspend fun detect(bitmap: Bitmap): DetectedPrice? {
        if (bitmap.width < 240 || bitmap.height < 240) return null
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        var rawCrop: Bitmap? = null
        var scaledCrop: Bitmap? = null
        var contrastCrop: Bitmap? = null
        try {
            val left = (bitmap.width * 0.60f).roundToInt().coerceIn(0, bitmap.width - 1)
            val top = (bitmap.height * 0.07f).roundToInt().coerceIn(0, bitmap.height - 1)
            val right = bitmap.width
            val bottom = (bitmap.height * 0.84f).roundToInt().coerceIn(top + 1, bitmap.height)
            val cropWidth = right - left
            val cropHeight = bottom - top
            if (cropWidth < 60 || cropHeight < 60) return null

            rawCrop = Bitmap.createBitmap(bitmap, left, top, cropWidth, cropHeight)
            val scale = (1400f / cropWidth).coerceIn(1f, 3.5f)
            scaledCrop = if (scale > 1.01f) {
                Bitmap.createScaledBitmap(
                    rawCrop,
                    (cropWidth * scale).roundToInt(),
                    (cropHeight * scale).roundToInt(),
                    true,
                )
            } else {
                rawCrop
            }
            contrastCrop = makeContrastCopy(scaledCrop)

            val candidates = mutableListOf<PriceCandidate>()
            for (variant in listOf(scaledCrop, contrastCrop)) {
                val text = recognize(recognizer, variant) ?: continue
                for (block in text.textBlocks) {
                    for (line in block.lines) {
                        val parsed = PriceTextParser.parseCandidates(line.text)
                        if (parsed.isEmpty()) continue
                        val box = line.boundingBox ?: continue
                        val mapped = Rect(
                            left + (box.left / scale).roundToInt(),
                            top + (box.top / scale).roundToInt(),
                            left + (box.right / scale).roundToInt(),
                            top + (box.bottom / scale).roundToInt(),
                        )
                        val colorScore = sampleColorScore(bitmap, mapped)
                        for (price in parsed) {
                            candidates.add(
                                PriceCandidate(
                                    value = price.value,
                                    label = price.label,
                                    centerX = mapped.centerX().toFloat(),
                                    centerY = mapped.centerY().toFloat(),
                                    colorScore = colorScore,
                                )
                            )
                        }
                    }
                }
            }

            val chosen = PriceTextParser.chooseCurrentPrice(candidates)
            Log.d(
                TAG,
                "Price candidates: " + candidates.joinToString {
                    it.label + "@" + it.centerY.roundToInt() + "/" + it.colorScore
                } + " chosen=" + chosen?.label
            )
            return chosen
        } catch (e: Exception) {
            Log.w(TAG, "Price OCR failed", e)
            return null
        } finally {
            listOf(rawCrop, scaledCrop, contrastCrop).forEach { crop ->
                if (crop != null && crop !== bitmap && !crop.isRecycled) crop.recycle()
            }
            recognizer.close()
        }
    }

    /** Fraction of strongly coloured pixels in and around the text box. */
    private fun sampleColorScore(bitmap: Bitmap, rect: Rect): Float {
        val expandX = max(6, (rect.width() * 0.18f).roundToInt())
        val expandY = max(4, (rect.height() * 0.45f).roundToInt())
        val sample = Rect(
            max(0, rect.left - expandX),
            max(0, rect.top - expandY),
            min(bitmap.width, rect.right + expandX),
            min(bitmap.height, rect.bottom + expandY),
        )
        if (sample.width() <= 0 || sample.height() <= 0) return 0f
        val stepX = max(1, sample.width() / 40)
        val stepY = max(1, sample.height() / 24)
        var total = 0
        var coloured = 0
        var y = sample.top
        while (y < sample.bottom) {
            var x = sample.left
            while (x < sample.right) {
                val pixel = bitmap.getPixel(x, y)
                val red = Color.red(pixel)
                val green = Color.green(pixel)
                val blue = Color.blue(pixel)
                val high = max(red, max(green, blue))
                val low = min(red, min(green, blue))
                if (high > 85 && high - low > 55) coloured++
                total++
                x += stepX
            }
            y += stepY
        }
        return if (total == 0) 0f else coloured.toFloat() / total.toFloat()
    }

    private fun makeContrastCopy(source: Bitmap): Bitmap {
        val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint().apply {
            colorFilter = ColorMatrixColorFilter(
                ColorMatrix(
                    floatArrayOf(
                        0.478f, 0.939f, 0.182f, 0f, -76.5f,
                        0.478f, 0.939f, 0.182f, 0f, -76.5f,
                        0.478f, 0.939f, 0.182f, 0f, -76.5f,
                        0f, 0f, 0f, 1f, 0f,
                    )
                )
            )
        }
        canvas.drawBitmap(source, 0f, 0f, paint)
        return output
    }

    private suspend fun recognize(recognizer: TextRecognizer, bitmap: Bitmap): Text? =
        suspendCancellableCoroutine { continuation ->
            recognizer.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { result ->
                    if (continuation.isActive) continuation.resume(result)
                }
                .addOnFailureListener {
                    if (continuation.isActive) continuation.resume(null)
                }
        }
}
