package com.example.smart_insole_gait_app

import org.junit.Assert.*
import org.junit.Test
import java.io.StringReader
import kotlin.math.*

class RecordedWindowsTest {
    private fun channels(index:Int)=buildList {
        repeat(2) { side -> val pressure=(100+800*max(0.0,sin(index/30.0*2*PI+side*PI))).toFloat()
            addAll(List(8){pressure});addAll(listOf(0f,0f,16384f,0f,0f,0f)) }
    }
    @Test fun csvSupportsQuotedCommasNewlinesAndEscapes() {
        val rows=csvRows(StringReader("a,b,c\r\n1,\"two,three\",\"line\nnext\"\r\n2,\"a\"\"b\",x\n")).toList()
        assertEquals(listOf("1","two,three","line\nnext"),rows[1])
        assertEquals("a\"b",rows[2][1])
        assertThrows(IllegalArgumentException::class.java) { csvRows(StringReader("a,\"unfinished")).toList() }
    }
    @Test fun windowsHave60SamplesAnd15SampleStrideAndStopOnMissingSide() {
        val builder=RecordedWindows();val ends=mutableListOf<Int>()
        repeat(240) { index ->
            builder.accept(index*33_333_333L,channels(index))?.let { window ->
                assertEquals(60,window.size);assertTrue(window.all { it.size==28 });ends+=index
            }
        }
        assertTrue(ends.size>1)
        assertTrue(ends.zipWithNext().all { (a,b)->b-a==15 })
        assertNull(builder.accept(240*33_333_333L,null))
        assertNull(builder.accept(241*33_333_333L,channels(241)))
        assertNull(builder.accept(400*33_333_333L,channels(400)))
    }
    @Test fun standingNeverProducesNormalPredictionWindow() {
        val builder=RecordedWindows()
        repeat(300) { assertNull(builder.accept(it*33_333_333L,List(28){0f})) }
        assertNull(builder.accept(301*33_333_333L,List(27){0f}))
        assertNull(builder.accept(302*33_333_333L,List(28){Float.NaN}))
    }
}
