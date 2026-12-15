package com.example.smart_insole_gait_app

import org.junit.Assert.*
import org.junit.Test

class PressureRevisionTest {
    private fun walking(n:Int) = List(n) { i ->
        PressureSample(i*20_000_000L, List(16) { c ->
            if (((i%50)<25) == (c<8)) 800f else 100f
        })
    }

    @Test fun repeatedFramesCountOnlyOnce() {
        val sample=walking(500)
        assertEquals("too_short",selectPressureRecording(sample.take(499)).quality.reason)
        val valid=selectPressureRecording(sample)
        assertEquals(17,valid.windows.size)
        assertEquals(500,valid.quality.observedMotionFrames)
        assertEquals("ok",valid.quality.reason)
        val missing=sample.mapIndexed { i,x -> if (i==120) PressureSample(x.timestampNs,null) else x }
        val q=selectPressureRecording(missing).quality
        assertEquals(1,q.repairedFrames)
        assertEquals(499,q.observedMotionFrames)
        assertFalse(q.accepted)
    }

    @Test fun standingAndMissingFootCannotProduceLabels() {
        val sample=walking(750)
        val still=sample.map { PressureSample(it.timestampNs,List(16){700f}) }
        assertEquals("no_motion",selectPressureRecording(still).quality.reason)
        val invalid=sample.map { PressureSample(it.timestampNs,null) }
        assertEquals("no_bilateral",selectPressureRecording(invalid).quality.reason)
        val irregular=sample.mapIndexed { i,x -> if (i>300) x.copy(timestampNs=x.timestampNs+20_000_000_000L) else x }
        assertEquals("coverage",selectPressureRecording(irregular).quality.reason)
    }

    @Test fun eventsUseObservedContactsWithoutInventingHeelStrike() {
        val s=GaitFsm()
        var t=0L
        fun hold(state:ContactState) = List(5) { t+=20_000_000; s.update(state,t) }.filterNotNull()
        assertTrue(hold(ContactState.AIR).isEmpty())
        assertEquals(listOf(GaitEvent.IC_FLAT),hold(ContactState.FOOT_FLAT))
        assertEquals(listOf(GaitEvent.HER),hold(ContactState.FOREFOOT_ONLY))
        assertEquals(listOf(GaitEvent.TOF),hold(ContactState.AIR))
        assertEquals(listOf(GaitEvent.IC_FRONT),hold(ContactState.FOREFOOT_ONLY))
        assertEquals(listOf(GaitEvent.TOF),hold(ContactState.AIR))
        assertEquals(listOf(GaitEvent.HES),hold(ContactState.HEEL_ONLY))
        assertEquals(listOf(GaitEvent.HER_WITHOUT_FOF),hold(ContactState.FOREFOOT_ONLY))
    }

    @Test fun cyclesAreNotAutomaticallyComplete() {
        val s=GaitCycleSegmenter(InsoleSide.LEFT)
        assertNull(s.accept(0,ContactState.FOOT_FLAT,GaitEvent.IC_FLAT))
        val c=s.accept(900_000_000L,ContactState.HEEL_ONLY,GaitEvent.HES)!!
        assertEquals(0.0,c.quality,0.0)
        assertNull(s.accept(6_000_000_000L,ContactState.HEEL_ONLY,GaitEvent.HES))
        assertTrue(s.rejected)
        assertNull(s.accept(6_100_000_000L,ContactState.HEEL_ONLY,GaitEvent.HES))
        assertTrue(s.rejected)
    }
}
