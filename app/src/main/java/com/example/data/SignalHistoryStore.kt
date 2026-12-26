package com.example.data

import android.content.Context
import androidx.core.content.edit
import com.example.model.AnalysisSource
import com.example.model.SignalDirection
import com.example.model.SignalResult
import java.util.UUID
import kotlin.math.roundToInt

enum class SignalOutcomeMark {
    UNMARKED,
    WIN,
    LOSS,
}

data class SignalHistoryEntry(
    val id: String,
    val timestampMillis: Long,
    val pairLabel: String,
    val timeframeLabel: String,
    val direction: SignalDirection,
    val confidencePercent: Int?,
    val checkReasonsBn: List<String>,
    val outcome: SignalOutcomeMark = SignalOutcomeMark.UNMARKED,
)

data class PairWinRateStat(
    val pairLabel: String,
    val wins: Int,
    val losses: Int,
    val winPercent: Int,
)

object SignalHistoryMath {
    const val UNKNOWN_PAIR = "Unknown"

    fun normalizePair(rawPair: String?): String {
        val cleaned = rawPair?.trim().orEmpty()
        if (cleaned.isEmpty() || cleaned.equals("unknown", ignoreCase = true) || cleaned == "--") {
            return UNKNOWN_PAIR
        }
        return cleaned
    }

    /**
     * Computes win rate grouped by pair.
     * ONLY CALL/PUT signals marked WIN or LOSS are counted.
     * WAIT signals and UNMARKED signals are saved in history but excluded from win-rate math.
     */
    fun computePairWinRates(entries: List<SignalHistoryEntry>): List<PairWinRateStat> {
        data class MutableCounts(var wins: Int = 0, var losses: Int = 0)

        val buckets = linkedMapOf<String, MutableCounts>()
        for (entry in entries) {
            if (entry.direction == SignalDirection.WAIT) continue
            if (entry.outcome == SignalOutcomeMark.UNMARKED) continue
            val key = normalizePair(entry.pairLabel)
            val counts = buckets.getOrPut(key) { MutableCounts() }
            when (entry.outcome) {
                SignalOutcomeMark.WIN -> counts.wins++
                SignalOutcomeMark.LOSS -> counts.losses++
                SignalOutcomeMark.UNMARKED -> Unit
            }
        }

        return buckets.entries
            .map { (pair, counts) ->
                val total = counts.wins + counts.losses
                val pct = if (total > 0) ((counts.wins * 100.0) / total).roundToInt() else 0
                PairWinRateStat(
                    pairLabel = pair,
                    wins = counts.wins,
                    losses = counts.losses,
                    winPercent = pct,
                )
            }
            .sortedWith(
                compareByDescending<PairWinRateStat> { it.wins + it.losses }
                    .thenBy { it.pairLabel },
            )
    }

    fun applyOutcome(
        entries: List<SignalHistoryEntry>,
        entryId: String,
        newOutcome: SignalOutcomeMark,
    ): List<SignalHistoryEntry> {
        return entries.map { entry ->
            if (entry.id == entryId && entry.direction != SignalDirection.WAIT) {
                entry.copy(outcome = newOutcome)
            } else {
                entry
            }
        }
    }

    fun createEntry(
        signal: SignalResult,
        timeframeLabel: String,
        id: String = UUID.randomUUID().toString(),
    ): SignalHistoryEntry {
        val showConfidence = signal.source != AnalysisSource.UNAVAILABLE && signal.confidencePercent > 0
        return SignalHistoryEntry(
            id = id,
            timestampMillis = signal.signalTimeMillis,
            pairLabel = normalizePair(signal.detectedPairLabel),
            timeframeLabel = timeframeLabel.trim().ifEmpty { signal.expiryLabel },
            direction = signal.direction,
            confidencePercent = if (showConfidence) signal.confidencePercent else null,
            checkReasonsBn = signal.checkReasonsBn.ifEmpty {
                signal.failedReasons.take(2)
            },
            outcome = SignalOutcomeMark.UNMARKED,
        )
    }
}

