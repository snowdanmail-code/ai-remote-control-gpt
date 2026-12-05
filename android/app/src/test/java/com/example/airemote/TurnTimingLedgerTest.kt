package com.example.airemote
import org.junit.Assert.*
import org.junit.Test
class TurnTimingLedgerTest {
    @Test fun recordsFirstValuesAcrossFramesWithoutInventingMissingStages() {
        val l = TurnTimingLedger()
        val k = TurnTimingKey(7,3,"h","t")
        l.ocr(7,10,100,150); l.verified(k,10,100,170)
        l.mark(k,TurnTimingStage.REQUEST,200)
        l.mark(k,TurnTimingStage.FIRST_BYTE,240)
        l.mark(k,TurnTimingStage.RESPONSE,260)
        l.ocr(7,11,280,300); l.verified(k,11,280,310)
        l.dispatch(7,11,330); l.mark(k,TurnTimingStage.EFFECT,400)
        val s = l.snapshot()!!
        assertEquals(50L,s.milliseconds(TurnTimingStage.CAPTURE,TurnTimingStage.OCR))
        assertEquals(40L,s.milliseconds(TurnTimingStage.REQUEST,TurnTimingStage.FIRST_BYTE))
        assertEquals(70L,s.milliseconds(TurnTimingStage.DISPATCH,TurnTimingStage.EFFECT))
        assertEquals(8,s.times.size)
        l.reset(); assertNull(l.snapshot())
    }
    @Test fun missingAndWrongFrameRemainUnknown() {
        val l = TurnTimingLedger(); val k = TurnTimingKey(7,3,"h","t")
        l.verified(k,10,100,170); l.dispatch(8,10,200)
        l.mark(k,TurnTimingStage.RESPONSE,90)
        assertNull(l.snapshot()!!.times[TurnTimingStage.DISPATCH])
        assertNull(l.snapshot()!!.times[TurnTimingStage.RESPONSE])
        assertNull(l.snapshot()!!.milliseconds(TurnTimingStage.CAPTURE,TurnTimingStage.OCR))
    }
}
