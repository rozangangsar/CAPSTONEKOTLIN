package com.example.smart_insole_gait_app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.coroutines.coroutineContext

internal fun loadPressureRecording(folder: File, vault:SessionVault?=null): List<PressureSample> {
    val meta = JSONObject(vault?.text(folder,"metadata.json") ?: File(folder,"metadata.json").readText())
    require(meta.optString("status")=="complete") { "Rekaman belum tersimpan lengkap" }
    require(meta.optInt("samplingRateHz",50)==50) { "Model membutuhkan rekaman 50 Hz" }
    val packetFile = File(folder,"received_packets.csv")
    val masks = if (vault!=null || packetFile.exists()) (vault?.text(folder,"received_packets.csv")?.reader()?.buffered() ?: packetFile.bufferedReader()).use { input ->
        val records = csvRows(input).iterator()
        val h = records.next()
        val positions = listOf("side", "sequence", "device_timestamp_us", "sensor_valid_mask").map(h::indexOf)
        if (positions.any { it < 0 }) null else records.asSequence().associate { row ->
            Triple(row[positions[0]],row[positions[1]],row[positions[2]]) to row[positions[3]].toInt()
        }
    } else null
    return (vault?.text(folder,"synchronized_frames.csv")?.reader()?.buffered() ?: File(folder,"synchronized_frames.csv").bufferedReader()).use { reader ->
        val rows = csvRows(reader).iterator()
        require(rows.hasNext()) { "CSV kosong" }
        val header = rows.next()
        val keys = listOf("left","right").flatMap { side -> (1..8).map { "${side}_fsr$it" } }
        val columns = keys.map { header.indexOf(it).also { index -> require(index>=0) } }
        val timestamp = header.indexOf("host_synchronized_timestamp_ns")
        val leftValid = header.indexOf("left_valid")
        val rightValid = header.indexOf("right_valid")
        require(minOf(timestamp,leftValid,rightValid)>=0)
        val result = mutableListOf<PressureSample>()
        while (rows.hasNext()) {
            val row = rows.next()
            require(row.size==header.size && result.size<200_000) { "CSV tidak valid atau terlalu besar" }
            val values = columns.map { row[it].toFloatOrNull() }
            val covered = masks == null || listOf("left" to 255,"right" to 223).all { (side, required) ->
                val key = Triple(side.uppercase(),row[header.indexOf(side+"_sequence")],row[header.indexOf(side+"_device_timestamp_us")])
                ((masks[key] ?: 0) and required) == required
            }
            val valid = covered && row[leftValid]=="true" && row[rightValid]=="true" && values.all { it?.isFinite()==true }
            result += PressureSample(row[timestamp].toLong(),if(valid)values.map { it!! } else null)
        }
        require(result.isNotEmpty()) { "CSV kosong" }
        result
    }
}

suspend fun analyzePressureRecording(context: Context, folder: File): RecordingAnalysis = withContext(Dispatchers.Default) {
    val vault=SessionVault.get(context).takeIf { it.owns(folder) }
    val samples = loadPressureRecording(folder,vault)
    val model = PressureCnn.fromJson(context.assets.open("pressure15.json").bufferedReader().use { it.readText() })
    val cnnSamples = repairPressureGaps(samples)
    val windows = pressureWindows(cnnSamples)
    val predictions = windows.map { window ->
        coroutineContext.ensureActive()
        val start = System.nanoTime()
        val p = model.predict(window.map { it.values!! })
        WindowPrediction(window.last().timestampNs,Prediction(if(p>=model.threshold)"ABNORMAL" else "NORMAL",if(p>=model.threshold)p else 1-p,(System.nanoTime()-start)/1e6,p))
    }
    val findings = mutableListOf<String>()
    for ((side,name) in listOf(InsoleSide.LEFT to "Kiri",InsoleSide.RIGHT to "Kanan")) {
        val gait = AdaptivePressureGait(side)
        val counts = mutableMapOf<GaitEvent,Int>()
        var cycles = 0
        for (sample in samples) {
            val values = sample.values?.let { if(side==InsoleSide.LEFT)it.take(8) else it.drop(8) }?.map(Float::toDouble)
            val result = gait.process(sample.timestampNs,values)
            result.event?.let { counts[it]=(counts[it]?:0)+1 }
            if(result.completedCycle!=null)cycles++
        }
        findings += "$name: $cycles siklus lengkap, ${counts[GaitEvent.HES]?:0} kontak tumit."
        val missing=counts[GaitEvent.TOF_WITHOUT_PUSH_OFF]?:0
        val backward=counts[GaitEvent.STANCE_SHIFT_BACK]?:0
        if(missing>0)findings += "$name: $missing pelepasan kontak tanpa fase dorongan yang terdeteksi."
        if(backward>0)findings += "$name: $backward pergeseran tumpuan kembali ke tumit."
    }
    val repaired = cnnSamples.count { it.repaired }
    if(repaired>0)findings += "$repaired frame memakai interpolasi gap pendek."
    val mean = predictions.mapNotNull { it.prediction.abnormalProbability }.takeIf { it.isNotEmpty() }?.average()
    val prediction = mean?.let { Prediction(if(it>=model.threshold)"ABNORMAL" else "NORMAL",if(it>=model.threshold)it else 1-it,abnormalProbability=it) } ?: Prediction()
    val result = RecordingAnalysis(folder.absolutePath,prediction,predictions,model.version,"FUNCTIONAL_TEST_ONLY",findings=findings)
    withContext(Dispatchers.IO) {
        val output=File(folder,"analysis-${UUID.randomUUID().toString().take(8)}").apply { if(vault==null)check(mkdir()) }
        val resultText=JSONObject().put("modelVersion",model.version).put("status",if(mean==null)"insufficient_data" else "complete")
            .put("label",prediction.label?:JSONObject.NULL).put("abnormalProbability",mean?:JSONObject.NULL).put("windows",predictions.size)
            .put("interpolatedFrames",repaired).put("findings",JSONArray(findings)).put("channels",15).put("samplingRate",50).toString(2)
        if(vault!=null)vault.put(folder.name,output.name+"/result.json",resultText) else File(output,"result.json").writeText(resultText)
        (vault?.writer(folder.name,output.name+"/predictions.csv") ?: File(output,"predictions.csv").bufferedWriter()).use { writer ->
            writer.appendLine("window_end_ns,prediction,abnormal_probability,confidence,inference_ms")
            predictions.forEach { writer.appendLine("${it.endNs},${it.prediction.label},${it.prediction.abnormalProbability},${it.prediction.confidence},${it.prediction.inferenceLatencyMs}") }
        }
    }
    result
}
