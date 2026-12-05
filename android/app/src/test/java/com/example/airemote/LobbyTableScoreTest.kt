package com.example.airemote
import org.junit.Assert.*
import org.junit.Test
class LobbyTableScoreTest {
    private val a=LobbyTableScore.Row("A",4,6,1,2,80,200,32)
    @Test fun deterministicRankingAndUnknownFields() {
        val b=a.copy(id="B",occupied=5)
        assertEquals("B",LobbyTableScore.rank(listOf(a,b)).first().id)
        assertEquals(LobbyTableScore.rank(listOf(a,b)),LobbyTableScore.rank(listOf(b,a)))
        val result=LobbyTableScore.evaluate(a)
        assertEquals(80L,result.buyIn)
        assertTrue(result.reasons.contains("FLOP_UNKNOWN"))
        assertTrue(result.reasons.contains("PROFILES_UNKNOWN"))
    }
    @Test fun malformedBlindsAndNoVacancyRejected() {
        for (r in listOf(a.copy(sb=2),a.copy(bb=20),a.copy(occupied=6),a.copy(occupied=0)))
            assertNull(LobbyTableScore.evaluate(r).score)
        assertNull(LobbyTableScore.evaluate(a,1).score)
    }
    @Test fun knownStatsOnlyWithEnoughSamples() {
        val passive=LobbyTableScore.Profile(50,45,10,20,100)
        val aggressive=LobbyTableScore.Profile(50,45,30,70,100)
        assertTrue(LobbyTableScore.evaluate(a.copy(profiles=listOf(passive))).score!! >
            LobbyTableScore.evaluate(a.copy(profiles=listOf(aggressive))).score!!)
        assertEquals(LobbyTableScore.evaluate(a).score,
            LobbyTableScore.evaluate(a.copy(profiles=listOf(passive.copy(hands=3)))).score)
    }
    @Test fun rotationRequiresHandsCooldownAndHysteresis() {
        assertEquals(LobbyTableScore.Transition.STAY,LobbyTableScore.rotation(40,80,29,400000,false,false))
        assertEquals(LobbyTableScore.Transition.STAY,LobbyTableScore.rotation(40,80,30,299999,false,false))
        assertEquals(LobbyTableScore.Transition.STAY,LobbyTableScore.rotation(40,54,30,400000,false,false))
        assertEquals(LobbyTableScore.Transition.CONSIDER_SWITCH,LobbyTableScore.rotation(40,55,30,400000,false,false))
        assertEquals(LobbyTableScore.Transition.RECOVER,LobbyTableScore.rotation(null,null,0,0,true,false))
        assertEquals(LobbyTableScore.Transition.WAIT_FOR_EFFECT,LobbyTableScore.rotation(null,null,0,0,true,true))
    }
}
