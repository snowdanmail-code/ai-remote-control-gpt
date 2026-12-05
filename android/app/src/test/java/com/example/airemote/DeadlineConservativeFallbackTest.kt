package com.example.airemote

import org.junit.Assert.*
import org.junit.Test

class DeadlineConservativeFallbackTest {
    @Test fun reserveDoesNotPreemptGptOrBypassSessionGate() {
        val view=VerifiedLiveView(7,22,1000,"hand","fp",true,true,true,true,
            setOf(LiveAction.CHECK,LiveAction.BET))
        val obs=AutonomousObservation(view,"table","hand","turn","lab",1,
            true,true,HandStage.FLOP,5000,100,0,emptyMap())
        val fallback=DeadlineConservativeFallback({1100L},{true})
        assertNull(fallback.decide(obs))
        assertEquals(LiveAction.CHECK,fallback.decide(obs.copy(timerRemainingMs=3000))?.action)
        assertNull(DeadlineConservativeFallback({1100L},{false}).decide(obs.copy(timerRemainingMs=3000)))
        assertNull(fallback.decide(obs.copy(timerRemainingMs=1600)))
        assertNull(fallback.decide(obs.copy(timerRemainingMs=3000,tableHandIndependentlyVerified=false)))
        assertNull(fallback.decide(obs.copy(timerRemainingMs=3000,callChips=10)))
    }
}
