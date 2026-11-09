package com.example.smart_insole_gait_app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BleProtocolTest {
    @Test fun acceptsValidImuAndDropsInvalidImu() {
        val buffer = ByteBuffer.allocate(50).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putShort(BleProtocol.MAGIC.toShort()).put(1).put(1).put(1).put(8)
            .putShort(50).putInt(8).putLong(123456)
        repeat(8) { buffer.putShort((100 + it).toShort()) }
        listOf(10, -20, 30, 1000, -2000, 16000).forEach { buffer.putShort(it.toShort()) }
        val bytes = buffer.putShort(0).array()
        ByteBuffer.wrap(bytes, 48, 2).order(ByteOrder.LITTLE_ENDIAN).putShort(BleProtocol.crc16(bytes, 48).toShort())
        val packet = BleProtocol.decodeSensorPacket("right", bytes, 999)!!
        assertEquals(listOf(1000,-2000,16000,10,-20,30), packet.imuValues)
        assertEquals((100..107).toList(), packet.sensorValues)
        bytes[4] = 0x0b.toByte() // IMU present, partial invalid, FDC A unavailable.
        ByteBuffer.wrap(bytes, 48, 2).order(ByteOrder.LITTLE_ENDIAN).putShort(BleProtocol.crc16(bytes, 48).toShort())
        val partial = BleProtocol.decodeSensorPacket("right", bytes, 999)!!
        assertEquals(240, partial.sensorValidMask)
        assertEquals(false, partial.sensorDataValid)
        assertEquals(packet.imuValues, partial.imuValues)
        bytes[4] = 0x05.toByte()
        ByteBuffer.wrap(bytes, 48, 2).order(ByteOrder.LITTLE_ENDIAN).putShort(BleProtocol.crc16(bytes, 48).toShort())
        assertEquals(emptyList<Int>(), BleProtocol.decodeSensorPacket("right", bytes, 999)!!.imuValues)

    }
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
