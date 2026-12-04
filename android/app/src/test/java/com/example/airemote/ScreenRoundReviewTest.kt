package com.example.airemote
import org.junit.Test
import org.junit.Assert.*

class ScreenRoundReviewTest {
    private fun line(text: String, x: Int, y: Int) =
        PositionedOcrLine(text, NormalizedTextBox(x, y, x+90, y+12))
    @Test fun separatesMainFromSideAndDoesNotDoubleCountGenericPot() {
        val reading = ScreenRoundReview.pots(listOf(line("Банк: 3.00", 440, 400),
            line("Главный банк: 2.00", 440, 420), line("Побочный банк 1: 1.00", 440, 440)))
        assertEquals(200L, reading.main)
        assertEquals(mapOf(1 to 100L), reading.side)
        assertEquals(300L, reading.visibleSum)
        assertNull(ScreenRoundReview.pots(listOf(line("Банк: 3.00", 440, 400))).visibleSum)
        assertTrue(ScreenRoundReview.pots(listOf(line("Побочный банк",440,440))).ambiguous)
    }
    @Test fun allInRequiresBothLabelAndMeasuredZeroStack() {
        val labels = mapOf(1 to SeatCueAction.ALL_IN, 2 to SeatCueAction.FOLD, 3 to SeatCueAction.ALL_IN)
        assertEquals(setOf(1), ScreenRoundReview.allInSeats(labels, mapOf(1 to 0L,2 to 0L)))
    }
    @Test fun historySeparatesRowsAndIgnoresLiveHandBehindDrawer() {
        val lines = listOf(line("История",420,60), line("#145877756",25,100),
            line("17 окт. 2026, 02:54",350,115), line("0.01 $ ▲",850,115),
            line("#145877733",350,210), line("17 окт. 2026, 02:53",350,260),
            line("0 $ ▲",850,260), line("#145877716",350,350))
        val rows = ScreenHistoryParser.parse(lines)
        assertEquals(listOf("145877733","145877716"),rows.map { it.handId })
        assertEquals(listOf(1L,0L),rows.map { it.displayedAmount })
        val ledger = ScreenHistoryLedger()
        assertTrue(ledger.observe(OcrFrameTicket(1L,1L,1000L,"com.example.table",2L),rows).isEmpty())
        assertEquals(2,ledger.observe(OcrFrameTicket(1L,2L,2500L,"com.example.table",2L),rows).size)
        ledger.observe(OcrFrameTicket(1L,3L,4000L,"com.example.table",2L),rows)
        assertEquals(2,ledger.snapshot().size)
        assertTrue(ScreenHistoryParser.parse(lines.drop(1)).isEmpty())
    }
}
