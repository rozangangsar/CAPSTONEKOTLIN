package com.example.smart_insole_gait_app

import org.junit.Assert.assertEquals
import org.junit.Test

class ActivityDetectorTest {
    private val detector = ActivityDetector(ActivityDetectionConfig(
        windowNs = 100_000_000,
        walkingStableNs = 30_000_000,
        stoppedStableNs = 100_000_000,
        leftMinimumPressureRange = 50.0,
        rightMinimumPressureRange = 50.0,
        stoppedPressureRange = 10.0,
        leftSensorIndices = setOf(0),
        rightSensorIndices = setOf(0),
    ))

    @Test fun standingWalkingAndStoppedAreSeparated() {
        detector.start()
        var time = 0L
        repeat(20) { detector.accept(frame(time, 100.0, 100.0)); time += 10_000_000 }
        assertEquals(ActivityState.WAITING_FOR_WALKING, detector.state)

        repeat(30) { index -> detector.accept(frame(time, if (index % 4 < 2) 0.0 else 200.0, if ((index + 2) % 4 < 2) 0.0 else 200.0)); time += 10_000_000 }
        assertEquals(ActivityState.WALKING, detector.state)

        repeat(35) { detector.accept(frame(time, 120.0, 120.0)); time += 10_000_000 }
        assertEquals(ActivityState.WALKING_STOPPED, detector.state)
    }

    private fun frame(time: Long, left: Double, right: Double) = SynchronizedFrame(
        time,
        MappedSensorSample(packet(InsoleSide.LEFT, time), time, listOf(left)),
        MappedSensorSample(packet(InsoleSide.RIGHT, time), time, listOf(right)),
        leftValid = true, rightValid = true, synchronizationErrorMs = 0.0,
    )

    private fun packet(side: InsoleSide, time: Long) = RawSensorPacket(side.name, side, time / 10_000_000, time / 1000, listOf(0), emptyList(), time)
}
