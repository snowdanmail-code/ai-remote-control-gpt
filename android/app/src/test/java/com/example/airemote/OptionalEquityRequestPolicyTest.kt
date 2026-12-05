package com.example.airemote
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class OptionalEquityRequestPolicyTest {
    @Test fun missingRosterOrExpiredWaitDoesNotBlockRequest() {
        val send = OptionalEquityRequestPolicy.Result.SEND_UNAVAILABLE
        assertEquals(send,OptionalEquityRequestPolicy.decide(false,null,0,9000))
        assertEquals(send,OptionalEquityRequestPolicy.decide(false,2,180,9000))
        assertEquals(send,OptionalEquityRequestPolicy.decide(false,2,10,3000))
        assertEquals(OptionalEquityRequestPolicy.Result.WAIT,
            OptionalEquityRequestPolicy.decide(false,2,10,9000))
        assertEquals(OptionalEquityRequestPolicy.Result.SEND_ESTIMATE,
            OptionalEquityRequestPolicy.decide(true,2,10,9000))
    }
    @Test fun compactPromptExplicitlyMarksMissingEquityAndUnknownRoster() {
        val cards=VerifiedDecisionCards(listOf("Ah","Kd"),emptyList())
        val view=VerifiedLiveView(5,21,1500,"hand","fp",true,true,true,true,setOf(LiveAction.CHECK))
        val obs=AutonomousObservation(view,"table","hand","turn","lab",7,true,true,
            HandStage.PREFLOP,7000,400,0,emptyMap(),independentlyMatchedCards=cards,
            screenDerived=true,screenEquityReason="INCOMPLETE_OR_UNSTABLE_ROSTER")
        val stable=StableCardReading(1400,5,14,cards.hole,cards.board,.99)
        fun q(value: AutonomousObservation)=JSONObject(requireNotNull(
            T043GptDecisionContract.buildPrompt(value,stable,2000)).substringAfter('\n')).getJSONArray("q")
        assertEquals("unavailable",q(obs).getString(3))
        assertTrue(q(obs).isNull(7))
        assertEquals(3,q(obs.copy(screenActiveOpponents=3)).getInt(7))
    }
}
