package com.example.airemote
import org.junit.Assert.*
import org.junit.Test
class BoundedRankedLobbyTest {
    private val box=NormalizedTextBox(720,215,940,251)
    private val row=OneWinCashLobbyTable("A",4,6,1,2,80,200,12,box,230)
    @Test fun scoreSelectsBestAdmittedVisibleRow() {
        val best=row.copy(label="B",occupiedSeats=5,averagePotCents=40)
        assertEquals(best,OneWinCashLobbySelector.chooseRanked(listOf(row,best),
            OneWinCashTableLimits(2,200))?.table)
        assertNull(OneWinCashLobbySelector.chooseRanked(listOf(best.copy(bigBlindCents=999)),
            OneWinCashTableLimits(2,200)))
    }
    @Test fun sparseDataAndTwoPageBound() {
        val first=row.copy(averagePotCents=null)
        val second=first.copy(label="B")
        assertEquals(first,OneWinCashLobbySelector.chooseRanked(listOf(first,second),
            OneWinCashTableLimits(2,200))?.table)
        val tracker=OneWinCashLobbyBrowseTracker(1)
        assertTrue(tracker.recordConfirmedPage(listOf(first)))
        assertTrue(tracker.markSwipeSubmitted())
        assertTrue(tracker.recordConfirmedPage(listOf(second)))
        assertFalse(tracker.canSwipe())
        assertFalse(tracker.markSwipeSubmitted())
    }
}
