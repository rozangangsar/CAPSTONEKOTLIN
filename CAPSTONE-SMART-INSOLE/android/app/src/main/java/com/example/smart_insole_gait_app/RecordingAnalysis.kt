package com.example.smart_insole_gait_app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.Reader
import java.util.UUID
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

data class WindowPrediction(val endNs: Long, val prediction: Prediction)
data class RecordingAnalysis(
    val folder: String, val prediction: Prediction = Prediction(), val windows: List<WindowPrediction> = emptyList(),
    val modelVersion: String = "", val purpose: String = "", val error: String? = null,
    val findings: List<String> = emptyList(),
    val quality: PressureQuality? = null,
)

/** RFC-style quoted CSV including embedded newlines in the operator's notes/labels. */
fun csvRows(reader: Reader): Sequence<List<String>> = sequence {
    val input = reader.buffered()
    val fields = mutableListOf<String>(); val field = StringBuilder()
    var quoted = false; var afterQuote = false
    while (true) {
        val next = input.read()
        if (next < 0) {
            require(!quoted || afterQuote) { "CSV terpotong di tengah nilai" }
            if (field.isNotEmpty() || fields.isNotEmpty()) { fields += field.toString(); yield(fields.toList()) }
            break
        }
        val c = next.toChar()
        if (quoted && !afterQuote) {
            if (c == '"') afterQuote = true else field.append(c)
            continue
        }
        if (afterQuote && c == '"') { field.append('"'); afterQuote = false; continue }
        if (afterQuote) {
            quoted = false; afterQuote = false
            require(c == ',' || c == '\r' || c == '\n') { "CSV tidak valid setelah tanda kutip" }
        }
        when (c) {
            '"' -> { require(field.isEmpty()) { "CSV tidak valid" }; quoted = true }
            ',' -> { fields += field.toString(); field.clear() }
            '\n' -> { fields += field.toString(); field.clear(); yield(fields.toList()); fields.clear() }
            '\r' -> Unit
            else -> field.append(c)
        }
    }
}

class RecordedWindows(private val length: Int = 60, private val stride: Int = 15) {
    private var detector = ActivityDetector()
    private val samples = ArrayDeque<List<Float>>()
    private var lastNs: Long? = null
    private var count = 0
    init { detector.start() }
    fun accept(timestampNs: Long, channels: List<Float>?): List<List<Float>>? {
        if (channels == null || channels.size != 28 || channels.any { !it.isFinite() }) {
            samples.clear(); count=0; detector=ActivityDetector().also { it.start() }
            lastNs=timestampNs
            return null
        }
        if (lastNs?.let { timestampNs-it !in 1..50_000_000L } == true) {
            samples.clear(); count=0; detector=ActivityDetector().also { it.start() }
        }
        lastNs=timestampNs
        val frame = SynchronizedFrame(timestampNs,
            MappedSensorSample(RawSensorPacket("saved-left", InsoleSide.LEFT,0,0,emptyList(),emptyList(),timestampNs), timestampNs, channels.take(8).map(Float::toDouble)),
            MappedSensorSample(RawSensorPacket("saved-right", InsoleSide.RIGHT,0,0,emptyList(),emptyList(),timestampNs), timestampNs, channels.drop(14).take(8).map(Float::toDouble)),
            true,true,0.0)
        if (detector.accept(frame).state != ActivityState.WALKING) { samples.clear(); count=0; return null }
        samples.addLast(channels); while (samples.size>length) samples.removeFirst()
        count++
        if (samples.size != length || count < stride) return null
        count=0
        return samples.toList()
    }
}

