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
    val calibration: CalibrationSnapshot = CalibrationSnapshot(),
)

class DatasetRecorder(private val context: Context) {
    private val mutex = Mutex()
    private var writer: BufferedWriter? = null
    private var packetWriter: BufferedWriter? = null
    private var directory: File? = null
    private var metadata: RecordingMetadata? = null
    private val sideCounts = mutableMapOf<String, Long>()
    private var active = false
    @Volatile var rowCount: Long = 0
        private set
    @Volatile var packetCount: Long = 0
        private set

    suspend fun start(value: RecordingMetadata): File = withContext(Dispatchers.IO) {
        mutex.withLock {
            check(!active) { "Rekaman masih aktif" }
            val safeSession = value.sessionId.replace(Regex("[^A-Za-z0-9_-]"), "_")
            val folder = File(context.getExternalFilesDir(null), "datasets/${safeSession}_${System.currentTimeMillis()}").apply { mkdirs() }
            directory = folder
            metadata = value
            active = true
            rowCount = 0
            packetCount = 0
            sideCounts.clear()
            try {
            writer = File(folder, "synchronized_frames.csv").bufferedWriter().apply { appendLine(csvHeader()); flush() }
            packetWriter = File(folder, "received_packets.csv").bufferedWriter().apply {
                appendLine((listOf("android_receive_timestamp_ns", "side", "sequence", "device_timestamp_us") +
                    (1..8).map { "sensor$it" } + listOf("imu_ax", "imu_ay", "imu_az", "imu_gx", "imu_gy", "imu_gz", "ground_truth_label", "sensor_data_valid", "sensor_valid_mask", "device_id") +
                    (1..8).map { "cal$it" } + (1..8).map { "filtered$it" } + listOf("corrected_ax","corrected_ay","corrected_az","corrected_gx","corrected_gy","corrected_gz","pressure_calibrated","imu_calibrated","calibration_epoch","activity_label")).joinToString(","))
                flush()
            }
            File(folder, "metadata.json").writeText(JSONObject()
                .put("subjectId", value.subjectId).put("sessionId", value.sessionId)
                .put("label", value.label).put("notes", value.notes)
                .put("activity", value.label).put("groundTruthLabel", value.label.takeIf { it in listOf("NORMAL","ABNORMAL") } ?: JSONObject.NULL)
                .put("status", "recording")
                .put("calibration", calibrationJson(value.calibration))
                .put("hostProcessing", "BLE response tare; median3 + EMA tau0.06s; gyro bias only; raw FDC unavailable")
                .put("startedAt", Instant.now().toString()).put("protocolVersion", BleProtocol.VERSION)
                .put("sourceSamplingRateHz", AcquisitionConfig.SAMPLING_RATE_HZ)
                .put("samplingRateHz", AcquisitionConfig.SAMPLING_RATE_HZ)
                .put("samplePeriodNs", AcquisitionConfig.SAMPLE_PERIOD_NS)
                .put("sourceSamplingRateKind", "nominal firmware rate; use device timestamps to measure actual rate")
                .put("imuOrder", "ax,ay,az,gx,gy,gz")
                .put("recordingMode", "received packets per available foot; bilateral frames only when synchronized")
                .put("pressureTransform", "clamp((ESP_boot_unloaded_baseline - FDC_raw)/2000,0,65535)")
                .put("amplitudeFlagsAvailable", false)
                .put("modelInput", "100x15 at50Hz bilateral; per-window mean subtraction; scale2000; capstone-pressure15-heldout-rozan")
                .put("sensorCountPerFoot", 8)
                .put("imuEnabled", AcquisitionConfig.IMU_ENABLED && AcquisitionConfig.IMU_CAPTURE_ENABLED)
                .put("calibrationDisplay", "fixed channel tare; zero floor within 3 noise standard deviations")
                .put("physicalToPacketOrder", "0x2B CH0..3,0x2A CH0..3")
                .put("source", "BLE hardware")
                .put("sensorUnits", "ESP baseline-adjusted counts; not calibrated pressure")
                .put("sensorLayout", JSONArray().apply { SensorLayout.positions.forEach { p ->
                    put(JSONObject().put("index", p.index).put("legacyColumn", "fsr${p.index + 1}")
                        .put("channel", p.channel).put("location", p.location))
                } }).toString(2))
            folder
            } catch(error:Exception) {
                runCatching { writer?.close() };runCatching { packetWriter?.close() }
                writer=null;packetWriter=null;active=false;metadata=null;directory=null
                File(folder,"INCOMPLETE.txt").writeText("Rekaman gagal dimulai; jangan gunakan sebagai sesi lengkap.")
                throw error
            }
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

    suspend fun stop(status: String = "complete"): File? = withContext(Dispatchers.IO) { mutex.withLock { stopLocked(status) } }

    suspend fun appendPacket(packet: RawSensorPacket, derived: DerivedSensors? = null) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val output = packetWriter ?: return@withLock
            val meta = metadata ?: return@withLock
            output.appendLine((listOf(packet.androidReceiveTimestampNs.toString(), packet.side.name, packet.sequence.toString(), packet.deviceTimestampUs.toString()) +
                padded(packet.sensorValues, 8) + padded(packet.imuValues.takeIf { AcquisitionConfig.IMU_CAPTURE_ENABLED }, 6) + listOf(escape(meta.label.takeIf { it in listOf("NORMAL","ABNORMAL") }.orEmpty()), packet.sensorDataValid.toString(),packet.sensorValidMask.toString(),escape(packet.deviceId)) +
                List(8) { derived?.takeIf { it.pressureCalibrated }?.response?.getOrNull(it)?.toString().orEmpty() } +
                List(8) { derived?.filtered?.getOrNull(it)?.toString().orEmpty() } +
                List(6) { derived?.correctedImu?.takeIf { AcquisitionConfig.IMU_CAPTURE_ENABLED }?.getOrNull(it)?.toString().orEmpty() } +
                listOf((derived?.pressureCalibrated==true).toString(),(AcquisitionConfig.IMU_CAPTURE_ENABLED && derived?.correctedImu?.size==6).toString(),derived?.epoch?.toString().orEmpty(),escape(meta.label))).joinToString(","))
            packetCount++
            sideCounts[packet.side.name] = (sideCounts[packet.side.name] ?: 0) + 1
            if (packetCount % 100L == 0L) output.flush()
        }
    }

