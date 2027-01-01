package com.example.domain

import com.example.model.CandleTimeframe
import com.example.model.SignalDirection
import kotlin.math.abs
import kotlin.math.round

enum class TradingViewPair(
    val displaySymbol: String,
    val tvSymbol: String,
    val yahooSymbol: String,
) {
    EUR_JPY("EUR/JPY", "FX:EURJPY", "EURJPY=X"),
    EUR_USD("EUR/USD", "FX:EURUSD", "EURUSD=X"),
    USD_JPY("USD/JPY", "FX:USDJPY", "JPY=X"),
    GBP_JPY("GBP/JPY", "FX:GBPJPY", "GBPJPY=X"),
    GBP_USD("GBP/USD", "FX:GBPUSD", "GBPUSD=X"),
    AUD_USD("AUD/USD", "FX:AUDUSD", "AUDUSD=X"),
    USD_CHF("USD/CHF", "FX:USDCHF", "CHF=X"),
    USD_CAD("USD/CAD", "FX:USDCAD", "CAD=X"),
    NZD_USD("NZD/USD", "FX:NZDUSD", "NZDUSD=X"),
    EUR_GBP("EUR/GBP", "FX:EURGBP", "EURGBP=X");

    val priceDecimals: Int
        get() = if (displaySymbol.endsWith("JPY")) 3 else 5

    companion object {
        val DEFAULT: TradingViewPair = EUR_USD

        fun fromDisplaySymbol(symbol: String?): TradingViewPair? {
            if (symbol.isNullOrBlank()) return null
            val clean = symbol.trim().uppercase()
            return entries.firstOrNull {
                it.displaySymbol.equals(clean, ignoreCase = true) ||
                    it.yahooSymbol.equals(clean, ignoreCase = true) ||
                    it.tvSymbol.equals(clean, ignoreCase = true)
            }
        }
    }
}

fun CandleTimeframe.bengaliLabel(): String = when (this) {
    CandleTimeframe.M1 -> "১ মিনিট"
    CandleTimeframe.M2 -> "২ মিনিট"
    CandleTimeframe.M5 -> "৫ মিনিট"
}

fun CandleTimeframe.tradingViewInterval(): String = minutes.toString()

fun CandleTimeframe.yahooInterval(): String = shortLabel

object TradingViewUrls {
    fun widgetEmbedUrl(pair: TradingViewPair, timeframe: CandleTimeframe): String {
        val interval = timeframe.tradingViewInterval()
        return "https://s.tradingview.com/widgetembed/" +
            "?symbol=${pair.tvSymbol}" +
            "&interval=$interval" +
            "&hidesidetoolbar=1" +
            "&symboledit=0" +
            "&saveimage=0" +
            "&toolbarbg=070B14" +
            "&studies=[]" +
            "&theme=dark" +
            "&style=1" +
            "&timezone=Etc%2FUTC" +
            "&withdateranges=0" +
            "&showpopupbutton=0" +
            "&locale=en"
    }

    fun yahooChartUrl(pair: TradingViewPair, timeframe: CandleTimeframe): String {
        val interval = timeframe.yahooInterval()
        return "https://query1.finance.yahoo.com/v8/finance/chart/${pair.yahooSymbol}?interval=$interval&range=5d"
    }
}

enum class TradingViewTradeOutcome {
    WIN,
    LOSS,
    DRAW,
    NONE;

    val labelBn: String
        get() = when (this) {
            WIN -> "WIN ✅"
            LOSS -> "LOSS ❌"
            DRAW -> "DRAW"
            NONE -> ""
        }

    val spokenBn: String
        get() = when (this) {
            WIN -> "উইন"
            LOSS -> "লস"
            DRAW -> "ড্র"
            NONE -> ""
        }
}

object TradingViewResultEvaluator {
    private const val EQUAL_EPSILON = 1e-10

    fun evaluate(
        direction: SignalDirection,
        entryPrice: Double,
        closePrice: Double,
    ): TradingViewTradeOutcome {
        if (direction == SignalDirection.WAIT) return TradingViewTradeOutcome.NONE
        if (!entryPrice.isFinite() || !closePrice.isFinite()) return TradingViewTradeOutcome.NONE
        val diff = closePrice - entryPrice
        if (abs(diff) <= EQUAL_EPSILON) return TradingViewTradeOutcome.DRAW
        return when (direction) {
            SignalDirection.CALL -> if (diff > 0.0) TradingViewTradeOutcome.WIN else TradingViewTradeOutcome.LOSS
            SignalDirection.PUT -> if (diff < 0.0) TradingViewTradeOutcome.WIN else TradingViewTradeOutcome.LOSS
            SignalDirection.WAIT -> TradingViewTradeOutcome.NONE
        }
    }

