package com.example.smart_insole_gait_app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import java.io.BufferedWriter
import java.io.File
import java.time.Instant

data class RecordingMetadata(
    val subjectId: String,
    val sessionId: String,
    val label: String,
    val notes: String,
)

class DatasetRecorder(private val context: Context) {
    private val mutex = Mutex()
    private var writer: BufferedWriter? = null
    private var packetWriter: BufferedWriter? = null
    private var directory: File? = null
    private var metadata: RecordingMetadata? = null
    private val sideCounts = mutableMapOf<String, Long>()
    @Volatile var rowCount: Long = 0
        private set
    @Volatile var packetCount: Long = 0
        private set

    suspend fun start(value: RecordingMetadata): File = withContext(Dispatchers.IO) {
        mutex.withLock {
            stopLocked()
            val safeSession = value.sessionId.replace(Regex("[^A-Za-z0-9_-]"), "_")
            val folder = File(context.getExternalFilesDir(null), "datasets/${safeSession}_${System.currentTimeMillis()}").apply { mkdirs() }
            directory = folder
            metadata = value
            rowCount = 0
            packetCount = 0
            sideCounts.clear()
            writer = File(folder, "synchronized_frames.csv").bufferedWriter().apply { appendLine(csvHeader()); flush() }
            packetWriter = File(folder, "received_packets.csv").bufferedWriter().apply {
                appendLine((listOf("android_receive_timestamp_ns", "side", "sequence", "device_timestamp_us") +
                    (1..8).map { "sensor$it" } + listOf("imu_ax", "imu_ay", "imu_az", "imu_gx", "imu_gy", "imu_gz", "ground_truth_label", "sensor_data_valid")).joinToString(","))
                flush()
            }
            File(folder, "metadata.json").writeText(JSONObject()
                .put("subjectId", value.subjectId).put("sessionId", value.sessionId)
                .put("label", value.label).put("notes", value.notes)
                .put("startedAt", Instant.now().toString()).put("protocolVersion", BleProtocol.VERSION)
                .put("sourceSamplingRateHz", 30).put("samplingRateHz", 30)
                .put("imuOrder", "ax,ay,az,gx,gy,gz")
                .put("recordingMode", "received packets per available foot; bilateral frames only when synchronized")
                .put("pressureTransform", "clamp((ESP_boot_unloaded_baseline - FDC_raw)/2000,0,65535)")
                .put("amplitudeFlagsAvailable", false)
                .put("modelInput", "60x28 at30Hz bilateral; legacy network adapter60to200; no fabricated missing side")
                .put("sensorUnits", "ESP baseline-adjusted counts; not calibrated pressure")
                .put("sensorLayout", JSONArray().apply { SensorLayout.positions.forEach { p ->
                    put(JSONObject().put("index", p.index).put("legacyColumn", "fsr${p.index + 1}")
                        .put("channel", p.channel).put("location", p.location))
                } }).toString(2))
            folder
        }
    }

    suspend fun append(processed: ProcessedSynchronizedFrame) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val output = writer ?: return@withLock
            val meta = metadata ?: return@withLock
            output.appendLine(csvRow(processed, meta))
            rowCount++
            if (rowCount % 100L == 0L) output.flush()
        }
    }

    suspend fun stop(): File? = withContext(Dispatchers.IO) { mutex.withLock { stopLocked() } }

    suspend fun appendPacket(packet: RawSensorPacket) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val output = packetWriter ?: return@withLock
            val meta = metadata ?: return@withLock
            output.appendLine((listOf(packet.androidReceiveTimestampNs.toString(), packet.side.name, packet.sequence.toString(), packet.deviceTimestampUs.toString()) +
                padded(packet.sensorValues, 8) + padded(packet.imuValues, 6) + listOf(escape(meta.label), packet.sensorDataValid.toString())).joinToString(","))
            packetCount++
            sideCounts[packet.side.name] = (sideCounts[packet.side.name] ?: 0) + 1
            if (packetCount % 100L == 0L) output.flush()
        }
    }

    private fun stopLocked(): File? {
        writer?.flush()
        writer?.close()
        packetWriter?.flush()
        packetWriter?.close()
        packetWriter = null
        writer = null
        directory?.let { folder ->
            val file = File(folder, "metadata.json")
            if (file.exists()) {
                val json = JSONObject(file.readText()).put("endedAt", Instant.now().toString())
                    .put("packetCount", packetCount).put("synchronizedFrameCount", rowCount)
                    .put("packetsBySide", JSONObject(sideCounts.toMap()))
                file.writeText(json.toString(2))
            }
        }
        metadata = null
        return directory.also { directory = null }
    }

    private fun csvHeader(): String = buildList {
        addAll(listOf("host_synchronized_timestamp_ns", "left_sequence", "right_sequence", "left_device_timestamp_us", "right_device_timestamp_us"))
        addAll((1..8).map { "left_fsr$it" })
        addAll((1..8).map { "right_fsr$it" })
        addAll(listOf("left_imu_ax", "left_imu_ay", "left_imu_az", "left_imu_gx", "left_imu_gy", "left_imu_gz"))
        addAll(listOf("right_imu_ax", "right_imu_ay", "right_imu_az", "right_imu_gx", "right_imu_gy", "right_imu_gz"))
        addAll(listOf("left_contact_state", "right_contact_state", "left_gait_event", "right_gait_event", "sync_error_ms", "left_valid", "right_valid", "left_interpolated", "right_interpolated", "gait_cycle_id", "activity_state", "used_for_ml", "prediction", "confidence", "ground_truth_label", "subject_id", "session_id"))
    }.joinToString(",")

    private fun csvRow(processed: ProcessedSynchronizedFrame, meta: RecordingMetadata): String {
        val frame = processed.frame
        val left = frame.left?.packet
        val right = frame.right?.packet
        return buildList {
            add(frame.timestampNs.toString())
            add(left?.sequence?.toString().orEmpty()); add(right?.sequence?.toString().orEmpty())
            add(left?.deviceTimestampUs?.toString().orEmpty()); add(right?.deviceTimestampUs?.toString().orEmpty())
            addAll(List(8) { frame.left?.values?.getOrNull(it)?.toString().orEmpty() })
            addAll(List(8) { frame.right?.values?.getOrNull(it)?.toString().orEmpty() })
            addAll(padded(left?.imuValues, 6)); addAll(padded(right?.imuValues, 6))
            add(processed.leftContactState.name); add(processed.rightContactState.name)
            add(processed.leftEvent?.name.orEmpty()); add(processed.rightEvent?.name.orEmpty())
            add("%.4f".format(java.util.Locale.ROOT, frame.synchronizationErrorMs))
            add(frame.leftValid.toString()); add(frame.rightValid.toString())
            add((frame.left?.interpolated == true).toString()); add((frame.right?.interpolated == true).toString())
            add("L${processed.leftCycleId}-R${processed.rightCycleId}")
            add(processed.activityState.name); add(processed.usedForMl.toString())
            add(processed.prediction.label.orEmpty()); add(processed.prediction.confidence?.toString().orEmpty())
            add(escape(meta.label)); add(escape(meta.subjectId)); add(escape(meta.sessionId))
        }.joinToString(",")
    }

    private fun padded(values: List<Int>?, count: Int) = List(count) { values?.getOrNull(it)?.toString().orEmpty() }
    private fun escape(value: String) = "\"${value.replace("\"", "\"\"")}\""
}
