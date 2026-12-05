package com.example.airemote
import org.junit.Assert.*
import org.junit.Test
class ManualSeatedProofTest {
    private val legal=setOf(LiveAction.FOLD,LiveAction.CHECK)
    private val view=VerifiedLiveView(7,22,1500,"hand","fp",true,true,true,true,legal)
    private val obs=AutonomousObservation(view,"table","hand","turn","game.test",4,true,true,
        HandStage.FLOP,5000,100,0,emptyMap(),
        independentlyMatchedCards=VerifiedDecisionCards(listOf("Ah","Kd"),listOf("2c","3d","7s")),
        screenDerived=true,screenHeroSeat=0)
    private val box=NormalizedTextBox(20,940,300,980)
    private val reading=OneWinRecordedTableUiReading(OneWinRecordedTablePanel.HERO_TURN,
        listOf(OneWinRecordedActionLabel(OneWinRecordedAction.FOLD,box),
            OneWinRecordedActionLabel(OneWinRecordedAction.CHECK,box)))
    private val panel=OneWinRecordedUiSnapshot("game.test",7,4,21,1650,reading,1200,1600)
    @Test fun independentSeatEvidenceAndSameWindowRequired() {
        assertTrue(ManualSeatedProof.matches(obs,panel,200,1700))
        assertFalse(ManualSeatedProof.matches(obs,null,200,1700))
        assertFalse(ManualSeatedProof.matches(obs,panel,null,1700))
        assertFalse(ManualSeatedProof.matches(obs,panel,0,1700))
        assertFalse(ManualSeatedProof.matches(obs,panel.copy(windowGeneration=5),200,1700))
        assertFalse(ManualSeatedProof.matches(obs,panel.copy(reading=reading.copy(
            panel=OneWinRecordedTablePanel.BET_SIZE_EDITOR)),200,1700))
        assertFalse(ManualSeatedProof.matches(obs.copy(tableHandIndependentlyVerified=false),panel,200,1700))
        assertFalse(ManualSeatedProof.matches(obs,panel,200,2600))
        assertFalse(ManualSeatedProof.matches(obs.copy(screenHeroSeat=null),panel,200,1700))
    }
}
