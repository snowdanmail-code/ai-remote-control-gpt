package com.example.airemote

import org.junit.Assert.*
import org.junit.Test

class ChipDisplayMagnitudeTest {
    @Test fun symbolsAndDecimalCommaDoNotChangeExactChipValue() {
        for (text in listOf("0.80", "0,80 $", "€0.80", "0.80 ₽")) {
            assertEquals(VirtualChipDisplayParser.DisplayAmount(80L, false),
                VirtualChipDisplayParser.parseDisplayAmount(text))
        }
    }
    @Test fun compactLabelsAreReadOnlyApproximations() {
        assertEquals(VirtualChipDisplayParser.DisplayAmount(125000L, true),
            VirtualChipDisplayParser.parseDisplayAmount("1,25K $"))
        assertEquals(VirtualChipDisplayParser.DisplayAmount(240000000L, true),
            VirtualChipDisplayParser.parseDisplayAmount("2.4M"))
        assertNull(VirtualChipDisplayParser.parseHundredths("1.25K"))
        assertNull(VirtualChipDisplayParser.parseDisplayAmount("999999999999M"))
        assertNull(VirtualChipDisplayParser.parseDisplayAmount("1.2KM"))
    }
    @Test fun tenAndExplicitSuitSymbolsNormalizeToCanonicalCards() {
        assertEquals(PokerCard.parse("Ts"), PokerCard.parse("10♠"))
        assertEquals(PokerCard.parse("Th"), PokerCard.parse("T♥"))
        assertEquals(PokerCard.parse("Qd"), PokerCard.parse("Q♦"))
        assertEquals(PokerCard.parse("Ac"), PokerCard.parse("A♣"))
    }
}
