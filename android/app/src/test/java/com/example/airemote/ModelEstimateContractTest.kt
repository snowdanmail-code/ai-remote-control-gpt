package com.example.airemote

import org.junit.Assert.*
import org.junit.Test

class ModelEstimateContractTest {
    private val cards = VerifiedDecisionCards(listOf("As","Ah"),listOf("2c","3d","7s"))
    private val key = RangeEquityFrameKey("hand","turn",7,22)
    private val view = VerifiedLiveView(7,22,1000,"hand","fp",true,true,true,true,
        setOf(LiveAction.CHECK))
    private val obs = AutonomousObservation(view,"table","hand","turn","lab",1,
        true,true,HandStage.FLOP,5000,100,0,emptyMap(),independentlyMatchedCards=cards)
    private fun estimate() = RangeMonteCarloEquity.compute(key,
        cards.hole.map(PokerCard::parse),cards.board.map(PokerCard::parse),
        listOf(null),samples=220,seed=19,clockNanos={0L})

    @Test fun modelEstimateRequiresInputsNotHiddenCardAttestation() {
        val raw = estimate()
        assertFalse(raw.asDiagnosticFrameBoundEquity()!!.matches(obs))
        val bound = raw.bindModelEstimate(obs)!!
        assertFalse(bound.externallyVerified)
        assertEquals("model_estimate",bound.estimateKind)
        assertEquals(220,bound.independentSampleCount)
        assertTrue(bound.matches(obs))
        assertFalse(bound.matches(obs.copy(potChips=101)))
        assertFalse(bound.matches(obs.copy(view=view.copy(frameSequence=23))))
        assertFalse(bound.matches(obs.copy(turnId="other")))
        assertFalse(bound.matches(obs.copy(tableHandIndependentlyVerified=false)))
        assertFalse(bound.matches(obs.copy(independentlyMatchedCards=cards.copy(hole=listOf("Ks","Kh")))))
        assertFalse(bound.copy(independentSampleCount=199).matches(obs))
        assertFalse(bound.copy(modelInputs=bound.modelInputs!!.copy(rangeFingerprint="unknown")).matches(obs))
    }

    @Test fun futureFrameContextComparesModelInputsNotRandomSample() {
        val bound = estimate().bindModelEstimate(obs)!!
        val first = ModelDecisionFrameContext.from(obs.copy(equityEvidence=bound))!!
        val next = obs.copy(view=view.copy(frameSequence=23,capturedAtMs=1200),
            equityEvidence=bound.copy(frameSequence=23,potShare=.31,independentSampleCount=400),
            screenDerived=true)
        assertTrue(first.matchesNext(next,1300))
        assertFalse(first.matchesNext(next.copy(potChips=101),1300))
        val changed=next.equityEvidence!!.copy(modelInputs=bound.modelInputs!!.copy(rangeFingerprint="a".repeat(64)))
        assertFalse(first.matchesNext(next.copy(equityEvidence=changed),1300))
    }
}
