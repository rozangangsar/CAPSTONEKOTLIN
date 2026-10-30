package com.example.smart_insole_gait_app
import org.junit.Test
import org.junit.Assert.*

class ReplayTest {
    private val header=(listOf("host_synchronized_timestamp_ns","left_valid","right_valid")+listOf("left","right").flatMap { side->(1..8).map { "${side}_fsr$it" } }).joinToString(",")
    @Test fun preservesMissingFootAndChannels() {
        val rows=parseReplay(header+"\n1000000000,true,false,"+(1..16).joinToString(","))
        assertEquals((1..8).toList(),rows.single().leftLive!!.sensorValues)
        assertNull(rows.single().rightLive)
    }
    @Test(expected=IllegalArgumentException::class) fun rejectsNonfinite() {
        parseReplay(header+"\n100,true,true,NaN,"+(2..16).joinToString(","))
    }
    @Test(expected=IllegalArgumentException::class) fun rejectsUnknownFormat() { parseReplay("S1,S2\n1,2") }
}
