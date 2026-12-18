package com.example.smart_insole_gait_app

import java.nio.ByteBuffer
import java.nio.ByteOrder

object BleProtocol {
    const val SERVICE_UUID = "7d2ea28a-f7bd-485a-bd9d-92ad6ecfe93e"
    const val DATA_UUID = "8d53dc1d-1db7-4cd3-868b-8a527460aa84"
    const val CONTROL_UUID = "44b16861-5f8e-4f69-9f94-2a7d9c566f31"
    const val VERSION = 1
    const val MAGIC = 0x5349
    const val FLAG_IMU = 0x01
    const val SYNC_REQUEST = 0x01
    const val SYNC_RESPONSE = 0x02
    const val MIN_MTU = 64

    fun decodeSensorPacket(deviceId: String, bytes: ByteArray, receiveNs: Long): RawSensorPacket? {
        if (bytes.size < 22) return null
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.short.toInt() and 0xffff != MAGIC) return null
        if (buffer.get().toInt() and 0xff != VERSION) return null
        val side = when (buffer.get().toInt() and 0xff) {
            0 -> InsoleSide.LEFT
            1 -> InsoleSide.RIGHT
            else -> return null
        }
        val flags = buffer.get().toInt() and 0xff
        val fsrCount = buffer.get().toInt() and 0xff
        val payloadLength = buffer.short.toInt() and 0xffff
        val expectedLength = 20 + fsrCount * 2 + (if (flags and FLAG_IMU != 0) 12 else 0) + 2
        if (payloadLength != bytes.size || expectedLength != bytes.size) return null
        if (crc16(bytes, bytes.size - 2) != ByteBuffer.wrap(bytes, bytes.size - 2, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xffff) return null

        val sequence = buffer.int.toLong() and 0xffff_ffffL
        val timestampUs = buffer.long
        val sensors = List(fsrCount) { buffer.short.toInt() and 0xffff }
        val wireImu = if (flags and FLAG_IMU != 0) List(6) { buffer.short.toInt() } else emptyList()
        // Current 8-channel FDC firmware streams BMI160 registers 0x0C..17: gyro then accel.
        val imu = if (fsrCount == 8 && wireImu.size == 6) wireImu.drop(3) + wireImu.take(3) else wireImu
        return RawSensorPacket(deviceId, side, sequence, timestampUs, sensors,
            if (!AcquisitionConfig.IMU_ENABLED || !AcquisitionConfig.IMU_CAPTURE_ENABLED || flags and 0x04 != 0) emptyList() else imu, receiveNs, flags and 0x02 == 0,
            if (flags and 0x02 == 0) 255 else if (flags and 0x18 != 0)
                (if (flags and 0x08 == 0) 15 else 0) or (if (flags and 0x10 == 0) 240 else 0) else 0)
    }

    const val CLOCK_V2 = 2
    data class ClockReply(val id: Int, val receivedUs: Long?, val sentUs: Long)

    fun syncRequest(requestId: Int, version: Int = CLOCK_V2): ByteArray = ByteBuffer.allocate(4)
        .order(ByteOrder.LITTLE_ENDIAN)
        .put(SYNC_REQUEST.toByte())
        .put(version.toByte())
        .putShort(requestId.toShort())
        .array()

    fun decodeSyncResponse(bytes: ByteArray): ClockReply? {
        if (bytes.size != 12 && bytes.size != 20) return null
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.get().toInt() != SYNC_RESPONSE) return null
        val version = buffer.get().toInt()
        val id = buffer.short.toInt() and 0xffff
        val e2 = when {
            version == CLOCK_V2 && bytes.size == 20 -> buffer.long
            version == VERSION && bytes.size == 12 -> null
            else -> return null
        }
        val e3 = buffer.long
        if ((e2 ?: 0L) < 0 || e3 < (e2 ?: 0L) || e3 > Long.MAX_VALUE / 1000L) return null
        return ClockReply(id, e2, e3)
    }

    internal fun crc16(bytes: ByteArray, length: Int = bytes.size): Int {
        var crc = 0xffff
        repeat(length) { index ->
            crc = crc xor ((bytes[index].toInt() and 0xff) shl 8)
            repeat(8) { crc = if (crc and 0x8000 != 0) (crc shl 1 xor 0x1021) and 0xffff else (crc shl 1) and 0xffff }
        }
        return crc
    }
}
