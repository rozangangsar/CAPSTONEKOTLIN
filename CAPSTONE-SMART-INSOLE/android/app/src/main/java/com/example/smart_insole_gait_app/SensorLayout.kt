package com.example.smart_insole_gait_app

data class SensorPosition(val index: Int, val channel: String, val location: String, val x: Float, val y: Float)

// Packet order remains A CH0..3, B CH0..3; positions follow the physical labels.
object SensorLayout {
    val positions = listOf(
        SensorPosition(0, "0x2A CH0", "Heel", .50f, .89f),
        SensorPosition(1, "0x2A CH1", "Midfoot centre", .59f, .59f),
        SensorPosition(2, "0x2A CH2", "Forefoot lateral tip", .31f, .21f),
        SensorPosition(3, "0x2A CH3", "Midfoot near heel", .40f, .73f),
        SensorPosition(4, "0x2B CH0", "Forefoot medial base", .69f, .31f),
        SensorPosition(5, "0x2B CH1", "Forefoot medial tip", .63f, .09f),
        SensorPosition(6, "0x2B CH2", "Forefoot lateral base", .30f, .36f),
        SensorPosition(7, "0x2B CH3", "Midfoot near forefoot", .39f, .48f),
    )
    val heel = setOf(0)
    val midfoot = setOf(3, 1, 7)
    val forefoot = setOf(2, 4, 5, 6)
}

data class LiveSensorPoint(val timestampNs: Long, val values: List<Int>, val filtered: List<Double?> = emptyList())

fun liveValues(packet: RawSensorPacket?, nowNs: Long, staleAfterNs: Long): RawSensorPacket? =
    packet?.takeIf { nowNs - it.androidReceiveTimestampNs in 0..staleAfterNs }
