package com.example.smart_insole_gait_app

import org.junit.Assert.*
import org.junit.Test

class SensorLayoutTest {
    @Test fun physicalRegionsMatchLabelsInsteadOfPacketPairs() {
        val detector = ContactStateDetector(SensorThresholdProfile.defaults(8))
        fun state(vararg indices: Int): ContactState {
            detector.updateProfile(SensorThresholdProfile.defaults(8))
            return detector.detect(List(8) { if (it in indices) 500.0 else 0.0 })
        }
        assertEquals(ContactState.HEEL_ONLY, state(0))
        assertEquals(setOf(1,3,7), SensorLayout.midfoot)
        assertEquals(setOf(2,4,5,6), SensorLayout.forefoot)
        // The eight-channel algorithm needs a full group for a front contact.
        for (index in listOf(2,4,5)) {
            assertEquals(ContactState.OTHER_CONTACT,state(index))
            assertEquals(ContactState.HEEL_ONLY,state(0,index))
        }
        assertEquals(ContactState.FOREFOOT_ONLY, state(2,4,5))
        assertEquals(ContactState.FOOT_FLAT, state(0,2,4,5))
        val right = ContactStateDetector(SensorThresholdProfile.defaults(8),InsoleSide.RIGHT)
        assertEquals(ContactState.FOOT_FLAT,right.detect(List(8) { if (it in setOf(0,2,4)) 500.0 else 0.0 }))
        assertEquals((0..7).toList(), SensorLayout.positions.map { it.index })
        assertEquals("0x2A CH3", SensorLayout.source(InsoleSide.LEFT,0))
        assertEquals("0x2B CH0", SensorLayout.source(InsoleSide.RIGHT,0))
        assertEquals("0x2B CH0", SensorLayout.source(InsoleSide.LEFT,7))
        assertEquals("0x2A CH3", SensorLayout.source(InsoleSide.RIGHT,7))
    }

    @Test fun aSingleFreshSideCanBeDisplayedAndStaleSamplesAreHidden() {
        val packet = RawSensorPacket("right", InsoleSide.RIGHT, 1, 100, List(8) { it }, emptyList(), 1000)
        assertSame(packet, liveValues(packet, 1100, 750))
        assertNull(liveValues(packet, 2000, 750))
        assertNull(liveValues(null, 1100, 750))
        assertNotNull(liveValues(packet.copy(sensorDataValid = false, sensorValidMask = 240), 1100, 750))
        assertTrue(DualInsoleSynchronizer().accept(packet.copy(sensorDataValid = false)).isEmpty())
    }
}