/**
 * Pure Kotlin JSON serializer/deserializer for [SignalHistoryEntry] lists so JVM unit tests
 * work cleanly without org.json or Android framework mocks.
 */
object SignalHistoryCodec {
    fun encode(entries: List<SignalHistoryEntry>): String {
        val sb = StringBuilder()
        sb.append('[')
        entries.forEachIndexed { idx, entry ->
            if (idx > 0) sb.append(',')
            sb.append('{')
            sb.append("\"id\":\"").append(escapeJson(entry.id)).append("\",")
            sb.append("\"ts\":").append(entry.timestampMillis).append(',')
            sb.append("\"pair\":\"").append(escapeJson(entry.pairLabel)).append("\",")
            sb.append("\"tf\":\"").append(escapeJson(entry.timeframeLabel)).append("\",")
            sb.append("\"dir\":\"").append(entry.direction.name).append("\",")
            sb.append("\"conf\":").append(entry.confidencePercent?.toString() ?: "null").append(',')
            sb.append("\"outcome\":\"").append(entry.outcome.name).append("\",")
            sb.append("\"checks\":[")
            entry.checkReasonsBn.forEachIndexed { cIdx, check ->
                if (cIdx > 0) sb.append(',')
                sb.append('"').append(escapeJson(check)).append('"')
            }
            sb.append("]}")
        }
        sb.append(']')
        return sb.toString()
    }

    fun decode(raw: String?): List<SignalHistoryEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        val trimmed = raw.trim()
        if (!trimmed.startsWith('[') || !trimmed.endsWith(']')) return emptyList()

