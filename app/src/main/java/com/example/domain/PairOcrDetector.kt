package com.example.domain

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

object PairOcrDetector {
    const val UNKNOWN_PAIR_LABEL = "Unknown (screen থেকে পড়া যায়নি)"

    private val PAIR_REGEX = Regex(
        """\b([A-Z]{3})\s*/\s*([A-Z]{3})(?:\s*\(?\s*(OTC)\s*\)?)?\b""",
        RegexOption.IGNORE_CASE,
    )

    private val NON_PAIR_TOKENS = setOf(
        "UTC", "GMT", "MIN", "SEC", "MAX", "AVG", "EMA", "RSI", "BUY", "PUT",
    )

    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    /**
     * Crops the top ~25% of the captured chart screenshot, upscales 2x for crisp small-font OCR,
     * and runs ML Kit's bundled Latin TextRecognizer offline.
     * Returns matched pair (e.g. "EUR/JPY", "USD/BRL (OTC)") or UNKNOWN_PAIR_LABEL.
     */
    suspend fun detectPairLabel(fullFrame: Bitmap): String {
        val topHeight = (fullFrame.height * 0.26f).toInt().coerceIn(1, fullFrame.height)
        val width = fullFrame.width.coerceAtLeast(1)

        var topCrop: Bitmap? = null
        var upscaled: Bitmap? = null
        return try {
            topCrop = Bitmap.createBitmap(fullFrame, 0, 0, width, topHeight)
            upscaled = Bitmap.createScaledBitmap(topCrop, width * 2, topHeight * 2, true)
            val inputImage = InputImage.fromBitmap(upscaled, 0)

            val recognizedText = withTimeoutOrNull(2500L) {
                suspendCancellableCoroutine<String?> { cont ->
                    recognizer.process(inputImage)
                        .addOnSuccessListener { result ->
                            if (cont.isActive) cont.resume(result.text)
                        }
                        .addOnFailureListener {
                            if (cont.isActive) cont.resume(null)
                        }
                }
            }

            extractPairFromOcrText(recognizedText.orEmpty()) ?: UNKNOWN_PAIR_LABEL
        } catch (_: Exception) {
            UNKNOWN_PAIR_LABEL
        } finally {
            if (upscaled != null && upscaled != topCrop && !upscaled.isRecycled) {
                upscaled.recycle()
            }
            if (topCrop != null && !topCrop.isRecycled) {
                topCrop.recycle()
            }
        }
    }

    fun extractPairFromOcrText(rawText: String): String? {
        if (rawText.isBlank()) return null

        // Check line by line first, then full text
        val candidates = rawText.lines() + rawText
        for (chunk in candidates) {
            val matches = PAIR_REGEX.findAll(chunk)
            for (match in matches) {
                val base = match.groupValues[1].uppercase()
                val quote = match.groupValues[2].uppercase()
                if (base in NON_PAIR_TOKENS || quote in NON_PAIR_TOKENS) continue
                val otcGroup = match.groupValues[3]
                return if (otcGroup.isNotBlank()) {
                    "$base/$quote (OTC)"
                } else {
                    "$base/$quote"
                }
            }
        }
        return null
    }
}
