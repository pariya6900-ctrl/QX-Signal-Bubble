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
    DRAW,
}

enum class SignalHistoryOrigin {
    QX_LOCAL,
    TRADING_VIEW,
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
    val origin: SignalHistoryOrigin = SignalHistoryOrigin.QX_LOCAL,
    val entryTimeMillis: Long? = null,
    val endTimeMillis: Long? = null,
    val entryPrice: Double? = null,
    val closePrice: Double? = null,
    val resultPending: Boolean = false,
    val pairSymbol: String? = null,
)

data class HistoryUpsertResult(
    val entry: SignalHistoryEntry,
    val entries: List<SignalHistoryEntry>,
)

data class PairWinRateStat(
    val pairLabel: String,
    val wins: Int,
    val losses: Int,
    val winPercent: Int,
)

object SignalHistoryMath {
    const val UNKNOWN_PAIR = "Unknown"

    private val OTC_SUFFIX_REGEX = Regex("""\s*\(?\s*OTC\s*\)?\s*$""", RegexOption.IGNORE_CASE)
    private val SLASH_SPACES_REGEX = Regex("""\s*/\s*""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    fun normalizePair(rawPair: String?): String {
        val cleaned = rawPair?.trim().orEmpty()
        if (cleaned.isEmpty() || cleaned.equals("unknown", ignoreCase = true) ||
            cleaned.startsWith("unknown ", ignoreCase = true) || cleaned == "--"
        ) {
            return UNKNOWN_PAIR
        }
        return cleaned
    }

    /**
     * Strips any trailing OTC suffix and normalizes spacing/casing for dedupe & stabilization keys.
     * Example: "USD/BRL (OTC)", "usd / brl", "USD/BRL" -> "USD/BRL".
     */
    fun basePairKey(rawPair: String?): String {
        val normalized = normalizePair(rawPair)
        if (normalized == UNKNOWN_PAIR) return UNKNOWN_PAIR
        val withoutOtc = normalized
            .replace(OTC_SUFFIX_REGEX, "")
            .replace(SLASH_SPACES_REGEX, "/")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
            .uppercase()
        return if (withoutOtc.isEmpty() || withoutOtc == "UNKNOWN") UNKNOWN_PAIR else withoutOtc
    }

    fun isUnknownPair(rawPair: String?): Boolean = basePairKey(rawPair) == UNKNOWN_PAIR

    fun timeframePeriodMs(timeframeLabel: String?): Long {
        val cleaned = timeframeLabel?.trim()?.lowercase().orEmpty()
        return when {
            cleaned.startsWith("5") -> 5L * 60_000L
            cleaned.startsWith("2") -> 2L * 60_000L
            else -> 60_000L
        }
    }

    fun normalizeTimeframeLabel(timeframeLabel: String?): String {
        val cleaned = timeframeLabel?.trim()?.lowercase().orEmpty()
        return when {
            cleaned.startsWith("5") -> "5m"
            cleaned.startsWith("2") -> "2m"
            cleaned.startsWith("1") -> "1m"
            cleaned.isNotEmpty() -> cleaned
            else -> "1m"
        }
    }

    fun candleBucketEndMillis(timestampMillis: Long, timeframeLabel: String?): Long {
        val periodMs = timeframePeriodMs(timeframeLabel)
        return (Math.floorDiv(timestampMillis, periodMs) + 1L) * periodMs
    }

    fun dedupeKey(entry: SignalHistoryEntry): String {
        val pairKey = basePairKey(entry.pairLabel)
        val tfKey = normalizeTimeframeLabel(entry.timeframeLabel)
        val bucketAnchor = if (entry.origin == SignalHistoryOrigin.TRADING_VIEW) {
            entry.entryTimeMillis ?: entry.timestampMillis
        } else {
            entry.timestampMillis
        }
        val bucketEnd = candleBucketEndMillis(bucketAnchor, tfKey)
        val prefix = if (entry.origin == SignalHistoryOrigin.TRADING_VIEW) "TV|" else ""
        return "$prefix$pairKey|$tfKey|$bucketEnd|${entry.direction.name}"
    }

    fun mergeEntry(existing: SignalHistoryEntry, incoming: SignalHistoryEntry): SignalHistoryEntry {
        val newer = if (incoming.timestampMillis >= existing.timestampMillis) incoming else existing
        val older = if (incoming.timestampMillis >= existing.timestampMillis) existing else incoming
        val preservedOutcome = when {
            existing.direction == SignalDirection.WAIT -> SignalOutcomeMark.UNMARKED
            existing.outcome != SignalOutcomeMark.UNMARKED -> existing.outcome
            incoming.outcome != SignalOutcomeMark.UNMARKED -> incoming.outcome
            else -> SignalOutcomeMark.UNMARKED
        }
        val preferredPair = when {
            newer.pairLabel.contains("OTC", ignoreCase = true) -> newer.pairLabel
            older.pairLabel.contains("OTC", ignoreCase = true) &&
                basePairKey(older.pairLabel) == basePairKey(newer.pairLabel) -> older.pairLabel
            else -> newer.pairLabel
        }
        val settled = preservedOutcome != SignalOutcomeMark.UNMARKED
        val mergedPending = when {
            existing.direction == SignalDirection.WAIT -> false
            settled -> false
            else -> incoming.resultPending || existing.resultPending
        }
        return newer.copy(
            id = existing.id,
            pairLabel = preferredPair,
            outcome = preservedOutcome,
            checkReasonsBn = newer.checkReasonsBn.ifEmpty { older.checkReasonsBn },
            confidencePercent = newer.confidencePercent ?: older.confidencePercent,
            origin = existing.origin,
            entryTimeMillis = existing.entryTimeMillis ?: incoming.entryTimeMillis,
            endTimeMillis = existing.endTimeMillis ?: incoming.endTimeMillis,
            entryPrice = existing.entryPrice ?: incoming.entryPrice,
            closePrice = existing.closePrice ?: incoming.closePrice,
            resultPending = mergedPending,
            pairSymbol = existing.pairSymbol ?: incoming.pairSymbol,
        )
    }

    /**
     * Collapses duplicate entries sharing the same normalized base-pair + timeframe + candle boundary + signal,
     * preserving any WIN/LOSS mark. Optionally drops Unknown-pair entries.
     */
    fun deduplicate(
        entries: List<SignalHistoryEntry>,
        dropUnknown: Boolean = false,
    ): List<SignalHistoryEntry> {
        val byKey = linkedMapOf<String, SignalHistoryEntry>()
        for (entry in entries) {
            if (dropUnknown && isUnknownPair(entry.pairLabel)) continue
            val key = dedupeKey(entry)
            val existing = byKey[key]
            byKey[key] = if (existing == null) entry else mergeEntry(existing, entry)
        }
        return byKey.values.sortedByDescending { it.timestampMillis }
    }

    /**
     * Inserts or replaces the matching candle's entry (at most 1 entry per normalized pair + timeframe +
     * candle boundary + direction), preserving any WIN/LOSS mark. Never saves Unknown-pair entries.
     */
    fun upsert(
        current: List<SignalHistoryEntry>,
        incoming: SignalHistoryEntry,
        maxEntries: Int = 200,
    ): List<SignalHistoryEntry> {
        val cleaned = deduplicate(current, dropUnknown = true)
        if (isUnknownPair(incoming.pairLabel)) return cleaned
        val incomingKey = dedupeKey(incoming)
        val byKey = linkedMapOf<String, SignalHistoryEntry>()
        for (item in cleaned) {
            byKey[dedupeKey(item)] = item
        }
        val existing = byKey[incomingKey]
        byKey[incomingKey] = if (existing == null) incoming else mergeEntry(existing, incoming)
        return byKey.values
            .sortedByDescending { it.timestampMillis }
            .take(maxEntries)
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
            if (entry.outcome == SignalOutcomeMark.UNMARKED || entry.outcome == SignalOutcomeMark.DRAW) continue
            val key = normalizePair(entry.pairLabel)
            val counts = buckets.getOrPut(key) { MutableCounts() }
            when (entry.outcome) {
                SignalOutcomeMark.WIN -> counts.wins++
                SignalOutcomeMark.LOSS -> counts.losses++
                SignalOutcomeMark.UNMARKED, SignalOutcomeMark.DRAW -> Unit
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

    fun applyTradingViewResult(
        entries: List<SignalHistoryEntry>,
        entryId: String,
        outcome: SignalOutcomeMark,
        closePrice: Double?,
        resultPending: Boolean,
    ): List<SignalHistoryEntry> {
        return entries.map { entry ->
            if (entry.id == entryId && entry.origin == SignalHistoryOrigin.TRADING_VIEW) {
                entry.copy(
                    outcome = if (entry.direction == SignalDirection.WAIT) SignalOutcomeMark.UNMARKED else outcome,
                    closePrice = closePrice?.takeIf { it.isFinite() } ?: entry.closePrice,
                    resultPending = if (entry.direction == SignalDirection.WAIT) false else resultPending,
                )
            } else {
                entry
            }
        }
    }

    fun upsertWithResult(
        current: List<SignalHistoryEntry>,
        incoming: SignalHistoryEntry,
        maxEntries: Int = 200,
    ): HistoryUpsertResult {
        val cleaned = deduplicate(current, dropUnknown = true)
        if (isUnknownPair(incoming.pairLabel)) {
            return HistoryUpsertResult(entry = incoming, entries = cleaned)
        }
        val incomingKey = dedupeKey(incoming)
        val byKey = linkedMapOf<String, SignalHistoryEntry>()
        for (item in cleaned) {
            byKey[dedupeKey(item)] = item
        }
        val existing = byKey[incomingKey]
        val merged = if (existing == null) incoming else mergeEntry(existing, incoming)
        byKey[incomingKey] = merged
        val sorted = byKey.values
            .sortedByDescending { it.timestampMillis }
            .take(maxEntries)
        return HistoryUpsertResult(entry = merged, entries = sorted)
    }

    fun createEntry(
        signal: SignalResult,
        timeframeLabel: String,
        id: String = UUID.randomUUID().toString(),
    ): SignalHistoryEntry {
        val showConfidence = signal.source != AnalysisSource.UNAVAILABLE && signal.confidencePercent > 0
        val baseReasons = signal.checkReasonsBn.ifEmpty {
            signal.failedReasons.take(2)
        }
        val summaryHeader = signal.gateSummaryBn
            ?.lineSequence()
            ?.firstOrNull()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val combinedReasons = if (summaryHeader != null &&
            baseReasons.none { it.contains(summaryHeader) }
        ) {
            listOf(summaryHeader) + baseReasons
        } else {
            baseReasons
        }
        return SignalHistoryEntry(
            id = id,
            timestampMillis = signal.signalTimeMillis,
            pairLabel = normalizePair(signal.detectedPairLabel),
            timeframeLabel = timeframeLabel.trim().ifEmpty { signal.expiryLabel },
            direction = signal.direction,
            confidencePercent = if (showConfidence) signal.confidencePercent else null,
            checkReasonsBn = combinedReasons,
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
            sb.append("\"origin\":\"").append(entry.origin.name).append("\",")
            sb.append("\"entryTs\":").append(entry.entryTimeMillis?.toString() ?: "null").append(',')
            sb.append("\"endTs\":").append(entry.endTimeMillis?.toString() ?: "null").append(',')
            sb.append("\"entryPrice\":").append(formatNullableDouble(entry.entryPrice)).append(',')
            sb.append("\"closePrice\":").append(formatNullableDouble(entry.closePrice)).append(',')
            sb.append("\"pending\":").append(entry.resultPending).append(',')
            if (entry.pairSymbol != null) {
                sb.append("\"pairSym\":\"").append(escapeJson(entry.pairSymbol)).append("\",")
            } else {
                sb.append("\"pairSym\":null,")
            }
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

    private fun formatNullableDouble(value: Double?): String =
        if (value != null && value.isFinite()) value.toString() else "null"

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
        var origin = SignalHistoryOrigin.QX_LOCAL
        var entryTs: Long? = null
        var endTs: Long? = null
        var entryPrice: Double? = null
        var closePrice: Double? = null
        var pending = false
        var pairSym: String? = null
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
                        "origin" -> origin = runCatching { SignalHistoryOrigin.valueOf(value) }
                            .getOrDefault(SignalHistoryOrigin.QX_LOCAL)
                        "entryTs" -> entryTs = if (value == "null") null else value.toLongOrNull()
                        "endTs" -> endTs = if (value == "null") null else value.toLongOrNull()
                        "entryPrice" -> entryPrice = if (value == "null") null else value.toDoubleOrNull()?.takeIf { it.isFinite() }
                        "closePrice" -> closePrice = if (value == "null") null else value.toDoubleOrNull()?.takeIf { it.isFinite() }
                        "pending" -> pending = value.equals("true", ignoreCase = true)
                        "pairSym" -> pairSym = if (value == "null" || value.isBlank()) null else value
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
            origin = origin,
            entryTimeMillis = entryTs,
            endTimeMillis = endTs,
            entryPrice = entryPrice,
            closePrice = closePrice,
            resultPending = if (finalDir == SignalDirection.WAIT) false else pending,
            pairSymbol = pairSym,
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
        val decoded = SignalHistoryCodec.decode(prefs.getString(KEY_HISTORY_JSON, null))
        val deduped = SignalHistoryMath.deduplicate(decoded, dropUnknown = true).take(MAX_ENTRIES)
        if (deduped.size != decoded.size) {
            save(context, deduped)
        }
        return deduped
    }

    fun append(
        context: Context,
        signal: SignalResult,
        timeframeLabel: String,
    ): List<SignalHistoryEntry> {
        val current = load(context)
        if (SignalHistoryMath.isUnknownPair(signal.detectedPairLabel)) {
            return current
        }
        val entry = SignalHistoryMath.createEntry(signal = signal, timeframeLabel = timeframeLabel)
        val updated = SignalHistoryMath.upsert(current = current, incoming = entry, maxEntries = MAX_ENTRIES)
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

    fun upsertTradingViewEntry(
        context: Context,
        entry: SignalHistoryEntry,
    ): HistoryUpsertResult {
        val current = load(context)
        val normalized = entry.copy(origin = SignalHistoryOrigin.TRADING_VIEW)
        val res = SignalHistoryMath.upsertWithResult(current = current, incoming = normalized, maxEntries = MAX_ENTRIES)
        save(context, res.entries)
        return res
    }

    fun updateTradingViewResult(
        context: Context,
        entryId: String,
        outcome: SignalOutcomeMark,
        closePrice: Double?,
        resultPending: Boolean,
    ): List<SignalHistoryEntry> {
        val current = load(context)
        val updated = SignalHistoryMath.applyTradingViewResult(
            entries = current,
            entryId = entryId,
            outcome = outcome,
            closePrice = closePrice,
            resultPending = resultPending,
        )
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
