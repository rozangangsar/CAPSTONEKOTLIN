package com.example.smart_insole_gait_app

data class SensorPosition(val index: Int, val channel: String, val location: String, val x: Float, val y: Float)

// The firmware maps two different FDC routings to the same anatomical order.
object SensorLayout {
    fun source(side: InsoleSide, index: Int): String {
        require(index in 0..7)
        val address = if ((index < 4) == (side == InsoleSide.LEFT)) "0x2A" else "0x2B"
        val pin = if (side == InsoleSide.LEFT) 3 - index%4 else index%4
        return "$address CH$pin"
    }
    val positions = listOf(
        SensorPosition(0, "Kanal 1", "Heel", .50f, .89f),
        SensorPosition(1, "Kanal 2", "Midfoot centre", .59f, .59f),
        SensorPosition(2, "Kanal 3", "Forefoot lateral tip", .31f, .21f),
        SensorPosition(3, "Kanal 4", "Midfoot near heel", .40f, .73f),
        SensorPosition(4, "Kanal 5", "Forefoot medial base", .69f, .31f),
        SensorPosition(5, "Kanal 6", "Forefoot medial tip", .63f, .09f),
        SensorPosition(6, "Kanal 7", "Forefoot lateral base", .30f, .36f),
        SensorPosition(7, "Kanal 8", "Midfoot near forefoot", .39f, .48f),
    )
    val heel = setOf(0)
    val midfoot = setOf(3, 1, 7)
    val forefoot = setOf(2, 4, 5, 6)
}

data class LiveSensorPoint(val timestampNs: Long, val values: List<Int>, val filtered: List<Double?> = emptyList())

fun liveValues(packet: RawSensorPacket?, nowNs: Long, staleAfterNs: Long): RawSensorPacket? =
    packet?.takeIf { nowNs - it.androidReceiveTimestampNs in 0..staleAfterNs }