    fun formatResultMessageBn(
        outcome: TradingViewTradeOutcome,
        pair: TradingViewPair,
        timeframe: CandleTimeframe,
        entryPrice: Double,
        closePrice: Double,
    ): String {
        val entryFmt = formatForexPrice(entryPrice, pair)
        val closeFmt = formatForexPrice(closePrice, pair)
        return "ফলাফল: ${outcome.labelBn} • ${pair.displaySymbol} (${timeframe.shortLabel}) • এন্ট্রি: $entryFmt • ক্লোজ: $closeFmt"
    }

    fun formatSpokenResultBn(
        outcome: TradingViewTradeOutcome,
        pair: TradingViewPair,
        timeframe: CandleTimeframe,
    ): String {
        val spokenPair = pair.displaySymbol.replace("/", " ")
        return "ট্রেডিংভিউ ফলাফল: $spokenPair, ${timeframe.bengaliLabel()}, ${outcome.spokenBn}।"
    }
}

data class TradingViewAnalysisResult(
    val pair: TradingViewPair,
    val timeframe: CandleTimeframe,
    val direction: SignalDirection,
    val scoreUp: Int,
    val scoreDown: Int,
    val ema9: Double?,
    val ema21: Double?,
    val rsi14: Double?,
    val adxState: AdxState,
    val lastClosedBodyPercent: Int?,
    val srWarningBn: String?,
    val srDistanceReasonBn: String,
    val gateSummaryBn: String,
    val blockedReasonBn: String?,
    val reasonsBn: List<String>,
    val closedCandleCount: Int,
    val analyzedAtMillis: Long,
    val signalCandleStartMillis: Long,
    val signalCandleEndMillis: Long,
    val entryPrice: Double?,
    val entryPriceMissingMessageBn: String? = null,
    val historyEntryId: String? = null,
    val lastResultMessageBn: String? = null,
    val outcome: TradingViewTradeOutcome = TradingViewTradeOutcome.NONE,
    val closePrice: Double? = null,
    val isResultPending: Boolean = false,
) {
    val directionLabelBn: String
        get() = when (direction) {
            SignalDirection.CALL -> "আপ (UP)"
            SignalDirection.PUT -> "ডাউন (DOWN)"
            SignalDirection.WAIT -> "অপেক্ষা করুন (WAIT)"
        }

    val scoreDisplay: String
        get() = when {
            direction == SignalDirection.CALL -> "UP $scoreUp/3"
            direction == SignalDirection.PUT -> "DOWN $scoreDown/3"
            else -> "UP $scoreUp/3, DOWN $scoreDown/3"
        }
}

fun formatForexPrice(value: Double?, pair: TradingViewPair): String {
    if (value == null || !value.isFinite()) return "—"
    val decimals = pair.priceDecimals
    var scale = 1L
    repeat(decimals) { scale *= 10L }
    val scaled = round(value * scale).toLong()
    val sign = if (scaled < 0L) "-" else ""
    val mag = abs(scaled)
    val whole = mag / scale
    val frac = (mag % scale).toString().padStart(decimals, '0')
    return "$sign$whole.$frac"
}

object TradingViewMessages {
    const val CHART_LOAD_ERROR_BN =
        "চার্ট লোড করা যায়নি — ইন্টারনেট সংযোগ পরীক্ষা করে আবার চেষ্টা করুন"
    const val NETWORK_OR_DATA_ERROR_BN =
        "ইন্টারনেট সংযোগ নেই বা ডেটা পাওয়া যায়নি — আবার চেষ্টা করুন"
    const val MARKET_CLOSED_OR_STALE_BN =
        "বাজার বন্ধ বা পুরোনো ডেটা পাওয়া গেছে — এখন লাইভ সিগন্যাল দেওয়া হচ্ছে না"
    const val ENTRY_OPEN_UNAVAILABLE_BN =
        "এন্ট্রি ক্যান্ডেলের আসল ওপেন প্রাইস এখনো পাওয়া যায়নি — কিছুক্ষণ পর আবার চেষ্টা করুন"
    const val ENTRY_OPEN_RETRYING_BN =
        "এন্ট্রি ক্যান্ডেলের আসল ওপেন প্রাইস এখনো পাওয়া যায়নি — আবার যাচাই করা হচ্ছে..."
    const val RESULT_PENDING_UNAVAILABLE_BN =
        "ফলাফল এখনো পাওয়া যায়নি — আবার চেষ্টা করা যাবে"
    const val RESULT_CHECKING_BN =
        "ফলাফল যাচাই করা হচ্ছে..."
    const val WAITING_CANDLE_END_BN =
        "ক্যান্ডেল শেষ হলে স্বয়ংক্রিয়ভাবে ফলাফল যাচাই করা হবে"

    fun insufficientCandlesBn(found: Int, required: Int = IndicatorEngine.EMA_SLOW_PERIOD): String =
        "পর্যাপ্ত বন্ধ ক্যান্ডেল পাওয়া যায়নি (কমপক্ষে ${required}টি দরকার, পাওয়া গেছে: ${found}টি) — আবার চেষ্টা করুন"
}
