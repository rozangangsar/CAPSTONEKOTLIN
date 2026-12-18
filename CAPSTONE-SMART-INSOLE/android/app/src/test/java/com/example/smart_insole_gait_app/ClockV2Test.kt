package com.example.smart_insole_gait_app

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class ClockV2Test {
    @Test fun mappedFramesStayOrderedAcrossClockCorrection() {
        val s = DualInsoleSynchronizer(requireReply = true)
        fun tick(n: Int) = InsoleSide.values().flatMap { side ->
            s.accept(RawSensorPacket(side.name,side,n.toLong(),n*20_000L,
                List(8){123},emptyList(),1_005_000_000L+n*20_000_000L))
        }
        repeat(30) { assertTrue(tick(it).isEmpty()) }
        for (side in InsoleSide.values())
            s.syncReply(side,BleProtocol.ClockReply(1,600000,600000),1_595_000_000,1_605_000_000)
        val frames=(30..39).flatMap(::tick)
        assertEquals(10, frames.size)
        s.syncReply(InsoleSide.LEFT,BleProtocol.ClockReply(2,800000,800000),1_794_000_000,1_796_000_000)
        val both=frames+(40..50).flatMap(::tick)
        assertTrue(both.size>=19)
        assertTrue(both.zipWithNext().all { (a,b) -> b.timestampNs > a.timestampNs })
    }

    @Test fun wireVersionsAndProcessingTime() {
        assertArrayEquals(byteArrayOf(1,2,52,18), BleProtocol.syncRequest(0x1234))
        val bytes = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
            .put(2).put(2).putShort((-1).toShort()).putLong(904000).putLong(905000).array()
        val reply = checkNotNull(BleProtocol.decodeSyncResponse(bytes))
        assertEquals(65535, reply.id)
        val clock = DeviceClockModel()
        clock.syncReply(reply, 1000000000L, 1009000000L)
        assertEquals(8000000L,clock.selectedRttNs!!)
        assertEquals(1030000000L,clock.map(930000))
        assertNull(BleProtocol.decodeSyncResponse(bytes.copyOf(12)))
        bytes[1]=1
        assertNull(BleProtocol.decodeSyncResponse(bytes))
        assertNull(BleProtocol.decodeSyncResponse(bytes.copyOf(12))!!.receivedUs)
    }

    @Test fun lowestRttExpiresAndPoorSyncDoesNotBecomePassive() {
        val c=DeviceClockModel()
        c.syncReply(BleProtocol.ClockReply(1,1000,1000),5000000,7000000)
        c.syncReply(BleProtocol.ClockReply(2,2001000,2001000),2010000000,2020000000)
        assertEquals(6000000L,c.map(1000))
        assertTrue(c.canMapAt(20007000000L))
        assertEquals(15000000L,c.map(1000))
        assertFalse(c.canMapAt(22020000000L))
        repeat(40) { c.add(1L+it,500000L+1000L*it) }
        assertFalse(c.stable)
        c.syncReply(BleProtocol.ClockReply(3,23000000,23000000),23000000000L,23021000000L)
        assertFalse(c.stable)
        c.syncReply(BleProtocol.ClockReply(4,24000000,24000000),24000000000L,24020000000L)
        assertTrue(c.stable)
    }

    @Test fun invalidExchangeIsIgnoredAndSidesAreIndependent() {
        val sync=DualInsoleSynchronizer()
        sync.syncReply(InsoleSide.LEFT,BleProtocol.ClockReply(1,100,200),0,500)
        assertNull(sync.leftClock.selectedRttNs)
        sync.syncReply(InsoleSide.LEFT,BleProtocol.ClockReply(2,10,10),10000,12000)
        sync.syncReply(InsoleSide.RIGHT,BleProtocol.ClockReply(2,5,5),10000,12000)
        assertEquals(11000L,sync.leftClock.map(10))
        assertEquals(11000L,sync.rightClock.map(5))
        sync.leftClock.reset()
        assertNull(sync.leftClock.selectedRttNs)
        assertTrue(sync.rightClock.stable)
    }
}
