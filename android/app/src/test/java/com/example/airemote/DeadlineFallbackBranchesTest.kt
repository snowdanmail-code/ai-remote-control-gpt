package com.example.airemote

import org.junit.Assert.*
import org.junit.Test

class DeadlineFallbackBranchesTest {
    private val cards=VerifiedDecisionCards(listOf("As","Ah"),listOf("2c","3d","7s"))
    private val legal=setOf(LiveAction.FOLD,LiveAction.CALL)
    private val view=VerifiedLiveView(7,22,1000,"hand","fp",true,true,true,true,legal)
    private val taps=mapOf(
        LiveAction.FOLD to VerifiedTapArea(30,2140,320,2240,175,2190,
            1080,2340,LiveAction.FOLD,"FOLD","game.test",4),
        LiveAction.CALL to VerifiedTapArea(350,2140,660,2240,505,2190,
            1080,2340,LiveAction.CALL,"CALL 0.20","game.test",4))
    private fun observation(value: Double) = AutonomousObservation(view,"table","hand","turn",
        "game.test",4,true,true,HandStage.FLOP,3000,100,20,taps,
        independentlyMatchedCards=cards,screenDerived=true,screenHeroSeat=0,
        equityEvidence=FrameBoundEquity("hand","turn",7,22,value,400,false,
            provenance="LOCAL_RANGE_MONTE_CARLO",
            modelInputs=EquityModelInputs(cards,100,EquityRangeSource.UNIFORM_UNKNOWN,"a".repeat(64),2)))
    private val reserve=DeadlineConservativeFallback({1100L},{true})
    @Test fun callFoldCheckAndRefusal() {
        val high=observation(.8)
        assertEquals(LiveAction.CALL,reserve.decide(high)?.action)
        assertEquals(LiveAction.FOLD,reserve.decide(observation(.1))?.action)
        assertEquals(LiveAction.CHECK,reserve.decide(high.copy(callChips=0,
            view=view.copy(legalActions=setOf(LiveAction.CHECK))))?.action)
        assertNull(reserve.decide(high.copy(equityEvidence=null)))
        assertNull(reserve.decide(high.copy(view=view.copy(frameSequence=23))))
        assertNull(reserve.decide(high.copy(view=view.copy(legalActions=setOf(LiveAction.FOLD)))))
        assertNull(reserve.decide(high.copy(timerRemainingMs=1000)))
    }
    @Test fun validGptCandidateWinsOverReserveAndStaleGptDoesNot() {
        val obs=observation(.8)
        val mailbox=TurnScopedProposalMailbox()
        val strategy=ValidatedPlayerStrategy(reserve,mailbox,{1100L})
        val proposal=PlayerModelProposal(LiveAction.FOLD,"hand","turn",7,22,4,1050,1250)
        assertEquals(LiveAction.CALL,reserve.decide(obs)?.action)
        assertTrue(mailbox.offer(proposal))
        assertEquals(LiveAction.FOLD,strategy.decide(obs)?.action)
        assertTrue(mailbox.offer(proposal.copy(turnId="old")))
        assertEquals(LiveAction.CALL,strategy.decide(obs)?.action)
    }
}