        val result = mutableListOf<SignalHistoryEntry>()
        var idx = 1
        while (idx < trimmed.length - 1) {
            while (idx < trimmed.length - 1 && (trimmed[idx].isWhitespace() || trimmed[idx] == ',')) idx++
            if (idx >= trimmed.length - 1 || trimmed[idx] != '{') break

            val objEnd = findMatchingBrace(trimmed, idx) ?: break
            val objStr = trimmed.substring(idx, objEnd + 1)
            parseEntry(objStr)?.let { result.add(it) }
            idx = objEnd + 1
        }
        return result
    }

    private fun parseEntry(obj: String): SignalHistoryEntry? {
        if (obj.length < 2 || obj.first() != '{' || obj.last() != '}') return null
        val content = obj.substring(1, obj.length - 1)
        var idx = 0

        var id: String? = null
        var ts: Long? = null
        var pair = SignalHistoryMath.UNKNOWN_PAIR
        var tf = "1m"
        var dir: SignalDirection? = null
        var conf: Int? = null
        var outcome = SignalOutcomeMark.UNMARKED
        var checks = emptyList<String>()

        while (idx < content.length) {
            while (idx < content.length && (content[idx].isWhitespace() || content[idx] == ',')) idx++
            if (idx >= content.length) break
            val keyRes = readString(content, idx) ?: return null
            val key = keyRes.first
            idx = keyRes.second
            while (idx < content.length && content[idx].isWhitespace()) idx++
            if (idx >= content.length || content[idx] != ':') return null
            idx++
            while (idx < content.length && content[idx].isWhitespace()) idx++
            if (idx >= content.length) return null

            when (key) {
                "checks" -> {
                    if (content[idx] != '[') return null
                    val arrRes = readStringArray(content, idx) ?: return null
                    checks = arrRes.first
                    idx = arrRes.second
                }
                else -> {
                    val value: String
                    if (content[idx] == '"') {
                        val sRes = readString(content, idx) ?: return null
                        value = sRes.first
                        idx = sRes.second
                    } else {
                        val start = idx
                        while (idx < content.length && content[idx] != ',' && content[idx] != '}') idx++
                        value = content.substring(start, idx).trim()
                    }
                    when (key) {
                        "id" -> id = value
                        "ts" -> ts = value.toLongOrNull()
                        "pair" -> pair = SignalHistoryMath.normalizePair(value)
                        "tf" -> tf = value.ifBlank { "1m" }
                        "dir" -> dir = runCatching { SignalDirection.valueOf(value) }.getOrNull()
                        "conf" -> conf = if (value == "null") null else value.toIntOrNull()
                        "outcome" -> outcome = runCatching { SignalOutcomeMark.valueOf(value) }
                            .getOrDefault(SignalOutcomeMark.UNMARKED)
                    }
                }
            }
        }

        val finalId = id?.takeIf { it.isNotBlank() } ?: return null
        val finalTs = ts ?: return null
        val finalDir = dir ?: return null
        return SignalHistoryEntry(
            id = finalId,
            timestampMillis = finalTs,
            pairLabel = pair,
            timeframeLabel = tf,
            direction = finalDir,
            confidencePercent = conf,
            checkReasonsBn = checks,
            outcome = if (finalDir == SignalDirection.WAIT) SignalOutcomeMark.UNMARKED else outcome,
        )
    }

    private fun readStringArray(input: String, startIndex: Int): Pair<List<String>, Int>? {
        if (input[startIndex] != '[') return null
        val items = mutableListOf<String>()
        var idx = startIndex + 1
        while (idx < input.length) {
            while (idx < input.length && (input[idx].isWhitespace() || input[idx] == ',')) idx++
            if (idx >= input.length) return null
            if (input[idx] == ']') return items to (idx + 1)
            val sRes = readString(input, idx) ?: return null
            items.add(sRes.first)
            idx = sRes.second
        }
        return null
    }

    private fun readString(input: String, startIndex: Int): Pair<String, Int>? {
        if (startIndex >= input.length || input[startIndex] != '"') return null
        val sb = StringBuilder()
        var idx = startIndex + 1
        var escaped = false
        while (idx < input.length) {
            val ch = input[idx]
            if (escaped) {
                sb.append(
                    when (ch) {
                        '"' -> '"'
                        '\\' -> '\\'
                        'n' -> '\n'
                        'r' -> '\r'
                        't' -> '\t'
                        else -> ch
                    },
                )
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else if (ch == '"') {
                return sb.toString() to (idx + 1)
            } else {
                sb.append(ch)
            }
            idx++
        }
        return null
    }

    private fun findMatchingBrace(input: String, startIndex: Int): Int? {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in startIndex until input.length) {
            val ch = input[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return i
                    }
                }
            }
        }
        return null
    }

    private fun escapeJson(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }
}

/**
 * Private on-device SharedPreferences store for signal history.
 * Zero cloud or account sync; persists across app restarts.
 */
object SignalHistoryStore {
    private const val PREFS_NAME = "qx_signal_history_prefs"
    private const val KEY_HISTORY_JSON = "history_entries_json"
    private const val MAX_ENTRIES = 200

    fun load(context: Context): List<SignalHistoryEntry> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return SignalHistoryCodec.decode(prefs.getString(KEY_HISTORY_JSON, null))
    }

    fun append(
        context: Context,
        signal: SignalResult,
        timeframeLabel: String,
    ): List<SignalHistoryEntry> {
        val current = load(context)
        val entry = SignalHistoryMath.createEntry(signal = signal, timeframeLabel = timeframeLabel)
        val updated = (listOf(entry) + current).take(MAX_ENTRIES)
        save(context, updated)
        return updated
    }

    fun updateOutcome(
        context: Context,
        entryId: String,
        newOutcome: SignalOutcomeMark,
    ): List<SignalHistoryEntry> {
        val current = load(context)
        val updated = SignalHistoryMath.applyOutcome(current, entryId, newOutcome)
        save(context, updated)
        return updated
    }

    private fun save(context: Context, entries: List<SignalHistoryEntry>) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit {
            putString(KEY_HISTORY_JSON, SignalHistoryCodec.encode(entries))
        }
    }
}
