package com.example.airemote
import org.junit.Assert.*
import org.junit.Test
class NavigationScoreDiagnosticTest {
    @Test fun navigationIgnoresConfiguredCeilingsButRejectsMalformedRows() {
        val row = OneWinCashLobbyTable("A",5,6,15,40,1600,4000,200,
            NormalizedTextBox(720,215,940,251),230)
        val limits = OneWinCashTableLimits(2,80)
        assertEquals(row,OneWinCashLobbySelector.chooseRanked(listOf(row),limits)?.table)
        assertEquals(80L,OneWinCashLobbySelector.chooseRanked(listOf(row),limits)?.permittedBuyInCapCents)
        assertNull(OneWinCashLobbySelector.choose(listOf(row),limits))
        assertNull(OneWinCashLobbySelector.navigationScore(row.copy(smallBlindCents=40)).score)
        assertNull(OneWinCashLobbySelector.navigationScore(row.copy(minBuyInCents=0)).score)
        assertNull(OneWinCashLobbySelector.navigationScore(row.copy(occupiedSeats=6)).score)
    }
}
