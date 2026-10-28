package com.example.smart_insole_gait_app

import org.junit.Assert.assertTrue
import org.junit.Test

class SynchronizationTest {
    @Test fun twoDriftingStreamsRecoverAfterLossAndRestart() {
        val synchronizer = DualInsoleSynchronizer(SyncConfig(minClockSamples = 12, goodResidualMs = 5.0))
        val frames = mutableListOf<SynchronizedFrame>()
        val baseNs = 5_000_000_000L
        for (index in 0 until 500) {
            val epochIndex = if (index < 260) index else index - 260
            val trueNs = baseNs + index * 33_333_333L
            val leftUs = (epochIndex * 33_333.333 / 1.000025).toLong()
            val rightUs = (epochIndex * 33_333.333 / 0.999960).toLong()
            val leftJitter = (index % 7) * 120_000L
            val rightJitter = (index % 5) * 180_000L
            if (index % 47 != 0) frames += synchronizer.accept(packet(InsoleSide.LEFT, epochIndex.toLong(), leftUs, trueNs + 3_000_000L + leftJitter))
            if (index % 53 != 0) frames += synchronizer.accept(packet(InsoleSide.RIGHT, epochIndex.toLong(), rightUs, trueNs + 5_000_000L + rightJitter))
        }
        assertTrue(frames.size > 250)
        assertTrue(frames.takeLast(100).count { it.valid } > 80)
        assertTrue(synchronizer.quality(baseNs + 499 * 33_333_333L + 6_000_000L) in setOf(SyncQuality.GOOD, SyncQuality.DEGRADED))
        assertTrue(kotlin.math.abs(synchronizer.leftClock.driftPpm - 25.0) < 100.0)
        assertTrue(kotlin.math.abs(synchronizer.rightClock.driftPpm + 40.0) < 100.0)
    }

    private fun packet(side: InsoleSide, sequence: Long, deviceUs: Long, receiveNs: Long) = RawSensorPacket(
        deviceId = side.name,
        side = side,
        sequence = sequence,
        deviceTimestampUs = deviceUs,
        sensorValues = listOf(0, 100, 200, 300),
        imuValues = emptyList(),
        androidReceiveTimestampNs = receiveNs,
    )
}
