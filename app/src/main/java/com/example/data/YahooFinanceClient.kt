package com.example.data

import com.example.model.Candle
import com.example.model.TradingPair
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

sealed interface YahooFetchResult {
    data class Success(val candles: List<Candle>) : YahooFetchResult
    data class Failure(val reason: String) : YahooFetchResult
}

class YahooFinanceClient(
    private val httpClient: OkHttpClient = defaultOkHttpClient(),
) {
    suspend fun fetchClosed1mCandles(
        pair: TradingPair,
        nowSec: Long = System.currentTimeMillis() / 1000L,
    ): YahooFetchResult = withContext(Dispatchers.IO) {
        val urls = listOf(
            "https://query1.finance.yahoo.com/v8/finance/chart/${pair.yahooSymbol}?interval=1m&range=1d",
            "https://query2.finance.yahoo.com/v8/finance/chart/${pair.yahooSymbol}?interval=1m&range=1d",
        )

        var lastError = "Network request failed"
        for (url in urls) {
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", BROWSER_USER_AGENT)
                    .header("Accept", "application/json,text/plain,*/*")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        lastError = "HTTP ${response.code}"
                        return@use
                    }
                    val body = response.body?.string().orEmpty()
                    if (body.isBlank()) {
                        lastError = "Empty market response"
                        return@use
                    }
                    val candles = parseYahooChartJson(body, nowSec)
                    if (candles.isNotEmpty()) {
                        return@withContext YahooFetchResult.Success(candles)
                    } else {
                        lastError = "No closed 1m candles returned"
                    }
                }
            } catch (e: Exception) {
                lastError = e.localizedMessage ?: e.javaClass.simpleName
            }
        }
        YahooFetchResult.Failure(lastError)
    }

    companion object {
        private const val BROWSER_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .build()

        /**
         * Parses Yahoo Finance v8 chart JSON into sorted, complete, strictly-closed 1-minute candles.
         * Any entry with null/NaN/non-positive OHLC or an unclosed trailing candle (t + 60 > nowSec)
         * is dropped so indicators never evaluate partial candles.
         */
        fun parseYahooChartJson(json: String, nowSec: Long): List<Candle> {
            val root = JSONObject(json)
            val chart = root.optJSONObject("chart") ?: return emptyList()
            if (!chart.isNull("error")) {
                val errObj = chart.optJSONObject("error")
                if (errObj != null) return emptyList()
            }

            val results = chart.optJSONArray("result") ?: return emptyList()
            if (results.length() == 0) return emptyList()
            val firstResult = results.optJSONObject(0) ?: return emptyList()

            val timestamps = firstResult.optJSONArray("timestamp") ?: return emptyList()
            val indicators = firstResult.optJSONObject("indicators") ?: return emptyList()
            val quotes = indicators.optJSONArray("quote") ?: return emptyList()
            if (quotes.length() == 0) return emptyList()
            val quote = quotes.optJSONObject(0) ?: return emptyList()

            val opens = quote.optJSONArray("open") ?: return emptyList()
            val highs = quote.optJSONArray("high") ?: return emptyList()
            val lows = quote.optJSONArray("low") ?: return emptyList()
            val closes = quote.optJSONArray("close") ?: return emptyList()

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
                val o = opens.optDouble(i, Double.NaN)
                val h = highs.optDouble(i, Double.NaN)
                val l = lows.optDouble(i, Double.NaN)
                val c = closes.optDouble(i, Double.NaN)

                if (ts <= 0L || o.isNaN() || h.isNaN() || l.isNaN() || c.isNaN()) continue
                if (o <= 0.0 || h <= 0.0 || l <= 0.0 || c <= 0.0) continue
                if (h < l) continue

                // Only keep strictly closed 1m candles: [ts, ts + 60) must be <= nowSec
                if (ts + 60L > nowSec) continue

                byTimestamp[ts] = Candle(
                    timestampSec = ts,
                    open = o,
                    high = h,
                    low = l,
                    close = c,
                )
            }

            return byTimestamp.values.sortedBy { it.timestampSec }
        }
    }
}
