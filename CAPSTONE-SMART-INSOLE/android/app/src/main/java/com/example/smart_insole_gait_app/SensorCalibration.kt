package com.example.smart_insole_gait_app

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

enum class CalibrationKind { PRESSURE, IMU }
data class CalibrationProfile(
    val deviceId: String, val epoch: Long, val capturedAt: String,
    val baseline: List<Double>, val noiseStd: List<Double>, val samples: Int,
)
data class CalibrationSnapshot(
    val active: CalibrationKind? = null, val progress: Float = 0f,
    val pressure: Map<InsoleSide, CalibrationProfile> = emptyMap(),
    val imu: Map<InsoleSide, CalibrationProfile> = emptyMap(),
    val message: String = "Tanpa beban untuk tekanan; diam untuk IMU.",
)
data class DerivedSensors(val response: List<Double?>, val filtered: List<Double?>, val correctedImu: List<Double> = emptyList(),
    val pressureCalibrated: Boolean = false, val epoch: Long = 0)
data class ReceivedMeasurement(val packet: RawSensorPacket, val derived: DerivedSensors)

/** BLE v1 has no FDC raw: tare the transmitted response, never claim raw/force calibration. */
class SensorCalibration(private val imuEnabled: Boolean = AcquisitionConfig.IMU_ENABLED) {
    private data class Capture(val kind: CalibrationKind, val startedNs: Long, val durationNs: Long,
        val targets: Map<InsoleSide, String>, val samples: MutableMap<InsoleSide, MutableList<List<Double>>>,
        val last: MutableMap<InsoleSide, Long>)
    private data class Filter(val timestampNs: Long, val recent: List<ArrayDeque<Double>>, val values: List<Double?>)
    private val pressure = mutableMapOf<InsoleSide, CalibrationProfile>()
    private val imu = mutableMapOf<InsoleSide, CalibrationProfile>()
    private val previous = mutableMapOf<InsoleSide, RawSensorPacket>()
    private val epochs = mutableMapOf<InsoleSide, Long>()
    private val filters = mutableMapOf<InsoleSide, Filter>()
    private var capture: Capture? = null
    private var message = "Tanpa beban untuk tekanan; diam untuk IMU."

    fun begin(kind: CalibrationKind, live: List<RawSensorPacket>, nowNs: Long, durationNs: Long = if (kind == CalibrationKind.PRESSURE) 10_000_000_000L else 3_000_000_000L) {
        require(kind != CalibrationKind.IMU || imuEnabled) { "Kalibrasi IMU dinonaktifkan" }
        require(capture == null) { "Tunggu kalibrasi selesai" }
        require(live.isNotEmpty()) { "Hubungkan minimal satu insole" }
        require(live.all { nowNs - it.androidReceiveTimestampNs in 0..500_000_000L }) { "Data insole belum segar" }
        require(live.all { if (kind == CalibrationKind.PRESSURE) it.sensorDataValid && it.sensorValidMask == 255 && it.sensorValues.size == 8 else it.imuValues.size == 6 }) { "Sensor yang dibutuhkan belum lengkap" }
        val sides = live.associate { it.side to it.deviceId }
        capture = Capture(kind, nowNs, durationNs, sides,
            sides.keys.associateWith { mutableListOf<List<Double>>() }.toMutableMap(),
            sides.keys.associateWith { nowNs }.toMutableMap())
        message = if (kind == CalibrationKind.PRESSURE) "Lepaskan beban. Diamkan insole selama 10 detik." else "Diamkan insole selama 3 detik."
    }

    fun invalidate(side: InsoleSide) {
        pressure.remove(side); imu.remove(side); previous.remove(side); filters.remove(side)
        epochs[side] = (epochs[side] ?: 0) + 1
        if (capture?.targets?.containsKey(side) == true) fail("Kalibrasi gagal: insole terputus. Ulangi setelah tersambung.")
    }

    private fun fail(reason: String) { capture = null; message = reason }

    fun observe(packet: RawSensorPacket): DerivedSensors {
        val old = previous[packet.side]
        if (old != null && (old.deviceId != packet.deviceId || packet.deviceTimestampUs < old.deviceTimestampUs)) invalidate(packet.side)
        if (old != null && old.deviceId == packet.deviceId && old.sequence == packet.sequence && old.deviceTimestampUs == packet.deviceTimestampUs) {
            return derive(packet, false)
        }
        previous[packet.side] = packet
        capture?.let { current ->
            if (packet.side in current.targets) {
                val values = if (current.kind == CalibrationKind.PRESSURE) packet.sensorValues else packet.imuValues
                val valid = if (current.kind == CalibrationKind.PRESSURE) packet.sensorDataValid && packet.sensorValidMask == 255 && values.size == 8 else values.size == 6
                if (!valid || current.targets[packet.side] != packet.deviceId) fail("Kalibrasi gagal: data berubah atau sensor invalid. Profil lama tetap tersimpan.")
                else {
                    current.samples.getValue(packet.side).add(values.map(Int::toDouble))
                    current.last[packet.side] = packet.androidReceiveTimestampNs
                }
            }
        }
        tick(packet.androidReceiveTimestampNs)
        return derive(packet, true)
    }

