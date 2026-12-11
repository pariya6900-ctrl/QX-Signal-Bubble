package com.example

import com.example.domain.PriceCandidate
import com.example.domain.PriceTextParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PriceTextParserTest {

    @Test
    fun parsesUsdIdrPriceKeepingDecimals() {
        val price = PriceTextParser.parsePriceToken("18395.29")
        assertEquals("18395.29", price?.label)
        assertEquals(18395.29, price?.value ?: 0.0, 0.0001)
    }

    @Test
    fun parsesGroupedThousands() {
        assertEquals("18395.29", PriceTextParser.parsePriceToken("18,395.29")?.label)
        assertEquals("18395.29", PriceTextParser.parsePriceToken("18 395.29")?.label)
    }

    @Test
    fun parsesForexDecimalCounts() {
        assertEquals("184.123", PriceTextParser.parsePriceToken("184.123")?.label)
        assertEquals("1.08452", PriceTextParser.parsePriceToken("1.08452")?.label)
        assertEquals("2650.12", PriceTextParser.parsePriceToken("2650.12")?.label)
    }

    @Test
    fun parsesCommaDecimal() {
        assertEquals("18395.29", PriceTextParser.parsePriceToken("18395,29")?.label)
    }

    @Test
    fun fixesCommonOcrDigitConfusions() {
        assertEquals("18095.29", PriceTextParser.parsePriceToken("18O95.29")?.label)
        assertEquals("184.123", PriceTextParser.parsePriceToken("l84.123")?.label)
    }

    @Test
    fun rejectsNonPriceText() {
        assertNull(PriceTextParser.parsePriceToken("82%"))
        assertNull(PriceTextParser.parsePriceToken("92.00%"))
        assertNull(PriceTextParser.parsePriceToken("$10.00"))
        assertNull(PriceTextParser.parsePriceToken("12:34"))
        assertNull(PriceTextParser.parsePriceToken("18,395"))
        assertNull(PriceTextParser.parsePriceToken("18395"))
        assertNull(PriceTextParser.parsePriceToken("CALL"))
        assertNull(PriceTextParser.parsePriceToken("0.00"))
        assertNull(PriceTextParser.parsePriceToken("USD/IDR 18395.29"))
    }

    private fun candidate(label: String, centerY: Float, colorScore: Float = 0f) =
        PriceCandidate(
            value = label.toDouble(),
            label = label,
            centerX = 900f,
            centerY = centerY,
            colorScore = colorScore,
        )

    private fun axisCandidates() = listOf(
        candidate("18420.00", 100f, 0.02f),
        candidate("18410.00", 200f, 0.02f),
        candidate("18400.00", 300f, 0.02f),
        candidate("18390.00", 400f, 0.02f),
        candidate("18380.00", 500f, 0.02f),
    )

    @Test
    fun choosesColouredCurrentPriceLabelOverAxis() {
        val chosen = PriceTextParser.chooseCurrentPrice(
            axisCandidates() + candidate("18395.29", 260f, 0.65f)
        )
        assertEquals("18395.29", chosen?.label)
    }

    @Test
    fun choosesAxisOutlierWhenLabelColourMissed() {
        val chosen = PriceTextParser.chooseCurrentPrice(
            axisCandidates() + candidate("18403.50", 260f, 0f)
        )
        assertEquals("18403.50", chosen?.label)
    }

    @Test
    fun returnsNullForAxisLabelsOnly() {
        assertNull(PriceTextParser.chooseCurrentPrice(axisCandidates()))
    }

    @Test
    fun ignoresTradeAmountOutlier() {
        val chosen = PriceTextParser.chooseCurrentPrice(
            axisCandidates() +
                candidate("18395.29", 260f, 0.65f) +
                candidate("10.00", 700f, 0.90f)
        )
        assertEquals("18395.29", chosen?.label)
    }

    @Test
    fun choosesSingleCandidateAndHandlesEmpty() {
        assertEquals(
            "18395.29",
            PriceTextParser.chooseCurrentPrice(listOf(candidate("18395.29", 260f)))?.label,
        )
        assertNull(PriceTextParser.chooseCurrentPrice(emptyList()))
    }
}
