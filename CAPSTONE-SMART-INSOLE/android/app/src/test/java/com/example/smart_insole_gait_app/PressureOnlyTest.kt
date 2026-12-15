package com.example.smart_insole_gait_app

import org.junit.Assert.*
import org.junit.Test


class PressureOnlyTest {
    @Test fun gapRepairPreservesMissingLongGapsAndRejectsExcessRepairs() {
        val samples=(0..109).map { PressureSample(it*20_000_000L,List(16){c->(it+c).toFloat()}) }
        val short=samples.mapIndexed { i,s -> if(i in 3..6)s.copy(values=null) else s }
        val repaired=repairPressureGaps(short)
        assertEquals(4,repaired.count { it.repaired })
        assertEquals(samples[4].values,repaired[4].values)
        val long=samples.mapIndexed { i,s -> if(i in 3..7)s.copy(values=null) else s }
        assertNull(repairPressureGaps(long)[4].values)
        assertTrue(pressureWindows(repairPressureGaps(long)).isEmpty())
        assertTrue(pressureWindows(samples.mapIndexed { i,s -> s.copy(repaired=i<11) }).isEmpty())
    }

    @Test fun realPressureNetworkIsOffsetInvariantWithoutImu() {
        val conv=Array(8) { f -> Array(15) { c -> DoubleArray(5) { k -> (1+(c+f+k)%7)/50.0 } } }
        val dense=Array(2) { j -> DoubleArray(32) { i -> (j-i%3)/35.0 } }
        val model=PressureCnn("test",.5,conv,DoubleArray(8),dense,doubleArrayOf(0.0,.1),"TEST")
        val samples=List(100) { t -> List(16) { c -> (100+(17*t+c)%251).toFloat() } }
        val p=model.predict(samples)
        assertTrue(p in 0.0..1.0)
        assertEquals(p,model.predict(samples.map { row->row.map { it+250f } }),1e-8)
        assertEquals(p,model.predict(samples.map { row->row.mapIndexed { i,x->if(i==13)0f else x } }),1e-8)
    }

    @Test fun adaptiveContactsIgnoreConstantOffsetAndResetAcrossGap() {
        val original=AdaptivePressureGait(InsoleSide.LEFT)
        val shifted=AdaptivePressureGait(InsoleSide.LEFT)
        val states=listOf(ContactState.AIR,ContactState.HEEL_ONLY,ContactState.FOOT_FLAT,ContactState.FOREFOOT_ONLY)
        val events=mutableListOf<GaitEvent>()
        repeat(800){i->
            val phase=states[(i/20)%4]
            val values=List(8){c-> if(c==0 && phase in listOf(ContactState.HEEL_ONLY,ContactState.FOOT_FLAT) || c in SensorLayout.forefoot && phase in listOf(ContactState.FOOT_FLAT,ContactState.FOREFOOT_ONLY))500.0 else 0.0 }
            val a=original.process(i*20_000_000L,values)
            val b=shifted.process(i*20_000_000L,values.map { it+450 })
            if(i>200){assertEquals(a.state,b.state);assertEquals(a.event,b.event)}
            a.event?.let(events::add)
        }
        assertTrue(events.containsAll(listOf(GaitEvent.HES,GaitEvent.FOF,GaitEvent.HER,GaitEvent.TOF)))
        assertNull(original.process(20_000_000_000L,null).event)
    }
}
