package com.example.airemote
import org.junit.Assert.*
import org.junit.Test
class ReplayEditorSequenceTest {
    @Test fun allInRequiresFullRemainingStackAndExplicitBasis() {
        val p=ReplayWagerPreset.ALL_IN
        val first=ReplayEditorSequence.Sample(1,p,90,WagerDisplayBasis.ADDITIONAL)
        val second=first.copy(frame=2)
        fun check(a: ReplayEditorSequence.Sample=first,b: ReplayEditorSequence.Sample=second,stack:Long=90)=
            ReplayEditorSequence.check(p,a,b,90,stack,10)
        assertEquals(ReplayEditorSequence.Status.CONSISTENT,check())
        assertEquals(ReplayEditorSequence.Status.AMOUNT_MISMATCH,check(stack=100))
        assertEquals(ReplayEditorSequence.Status.AMBIGUOUS,check(b=second.copy(amount=91)))
        assertEquals(ReplayEditorSequence.Status.AMBIGUOUS,check(b=first))
        assertEquals(ReplayEditorSequence.Status.UNAVAILABLE,
            check(first.copy(basis=WagerDisplayBasis.UNSPECIFIED),second.copy(basis=WagerDisplayBasis.UNSPECIFIED)))
    }
}
