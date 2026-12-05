package com.example.airemote
import org.junit.Assert.*
import org.junit.Test
class ObservedTableFactsTextTest {
    @Test fun onlyCurrentObservedFactsAreDisplayed() {
        val shown=ObservedTableFactsText.render(listOf("Ah","Kd"),listOf("2c"),120,true,true)
        assertTrue(shown.contains("Т ♥"))
        assertTrue(shown.contains("Банк: 1.20"))
        assertTrue(shown.contains("Ход: HERO"))
        val stale=ObservedTableFactsText.render(listOf("Ah"),listOf("Kd"),120,true,false)
        assertFalse(stale.contains("Т ♥"))
        assertFalse(stale.contains("1.20"))
        assertFalse(stale.contains("Ход: HERO"))
        assertTrue(ObservedTableFactsText.render(null,null,null,false,true)
            .contains("Ход: не подтверждён"))
    }
}