suspend fun analyzeRecording(context: Context, folder: File): RecordingAnalysis = withContext(Dispatchers.IO) {
    val metaFile=File(folder,"metadata.json")
    val recordingMetadata = JSONObject(metaFile.readText())
    require(recordingMetadata.optString("status") == "complete") { "Rekaman belum tersimpan lengkap" }
    val classifier=TfliteGaitClassifier(context)
    try {
        val metadata=classifier.metadata
        val recordingRate = recordingMetadata.optInt("samplingRateHz", metadata.samplingRate)
        require(recordingRate in 1..200) { "Laju rekaman tidak valid" }
        val windowLength = kotlin.math.round(metadata.inputLength.toDouble()*recordingRate/metadata.samplingRate).toInt()
        val stride = kotlin.math.round(metadata.stride.toDouble()*recordingRate/metadata.samplingRate).toInt().coerceAtLeast(1)
        val builder=RecordedWindows(windowLength,stride)
        val output=File(folder,"analysis-${UUID.randomUUID().toString().take(8)}").apply { check(mkdir()) }
        // shortcut: window results stay in RAM; page results for experiments exceeding device memory.
        val predictions=mutableListOf<WindowPrediction>()
        try {
            File(output,"predictions.csv").bufferedWriter().use { writer ->
                writer.appendLine("window_end_ns,prediction,abnormal_probability,confidence,inference_ms")
                File(folder,"synchronized_frames.csv").bufferedReader().use { reader ->
                    val rows=csvRows(reader).iterator()
                    require(rows.hasNext()) { "CSV tidak memiliki header" }
                    val header=rows.next()
                    val keys=metadata.channelNames
                    require((keys+listOf("host_synchronized_timestamp_ns","left_valid","right_valid")).all { it in header }) { "Kolom CSV tidak sesuai model" }
                    while(rows.hasNext()) {
                        coroutineContext.ensureActive()
                        val row=rows.next(); require(row.size==header.size) { "Baris CSV terpotong" }
                        fun get(name:String)=row[header.indexOf(name)]
                        val timestamp=get("host_synchronized_timestamp_ns").toLong()
                        val valid=get("left_valid")=="true" && get("right_valid")=="true"
                        val values=keys.map { get(it).toFloatOrNull() }
                        val window=builder.accept(timestamp, if (valid && values.all { it?.isFinite()==true }) values.map { it!! } else null) ?: continue
                        val prediction=classifier.classify(GaitModelInput(metadata.samplingRate,metadata.channelNames,adaptModelWindow(window,metadata.inputLength)))
                        predictions += WindowPrediction(timestamp,prediction)
                        writer.appendLine("$timestamp,${prediction.label},${prediction.abnormalProbability},${prediction.confidence},${prediction.inferenceLatencyMs}")
                    }
                }
            }
            val average=predictions.mapNotNull { it.prediction.abnormalProbability }.takeIf { it.isNotEmpty() }?.average()
            val abnormal=average?.let { it>=metadata.decisionThreshold }
            val result=RecordingAnalysis(folder.absolutePath, Prediction(
                label=abnormal?.let { if(it) "ABNORMAL" else "NORMAL" },
                confidence=average?.let { if(abnormal==true) it else 1-it },
                abnormalProbability=average),predictions,metadata.modelVersion,metadata.purpose)
            File(output,"result.json").writeText(JSONObject().put("status",if(average==null) "insufficient_data" else "complete")
                .put("label",result.prediction.label ?: JSONObject.NULL).put("abnormalProbability",average ?: JSONObject.NULL)
                .put("windows",predictions.size).put("modelVersion",metadata.modelVersion).put("purpose",metadata.purpose)
                .put("threshold",metadata.decisionThreshold)
                .put("recordingSamplingRateHz",recordingRate).put("modelSamplingRateHz",metadata.samplingRate)
                .put("recordingWindowLength",windowLength)
                .put("weightsSha256",context.assets.open("gait_test_model.tflite").use { stream -> MessageDigest.getInstance("SHA-256").digest(stream.readBytes()).joinToString("") { "%02x".format(it.toInt() and 255) } })
                .put("preprocessing","firmware_response; host calibration/filter excluded from legacy model")
                .put("timeline",JSONArray().apply { predictions.forEach { put(JSONObject().put("endNs",it.endNs).put("abnormalProbability",it.prediction.abnormalProbability)) } }).toString(2))
            result
        } catch(error:Throwable) {
            File(output,"INCOMPLETE.txt").writeText("Analisis gagal; rekaman asli tetap tersimpan.")
            throw error
        }
    } finally { classifier.close() }
}
