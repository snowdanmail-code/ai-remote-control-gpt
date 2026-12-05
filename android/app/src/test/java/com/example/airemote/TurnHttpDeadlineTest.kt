package com.example.airemote
import org.junit.Assert.*
import org.junit.Test
import java.io.InterruptedIOException

class TurnHttpDeadlineTest {
    @Test fun absoluteBudgetAndContextCancellation() {
        assertEquals(3400L,TurnHttpDeadline.end(1000,4000))
        assertEquals(6000L,TurnHttpDeadline.end(1000,20000))
        assertNull(TurnHttpDeadline.end(1000,1600))
        var now=1000L
        var valid=true
        var calls=0
        val d=TurnHttpDeadline(3400,{now},{valid})
        d.attach { calls++ }
        assertEquals(2400,d.remainingMs())
        now=2000
        assertEquals(1400,d.remainingMs())
        valid=false
        try { d.remainingMs(); fail("expired request") } catch (_: InterruptedIOException) {}
        assertEquals(1,calls)
        d.cancel(); assertEquals(1,calls)
    }
    @Test fun expiryAbortsRegisteredTransportOnce() {
        var now=1000L
        var calls=0
        val d=TurnHttpDeadline(1100,{now},{true})
        d.attach { calls++ }
        now=1100
        try { d.remainingMs(); fail("expired") } catch (_: InterruptedIOException) {}
        assertEquals(1,calls)
    }
}
