package com.example.smart_insole_gait_app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BleProtocolTest {
    @Test fun decodesVersionedPacketAndRejectsBadCrc() {
        val bytes = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(BleProtocol.MAGIC.toShort()).put(1).put(0).put(0).put(4)
            .putShort(30).putInt(42).putLong(123_456).putShort(10).putShort(20).putShort(30).putShort(40)
            .putShort(0).array()
        ByteBuffer.wrap(bytes, 28, 2).order(ByteOrder.LITTLE_ENDIAN).putShort(BleProtocol.crc16(bytes, 28).toShort())

        val packet = BleProtocol.decodeSensorPacket("left", bytes, 999)!!
        assertEquals(InsoleSide.LEFT, packet.side)
        assertEquals(42, packet.sequence)
        assertEquals(listOf(10, 20, 30, 40), packet.sensorValues)

        bytes[20] = (bytes[20].toInt() xor 1).toByte()
        assertNull(BleProtocol.decodeSensorPacket("left", bytes, 999))
    }
}
