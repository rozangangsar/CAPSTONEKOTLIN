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
        for (mid in listOf(1, 3, 7)) assertEquals(ContactState.HEEL_MID, state(0, mid))
        for (front in listOf(2, 4, 5, 6)) {
            assertEquals(ContactState.FOREFOOT_ONLY, state(front))
            assertEquals(ContactState.FOOT_FLAT, state(0, front))
        }
        assertEquals((0..7).toList(), SensorLayout.positions.map { it.index })
        assertEquals("0x2A CH3", SensorLayout.positions[7].channel)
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
