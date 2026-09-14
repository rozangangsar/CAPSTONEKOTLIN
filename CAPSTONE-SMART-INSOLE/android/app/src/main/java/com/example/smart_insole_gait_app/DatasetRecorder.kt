package com.example.smart_insole_gait_app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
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
    private var directory: File? = null
    private var metadata: RecordingMetadata? = null
    @Volatile var rowCount: Long = 0
        private set

    suspend fun start(value: RecordingMetadata): File = withContext(Dispatchers.IO) {
        mutex.withLock {
            stopLocked()
            val safeSession = value.sessionId.replace(Regex("[^A-Za-z0-9_-]"), "_")
            val folder = File(context.getExternalFilesDir(null), "datasets/${safeSession}_${System.currentTimeMillis()}").apply { mkdirs() }
            directory = folder
            metadata = value
            rowCount = 0
            writer = File(folder, "synchronized_frames.csv").bufferedWriter().apply { appendLine(csvHeader()); flush() }
            File(folder, "metadata.json").writeText(JSONObject()
                .put("subjectId", value.subjectId).put("sessionId", value.sessionId)
                .put("label", value.label).put("notes", value.notes)
                .put("startedAt", Instant.now().toString()).put("protocolVersion", BleProtocol.VERSION)
                .put("samplingRateHz", 100).toString(2))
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

    private fun stopLocked(): File? {
        writer?.flush()
        writer?.close()
        writer = null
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
            addAll(padded(left?.sensorValues, 8)); addAll(padded(right?.sensorValues, 8))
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
