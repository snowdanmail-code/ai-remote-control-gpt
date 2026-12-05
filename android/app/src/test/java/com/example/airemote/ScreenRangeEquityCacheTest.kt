package com.example.airemote
import java.util.concurrent.Executor
import org.junit.Assert.*
import org.junit.Test

class ScreenRangeEquityCacheTest {
    private val cards=VerifiedDecisionCards(listOf("As","Ah"),listOf("2c","3d","7s"))
    private fun obs(frame:Long=22,hand:String="hand",pot:Long=100,window:Long=3)=
        AutonomousObservation(VerifiedLiveView(7,frame,1000,hand,"fp",true,true,true,true,
            setOf(LiveAction.CHECK)),"table",hand,"turn","lab",window,true,true,
            HandStage.FLOP,5000,pot,0,emptyMap(),independentlyMatchedCards=cards,
            screenDerived=true,screenHeroSeat=0)
    @Test fun prewarmRebindsOnlyVerifiedSameScopeAndDiscardsOldWork() {
        val tasks=java.util.ArrayDeque<Runnable>()
        val cache=ScreenRangeEquityCache(Executor { tasks.add(it) }) { s,k ->
            RangeMonteCarloEquity.compute(k,s.cards.hole.map(PokerCard::parse),
                s.cards.board.map(PokerCard::parse),List(s.opponents.size){null},
                samples=220,clockNanos={0L})
        }
        val scope=ScreenEquityScope("table","hand",7,3,"lab",cards,0,setOf(1,2))
        cache.warm(scope,21)
        assertNull(cache.offer(obs(),setOf(1,2)))
        tasks.remove().run()
        val a=cache.offer(obs(),setOf(1,2))!!
        assertTrue(a.matches(obs()))
        val newer=obs(frame=23,pot=200).copy(turnId="next")
        assertTrue(cache.offer(newer,setOf(1,2))!!.matches(newer))
        assertNull(cache.offer(obs(window=4),setOf(1,2)))
        cache.reset()
        tasks.remove().run()
        assertNull(cache.offer(obs(),setOf(1,2)))
        tasks.remove().run()
        assertNotNull(cache.offer(obs(),setOf(1,2)))
        assertNull(cache.offer(obs(),setOf(1)))
    }
    @Test fun incompleteSeatMapIsNotACompleteRoster() {
        val backs=mapOf(1 to true,2 to false,3 to true,4 to false,5 to false)
        assertEquals(setOf(1,3),completeScreenOpponentSet(0,backs,emptyMap()))
        assertNull(completeScreenOpponentSet(0,backs-5,emptyMap()))
        assertNull(completeScreenOpponentSet(null,backs,emptyMap()))
        assertNull(completeScreenOpponentSet(0,backs,mapOf(1 to SeatCueAction.FOLD)))
        assertNull(completeScreenOpponentSet(0,backs,mapOf(2 to SeatCueAction.ALL_IN)))
    }
}
