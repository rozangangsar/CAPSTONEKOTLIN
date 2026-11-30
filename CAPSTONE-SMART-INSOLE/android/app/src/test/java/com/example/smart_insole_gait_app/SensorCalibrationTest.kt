package com.example.smart_insole_gait_app

import org.junit.Assert.*
import org.junit.Test

class SensorCalibrationTest {
    @Test fun pressureOnlyCalibrationKeepsRawAndZeroesIdleDisplay() {
        val engine=SensorCalibration(imuEnabled=false)
        capture(engine,CalibrationKind.PRESSURE)
        val drifted=packet(6).copy(sensorValues=List(8){50})
        val output=engine.observe(drifted)
        assertEquals(List(8){50},drifted.sensorValues)
        assertEquals(List(8){-50.0},output.response)
        assertTrue(output.filtered.all { it==0.0 })
        assertThrows(IllegalArgumentException::class.java) { engine.begin(CalibrationKind.IMU,listOf(packet(7)),packet(7).androidReceiveTimestampNs) }
    }

    private fun packet(index:Int=0,side:InsoleSide=InsoleSide.LEFT)=RawSensorPacket("insole-${side.name}",side,index.toLong(),index*20_000L,
        List(8){100},listOf(100,-200,16384,12,-7,3),1_000_000_000L+index*20_000_000L)
    private fun capture(engine:SensorCalibration,kind:CalibrationKind,start:Int=0) {
        engine.begin(kind,listOf(packet(start)),packet(start).androidReceiveTimestampNs,100_000_000)
        repeat(6) { engine.observe(packet(start+it)) }
    }
    @Test fun tareAndGyroPreserveOriginalAndGravity() {
        val engine=SensorCalibration(imuEnabled=true)
        capture(engine,CalibrationKind.PRESSURE)
        capture(engine,CalibrationKind.IMU,6)
        val original=packet(12)
        val derived=engine.observe(original)
        assertEquals(List(8){0.0},derived.response)
        assertEquals(listOf(100.0,-200.0,16384.0,0.0,0.0,0.0),derived.correctedImu)
        assertEquals(listOf(100,-200,16384,12,-7,3),original.imuValues)
        assertEquals(List(8){100},original.sensorValues)
    }
    @Test fun failedRecalibrationKeepsOldProfileAndReconnectInvalidates() {
        val engine=SensorCalibration(imuEnabled=true);capture(engine,CalibrationKind.PRESSURE)
        val old=engine.snapshot(packet(4).androidReceiveTimestampNs).pressure
        engine.begin(CalibrationKind.PRESSURE,listOf(packet(4)),packet(4).androidReceiveTimestampNs)
        engine.observe(packet(5).copy(sensorDataValid=false,sensorValidMask=0))
        assertEquals(old,engine.snapshot(packet(5).androidReceiveTimestampNs).pressure)
        engine.invalidate(InsoleSide.LEFT)
        assertTrue(engine.snapshot(packet(5).androidReceiveTimestampNs).pressure.isEmpty())
    }
    @Test fun rejectMotionMissingImuAndExpiredSamples() {
        val engine=SensorCalibration(imuEnabled=true)
        engine.begin(CalibrationKind.IMU,listOf(packet()),packet().androidReceiveTimestampNs,100_000_000)
        repeat(6) { engine.observe(packet(it).copy(imuValues=listOf(it*1000,0,16384,it*150,0,0))) }
        assertTrue(engine.snapshot(packet(5).androidReceiveTimestampNs).imu.isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            engine.begin(CalibrationKind.IMU,listOf(packet().copy(imuValues=emptyList())),packet().androidReceiveTimestampNs)
        }
        engine.begin(CalibrationKind.PRESSURE,listOf(packet()),packet().androidReceiveTimestampNs)
        assertNull(engine.snapshot(packet().androidReceiveTimestampNs+600_000_000).active)
    }
    @Test fun invalidChannelDoesNotBecomeProcessedZero() {
        val result=SensorCalibration(imuEnabled=true).observe(packet().copy(sensorDataValid=false,sensorValidMask=240))
        assertTrue(result.filtered.take(4).all { it==null })
        assertTrue(result.filtered.drop(4).all { it==100.0 })
    }
}
