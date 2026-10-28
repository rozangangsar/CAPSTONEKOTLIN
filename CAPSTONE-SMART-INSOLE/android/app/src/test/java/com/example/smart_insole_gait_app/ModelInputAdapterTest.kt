package com.example.smart_insole_gait_app
import org.junit.Assert.*
import org.junit.Test

class ModelInputAdapterTest {
    @Test fun adapterPreservesTwoSecondWindowEndpointsAndChannelOrder() {
        val samples=List(60) { t -> List(28) { c -> t.toFloat()+c*1000 } }
        val out=adaptModelWindow(samples,200)
        assertEquals(200,out.size)
        assertEquals(samples.first(),out.first())
        assertEquals(samples.last(),out.last())
        assertEquals(1014.824f,out[50][1],.001f)
    }
    @Test fun futureNative30ModelNeedsNoAdapter() {
        val samples=List(60) { listOf(1f,2f) }
        assertSame(samples,adaptModelWindow(samples,60))
    }
}
