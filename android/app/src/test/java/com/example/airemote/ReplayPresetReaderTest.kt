package com.example.airemote

import org.junit.Assert.*
import org.junit.Test

class ReplayPresetReaderTest {
    // Actual word centers obtained from Tesseract 5 on the bottom crop
    // (1080x2340 video, 20261113_030422, 96.000 s). No synthetic confirm.
    private val recorded = listOf(
        ReplayPresetToken("Мин",111,955), ReplayPresetToken("1/2",263,956),
        ReplayPresetToken("Банк",414,955), ReplayPresetToken("Макс",565,955))

    @Test fun recordedFrameRecognizesFourPresetsButNoConfirmation() {
        val panel = ReplayPresetReader.read(recorded)
        assertEquals(setOf(ReplayWagerPreset.MIN, ReplayWagerPreset.HALF_POT,
            ReplayWagerPreset.POT, ReplayWagerPreset.MAX), panel.visible)
        assertFalse(panel.confirmationRecognized)
        assertFalse(panel.authorizesGesture)
        assertFalse(ReplayWagerPreset.ALL_IN in panel.visible)
    }

    @Test fun duplicateOrDisplacedLabelIsAmbiguous() {
        assertTrue(ReplayPresetReader.read(recorded + recorded.first()).ambiguous)
        assertTrue(ReplayPresetReader.read(listOf(ReplayPresetToken("Мин",900,955))).ambiguous)
    }

    @Test fun maxDoesNotBecomeAllIn() {
        val panel = ReplayPresetReader.read(recorded + ReplayPresetToken("ALL-IN",610,955))
        assertTrue(ReplayWagerPreset.ALL_IN in panel.visible)
        assertTrue(ReplayWagerPreset.MAX in panel.visible)
        assertFalse(panel.authorizesGesture)
    }
}
