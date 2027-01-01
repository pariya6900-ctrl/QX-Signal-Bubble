package com.example.data

import com.example.domain.TradingViewMessages
import com.example.domain.TradingViewPair
import com.example.domain.TradingViewUrls
import com.example.model.Candle
import com.example.model.CandleTimeframe
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

sealed interface YahooChartFetchResult {
    data class Success(
        val bars: List<Candle>,
        val regularMarketTimeSec: Long?,
        val symbol: String,
    ) : YahooChartFetchResult

    data class Error(
        val messageBn: String,
        val isNetworkOrHttpError: Boolean = true,
    ) : YahooChartFetchResult
}

data class SplitCandles(
    val closedBars: List<Candle>,
    val formingBar: Candle?,
    val signalCandleBar: Candle?,
)

/**
 * Free no-key Yahoo Finance OHLC chart client using only HttpURLConnection + org.json.
 * Used exclusively by the separate TradingView page over HTTPS.
 */
object YahooChartClient {
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 12_000
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    fun fetchChart(
        pair: TradingViewPair,
        timeframe: CandleTimeframe,
    ): YahooChartFetchResult {
        val urlString = TradingViewUrls.yahooChartUrl(pair, timeframe)
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(urlString)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json")
                instanceFollowRedirects = true
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                return YahooChartFetchResult.Error(
                    messageBn = TradingViewMessages.NETWORK_OR_DATA_ERROR_BN,
                    isNetworkOrHttpError = true,
                )
            }
            val body = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use {
                it.readText()
            }
            parseChartJson(body, expectedSymbol = pair.yahooSymbol)
        } catch (_: Exception) {
            YahooChartFetchResult.Error(
                messageBn = TradingViewMessages.NETWORK_OR_DATA_ERROR_BN,
                isNetworkOrHttpError = true,
            )
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Parses a Yahoo Finance v8 chart JSON payload.
     * Drops null/non-finite/non-positive/invalid (high < low) bars, deduplicates by timestamp
     * (keeping the latest), and returns bars sorted ascending by timestampSec.
     */
    fun parseChartJson(
        json: String,
        expectedSymbol: String = "",
    ): YahooChartFetchResult {
        if (json.isBlank()) {
            return YahooChartFetchResult.Error(
                messageBn = TradingViewMessages.NETWORK_OR_DATA_ERROR_BN,
                isNetworkOrHttpError = false,
            )
        }
        return try {
            val root = JSONObject(json)
            val chart = root.optJSONObject("chart")
                ?: return YahooChartFetchResult.Error(
                    messageBn = TradingViewMessages.NETWORK_OR_DATA_ERROR_BN,
                    isNetworkOrHttpError = false,
                )

            if (!chart.isNull("error")) {
                return YahooChartFetchResult.Error(
                    messageBn = TradingViewMessages.NETWORK_OR_DATA_ERROR_BN,
                    isNetworkOrHttpError = false,
                )
            }

            val results = chart.optJSONArray("result")
            if (results == null || results.length() == 0) {
                return YahooChartFetchResult.Error(
                    messageBn = TradingViewMessages.NETWORK_OR_DATA_ERROR_BN,
                    isNetworkOrHttpError = false,
                )
            }

            val first = results.optJSONObject(0)
                ?: return YahooChartFetchResult.Error(
                    messageBn = TradingViewMessages.NETWORK_OR_DATA_ERROR_BN,
                    isNetworkOrHttpError = false,
                )

            val meta = first.optJSONObject("meta")
            val symbol = meta?.optString("symbol")?.takeIf { it.isNotBlank() } ?: expectedSymbol
            val regularMarketTime = if (meta != null && !meta.isNull("regularMarketTime")) {
                meta.optLong("regularMarketTime", -1L).takeIf { it > 0L }
            } else {
                null
            }

            val timestamps = first.optJSONArray("timestamp")
            val indicators = first.optJSONObject("indicators")
            val quotes = indicators?.optJSONArray("quote")
            val quote = quotes?.optJSONObject(0)

            if (timestamps == null || quote == null) {
                return YahooChartFetchResult.Error(
                    messageBn = TradingViewMessages.NETWORK_OR_DATA_ERROR_BN,
                    isNetworkOrHttpError = false,
                )
            }

            val opens = quote.optJSONArray("open")
            val highs = quote.optJSONArray("high")
            val lows = quote.optJSONArray("low")
            val closes = quote.optJSONArray("close")
            if (opens == null || highs == null || lows == null || closes == null) {
                return YahooChartFetchResult.Error(
                    messageBn = TradingViewMessages.NETWORK_OR_DATA_ERROR_BN,
                    isNetworkOrHttpError = false,
                )
            }

            val count = minOf(
                timestamps.length(),
                opens.length(),
                highs.length(),
                lows.length(),
                closes.length(),
            )
            val byTimestamp = LinkedHashMap<Long, Candle>(count)
            for (i in 0 until count) {
                if (timestamps.isNull(i) || opens.isNull(i) || highs.isNull(i) || lows.isNull(i) || closes.isNull(i)) {
                    continue
                }
                val ts = timestamps.optLong(i, -1L)
                val open = opens.optDouble(i, Double.NaN)
                val high = highs.optDouble(i, Double.NaN)
                val low = lows.optDouble(i, Double.NaN)
                val close = closes.optDouble(i, Double.NaN)
                if (ts <= 0L) continue
                if (!open.isFinite() || !high.isFinite() || !low.isFinite() || !close.isFinite()) continue
                if (open <= 0.0 || high <= 0.0 || low <= 0.0 || close <= 0.0) continue
                if (high < low) continue
                byTimestamp[ts] = Candle(
                    timestampSec = ts,
                    open = open,
                    high = high,
                    low = low,
                    close = close,
                )
            }

            val sorted = byTimestamp.values.sortedBy { it.timestampSec }
            if (sorted.isEmpty()) {
                return YahooChartFetchResult.Error(
                    messageBn = TradingViewMessages.NETWORK_OR_DATA_ERROR_BN,
                    isNetworkOrHttpError = false,
                )
            }

            YahooChartFetchResult.Success(
                bars = sorted,
                regularMarketTimeSec = regularMarketTime,
                symbol = symbol,
            )
        } catch (_: Exception) {
            YahooChartFetchResult.Error(
                messageBn = TradingViewMessages.NETWORK_OR_DATA_ERROR_BN,
                isNetworkOrHttpError = false,
            )
        }
    }

    /**
     * Checks whether the fetched data is stale or the forex market appears closed.
     * Uses the greater of 5 candle periods or 15 minutes as the staleness threshold.
     */
    fun isDataStale(
        bars: List<Candle>,
        regularMarketTimeSec: Long?,
        timeframe: CandleTimeframe,
        nowMillis: Long,
    ): Boolean {
        val newestBarMs = bars.maxOfOrNull { it.timestampSec * 1000L } ?: return true
        val marketTimeMs = regularMarketTimeSec?.times(1000L)
        val freshestMs = maxOf(newestBarMs, marketTimeMs ?: newestBarMs)
        val maxAgeMs = maxOf(timeframe.periodMs * 5L, 15L * 60_000L)
        return (nowMillis - freshestMs) > maxAgeMs
    }

    /**
     * Splits fetched bars into strictly CLOSED candles (for indicator math) and the current
     * forming candle / signal candle at [signalCandleStartMs].
     */
    fun splitClosedAndForming(
        bars: List<Candle>,
        timeframe: CandleTimeframe,
        nowMillis: Long,
    ): SplitCandles {
        val periodMs = timeframe.periodMs
        val signalStartMs = Math.floorDiv(nowMillis, periodMs) * periodMs
        val sorted = bars.sortedBy { it.timestampSec }

        val closed = mutableListOf<Candle>()
        var forming: Candle? = null
        var signalBar: Candle? = null

        for (bar in sorted) {
            val barStartMs = bar.timestampSec * 1000L
            val barBucketStartMs = Math.floorDiv(barStartMs, periodMs) * periodMs
            val barEndMs = barBucketStartMs + periodMs
            if (barBucketStartMs == signalStartMs) {
                signalBar = bar
            }
            if (barEndMs <= nowMillis && barBucketStartMs < signalStartMs) {
                closed.add(bar)
            } else if (barBucketStartMs >= signalStartMs) {
                // Keep the rightmost unclosed bar as formingBar
                forming = bar
            }
        }
        return SplitCandles(
            closedBars = closed,
            formingBar = forming,
            signalCandleBar = signalBar,
        )
    }

    /**
     * Finds the closed candle matching [signalStartMs] so WIN/LOSS/DRAW can be determined
     * strictly from real fetched OHLC data. Returns null if the candle is not yet closed or missing.
     */
    fun findClosedCandleForPeriod(
        bars: List<Candle>,
        timeframe: CandleTimeframe,
        signalStartMs: Long,
        nowMillis: Long,
    ): Candle? {
        val periodMs = timeframe.periodMs
        val signalEndMs = signalStartMs + periodMs
        if (nowMillis < signalEndMs) return null

        // Prefer exact bucket match with timestamp aligned at or inside [signalStartMs, signalEndMs)
        return bars
            .filter { bar ->
                val startMs = bar.timestampSec * 1000L
                val bucketStart = Math.floorDiv(startMs, periodMs) * periodMs
                bucketStart == signalStartMs
            }
            .maxByOrNull { it.timestampSec }
    }
}
