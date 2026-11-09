package com.example.smart_insole_gait_app

import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream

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

    @Test fun realSessionsAndCnnMatchPythonWithoutImu() {
        DataInputStream(javaClass.getResourceAsStream("/pressure16-parity.bin")!!).use { input ->
            val conv=Array(8){Array(16){DoubleArray(5){input.readDouble()}}}
            val bias=DoubleArray(8){input.readDouble()}
            val dense=Array(2){DoubleArray(32){input.readDouble()}}
            val denseBias=DoubleArray(2){input.readDouble()}
            val model=PressureCnn("test",.5,2000.0,conv,bias,dense,denseBias)
            repeat(2){session->
                val rows=List(input.readInt()) {
                    val time=input.readLong()
                    val values=List(16){input.readFloat()}
                    PressureSample(time,values.takeIf { it.all(Float::isFinite) })
                }
                val expected=List(input.readInt()){input.readDouble()}
                val repaired=repairPressureGaps(rows)
                val windows=pressureWindows(repaired)
                assertEquals(expected.size,windows.size)
                windows.forEachIndexed { i,window ->
                    val values=window.map { it.values!! }
                    val actual=model.predict(values)
                    assertEquals(expected[i],actual,1e-5)
                    assertEquals(actual,model.predict(values.map { row->row.map { it+250f } }),1e-5)
                }
                println("Session $session: ${windows.size} windows, mean p=${expected.average()}")
                for(side in InsoleSide.values()){
                    val gait=AdaptivePressureGait(side)
                    val events=mutableListOf<GaitEvent>()
                    for(sample in repaired){
                        val values=sample.values?.let { if(side==InsoleSide.LEFT)it.take(8) else it.drop(8) }?.map(Float::toDouble)
                        gait.process(sample.timestampNs,values).event?.let(events::add)
                    }
                    println("Session $session $side FSM: ${events.groupingBy { it }.eachCount()}")
                }
            }
            assertEquals(-1,input.read())
        }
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