    private fun stopLocked(status: String = "complete"): File? {
        if (!active) return null
        var failure: Exception? = null
        for (file in listOfNotNull(writer,packetWriter)) {
            try { file.close() } catch(error:Exception) { failure=error }
        }
        packetWriter = null
        writer = null
        directory?.let { folder ->
            val file = File(folder, "metadata.json")
            if (file.exists()) {
                val json = JSONObject(file.readText()).put("endedAt", Instant.now().toString())
                    .put("status",if(failure==null) status else "error")
                    .put("packetCount", packetCount).put("synchronizedFrameCount", rowCount)
                    .put("packetsBySide", JSONObject(sideCounts.toMap()))
                val temporary=File(folder,"metadata.tmp")
                temporary.writeText(json.toString(2))
                java.nio.file.Files.move(temporary.toPath(),file.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING,java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            }
        }
        metadata = null
        active = false
        val result=directory.also { directory=null }
        failure?.let { throw it }
        return result
    }

    private fun csvHeader(): String = buildList {
        addAll(listOf("host_synchronized_timestamp_ns", "left_sequence", "right_sequence", "left_device_timestamp_us", "right_device_timestamp_us"))
        addAll((1..8).map { "left_fsr$it" })
        addAll((1..8).map { "right_fsr$it" })
        addAll(listOf("left_imu_ax", "left_imu_ay", "left_imu_az", "left_imu_gx", "left_imu_gy", "left_imu_gz"))
        addAll(listOf("right_imu_ax", "right_imu_ay", "right_imu_az", "right_imu_gx", "right_imu_gy", "right_imu_gz"))
        addAll(listOf("left_contact_state", "right_contact_state", "left_gait_event", "right_gait_event", "sync_error_ms", "left_valid", "right_valid", "left_interpolated", "right_interpolated", "gait_cycle_id", "activity_state", "used_for_ml", "prediction", "confidence", "ground_truth_label", "subject_id", "session_id", "activity_label"))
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
            addAll(padded(left?.imuValues?.takeIf { AcquisitionConfig.IMU_CAPTURE_ENABLED }, 6)); addAll(padded(right?.imuValues?.takeIf { AcquisitionConfig.IMU_CAPTURE_ENABLED }, 6))
            add(processed.leftContactState.name); add(processed.rightContactState.name)
            add(processed.leftEvent?.name.orEmpty()); add(processed.rightEvent?.name.orEmpty())
            add("%.4f".format(java.util.Locale.ROOT, frame.synchronizationErrorMs))
            add(frame.leftValid.toString()); add(frame.rightValid.toString())
            add((frame.left?.interpolated == true).toString()); add((frame.right?.interpolated == true).toString())
            add("L${processed.leftCycleId}-R${processed.rightCycleId}")
            add(processed.activityState.name); add(processed.usedForMl.toString())
            add(processed.prediction.label.orEmpty()); add(processed.prediction.confidence?.toString().orEmpty())
            add(escape(meta.label.takeIf { it in listOf("NORMAL","ABNORMAL") }.orEmpty())); add(escape(meta.subjectId)); add(escape(meta.sessionId));add(escape(meta.label))
        }.joinToString(",")
    }

    private fun padded(values: List<Int>?, count: Int) = List(count) { values?.getOrNull(it)?.toString().orEmpty() }
    private fun escape(value: String) = "\"${value.replace("\"", "\"\"")}\""
}

fun calibrationJson(snapshot: CalibrationSnapshot): JSONObject = JSONObject().apply {
    put("pressureBasis","BLE firmware response counts; not raw FDC zero or force calibration")
    for ((kind,profiles) in listOf("pressure" to snapshot.pressure,"imu" to snapshot.imu)) {
        put(kind,JSONObject().apply { profiles.forEach { (side,p) ->
            put(side.name,JSONObject().put("deviceId",p.deviceId).put("connectionEpoch",p.epoch).put("capturedAt",p.capturedAt)
                .put("baseline",JSONArray(p.baseline)).put("noiseStd",JSONArray(p.noiseStd)).put("samples",p.samples))
        } })
    }
}