    fun snapshot(nowNs: Long): CalibrationSnapshot {
        tick(nowNs)
        return CalibrationSnapshot(capture?.kind,
            capture?.let { ((nowNs-it.startedNs).toDouble()/it.durationNs).coerceIn(0.0,1.0).toFloat() } ?: 0f,
            pressure.toMap(), imu.toMap(), message)
    }

    private fun tick(nowNs: Long) {
        val current = capture ?: return
        if (current.last.values.any { nowNs-it > 500_000_000L }) { fail("Kalibrasi gagal: data terputus. Ulangi."); return }
        if (nowNs-current.startedNs < current.durationNs) return
        val replacements = mutableMapOf<InsoleSide, CalibrationProfile>()
        for ((side, rows) in current.samples) {
            val minimum = maxOf(3, (current.durationNs/1e9*AcquisitionConfig.SAMPLING_RATE_HZ*.7).toInt())
            if (rows.size < minimum) { fail("Kalibrasi gagal: sampel kurang."); return }
            val mean = rows.first().indices.map { index -> rows.map { it[index] }.average() }
            val std = mean.indices.map { index -> sqrt(rows.map { (it[index]-mean[index])*(it[index]-mean[index]) }.average()) }
            val baseline = if (current.kind == CalibrationKind.PRESSURE) mean.indices.map { i -> rows.map { it[i] }.sorted().let { (it[(it.size-1)/2]+it[it.size/2])/2 } } else mean.drop(3)
            if (current.kind == CalibrationKind.PRESSURE && std.indices.any { std[it] > maxOf(5.0, abs(baseline[it])*.02) }) {
                fail("Respons belum stabil. Lepaskan beban, diamkan kabel, lalu ulangi."); return
            }
            if (current.kind == CalibrationKind.IMU) {
                val gravity = sqrt(mean.take(3).sumOf { it*it })/16384.0
                if (std.take(3).max() > 180 || std.drop(3).max() > 50 || gravity !in .8..1.2) {
                    fail("IMU bergerak atau skala tidak sesuai. Diamkan lalu ulangi."); return
                }
            }
            replacements[side] = CalibrationProfile(current.targets.getValue(side), epochs[side] ?: 0,
                java.time.Instant.now().toString(), baseline, std, rows.size)
        }
        (if (current.kind == CalibrationKind.PRESSURE) pressure else imu).putAll(replacements)
        filters.clear(); capture = null
        message = if (current.kind == CalibrationKind.PRESSURE) "Titik nol respons tersimpan" else "Bias giroskop tersimpan"
    }

    private fun derive(packet: RawSensorPacket, update: Boolean): DerivedSensors {
        val profile = pressure[packet.side]
        val values = List(8) { i -> packet.sensorValues.getOrNull(i)?.takeIf { packet.sensorValidMask and (1 shl i) != 0 }?.toDouble()?.minus(profile?.baseline?.get(i) ?: 0.0) }
        val old = filters[packet.side]?.takeIf { packet.androidReceiveTimestampNs-it.timestampNs in 0..200_000_000L }
        val recent = old?.recent ?: List(8) { ArrayDeque<Double>() }
        val alpha = old?.let { 1-exp(-(packet.androidReceiveTimestampNs-it.timestampNs)/1e9/.06) } ?: 1.0
        val filtered = values.mapIndexed { i, signedValue ->
            val zeroBand = maxOf(2.0, 3*(profile?.noiseStd?.getOrNull(i) ?: 0.0))
            val value = signedValue?.let { if(profile!=null && it<=zeroBand) 0.0 else it }
            if (value == null) { if (update) recent[i].clear(); null }
            else if (!update) old?.values?.getOrNull(i) ?: value
            else {
                recent[i].addLast(value); while (recent[i].size > 3) recent[i].removeFirst()
                val sorted = recent[i].sorted(); val median = (sorted[(sorted.size-1)/2]+sorted[sorted.size/2])/2
                old?.values?.getOrNull(i)?.let { it + alpha*(median-it) } ?: median
            }
        }
        if (update) filters[packet.side] = Filter(packet.androidReceiveTimestampNs, recent, filtered)
        val bias = imu[packet.side]?.baseline
        val corrected = if (bias != null && packet.imuValues.size == 6)
            packet.imuValues.take(3).map(Int::toDouble) + packet.imuValues.drop(3).mapIndexed { i, v -> v-bias[i] } else emptyList()
        return DerivedSensors(values, filtered, corrected, profile!=null, epochs[packet.side] ?: 0)
    }
}
