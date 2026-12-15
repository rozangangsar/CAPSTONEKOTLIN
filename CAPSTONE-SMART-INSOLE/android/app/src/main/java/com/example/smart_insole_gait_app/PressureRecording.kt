package com.example.smart_insole_gait_app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.Reader
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext

internal fun loadPressureRecording(folder: File, vault: SessionVault? = null): List<PressureSample> {
    val meta = JSONObject(vault?.text(folder,"metadata.json") ?: File(folder,"metadata.json").readText())
    require(meta.optString("status")=="complete") { "Rekaman belum tersimpan lengkap" }
    require(meta.optInt("samplingRateHz",50)==50) { "Model membutuhkan rekaman 50 Hz" }
    fun input(name: String) = vault?.text(folder,name)?.reader()?.buffered() ?: File(folder,name).bufferedReader()
    val packetFile = File(folder,"received_packets.csv")
    val masks = if (vault!=null || packetFile.exists()) input("received_packets.csv").use { reader ->
        val records = csvRows(reader).iterator()
        require(records.hasNext()) { "Berkas paket kosong" }
        val h = records.next().map { it.removePrefix("\uFEFF") }
        val positions = listOf("side", "sequence", "device_timestamp_us", "sensor_valid_mask").map(h::indexOf)
        require(positions.all { it>=0 }) { "Kolom validitas paket tidak lengkap" }
        records.asSequence().associate { row ->
            val mask = row[positions[3]].toInt()
            require(mask in 0..255)
            Triple(row[positions[0]].uppercase(),row[positions[1]],row[positions[2]]) to mask
        }
    } else null
    return input("synchronized_frames.csv").use { parsePressureFrames(it,masks) }
}

internal fun parsePressureFrames(reader: Reader, masks: Map<Triple<String,String,String>,Int>?): List<PressureSample> {
    val rows = csvRows(reader).iterator()
    require(rows.hasNext()) { "CSV kosong" }
    val header = rows.next().map { it.removePrefix("\uFEFF") }
    fun column(key: String) = header.indexOf(key).also { require(it>=0) { "Kolom tidak ditemukan: $key" } }
    val timestamp = column("host_synchronized_timestamp_ns")
    val sides = listOf("left","right")
    val valid = sides.map { column(it+"_valid") }
    val seq = sides.map { header.indexOf(it+"_sequence") }
    val stamp = sides.map { header.indexOf(it+"_device_timestamp_us") }
    val sensors = sides.map { s -> (1..8).map { column(s+"_fsr"+it) } }
    if (masks!=null) require((seq+stamp).all { it>=0 })
    fun foot(row: List<String>, side: Int): List<Float>? {
        if (!row[valid[side]].equals("true",ignoreCase=true)) return null
        val mask = if (masks==null) 255 else
            masks[Triple(sides[side].uppercase(),row[seq[side]],row[stamp[side]])] ?: 0
        val required = if (side==0) 255 else 223
        if (mask and required != required) return null
        return sensors[side].mapIndexed { idx, pos ->
            val value = row[pos].toDoubleOrNull()
            if (value == null || value !in 0.0..65535.0 || mask and (1 shl idx)==0) {
                if (side==1 && idx==5) 0f else return null
            } else value.toFloat()
        }
    }
    val result = mutableListOf<PressureSample>()
    while (rows.hasNext()) {
        val row = rows.next()
        require(row.size==header.size && result.size<200_000) { "CSV tidak valid atau terlalu besar" }
        val left = foot(row,0)
        val right = foot(row,1)
        result += PressureSample(row[timestamp].toLong(),if (left!=null && right!=null) left+right else null,
            observedLeft=left, observedRight=right)
    }
    return result
}

private fun PressureQuality.fields() = JSONObject()
    .put("frames",frames).put("bilateralFrames",bilateralFrames).put("repairedFrames",repairedFrames)
    .put("discontinuities",discontinuities).put("possibleWindows",possibleWindows)
    .put("validWindows",validWindows).put("motionWindows",motionWindows)
    .put("excludedQuiet",validWindows-motionWindows).put("observedMotionFrames",observedMotionFrames)
    .put("observedMotionSeconds",observedMotionSeconds).put("coveragePercent",coveragePercent)
    .put("reason",reason).put("accepted",accepted)

suspend fun analyzePressureRecording(context: Context, folder: File): RecordingAnalysis = withContext(Dispatchers.Default) {
    val vault=SessionVault.get(context).takeIf { it.owns(folder) }
    val samples = loadPressureRecording(folder,vault)
    val bytes=context.assets.open("pressure15.json").use { it.readBytes() }
    val digest=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    val model = PressureCnn.fromJson(bytes.toString(Charsets.UTF_8))
    val selection = selectPressureRecording(samples)
    val quality = selection.quality
    val predictions = selection.windows.map { window ->
        coroutineContext.ensureActive()
        val start = System.nanoTime()
        val p = model.predict(window.map { it.values!! })
        val positive = p>=model.threshold
        WindowPrediction(window.last().timestampNs,Prediction(if (positive) "ABNORMAL" else "NORMAL",
            if (positive) p else 1-p,(System.nanoTime()-start)/1e6,p))
    }
    val findings = mutableListOf<String>()
    val feet = listOf(InsoleSide.LEFT,InsoleSide.RIGHT).map { side ->
        val foot = PressureFootSummary(side)
        for ((i,sample) in samples.withIndex()) {
            if (i%250==0) coroutineContext.ensureActive()
            // Only observed frames. A repair made for CNN is never a gait event.
            foot.accept(sample.timestampNs, if (side==InsoleSide.LEFT) sample.observedLeft else sample.observedRight)
        }
        findings.add(foot.summary())
        foot
    }
    val asymmetry=cycleAsymmetry(feet[0],feet[1])
    if (asymmetry!=null) findings += "Selisih relatif median durasi siklus: %.1f%%.".format(Locale.US,asymmetry)
    if (quality.repairedFrames>0) findings += "${quality.repairedFrames} frame diisi dengan interpolasi singkat untuk CNN."
    val mean = predictions.mapNotNull { it.prediction.abnormalProbability }.takeIf { it.isNotEmpty() }?.average()
    val prediction = mean?.let { Prediction(if (it>=model.threshold) "ABNORMAL" else "NORMAL",
        maxOf(it,1-it),abnormalProbability=it) } ?: Prediction()
    val result = RecordingAnalysis(folder.absolutePath,prediction,predictions,model.version,model.purpose,
        findings=findings,quality=quality)
    withContext(Dispatchers.IO) {
        val output=File(folder,"analysis-"+UUID.randomUUID().toString().take(12))
        if (vault==null) check(output.mkdir())
        fun writer(name: String) = vault?.writer(folder.name,output.name+"/"+name) ?: File(output,name).bufferedWriter()
        writer("events.csv").use { stream ->
            stream.appendLine("side,timestamp_ns,event")
            for (foot in feet) for ((t,e) in foot.events) stream.appendLine("${foot.side.name},$t,${e.name}")
        }
        writer("predictions.csv").use { stream ->
            stream.appendLine("window_end_ns,prediction,abnormal_probability,confidence,inference_ms")
            predictions.forEach { stream.appendLine("${it.endNs},${it.prediction.label},${it.prediction.abnormalProbability},${it.prediction.confidence},${it.prediction.inferenceLatencyMs}") }
        }
        val meta=JSONObject(bytes.toString(Charsets.UTF_8))
        val resultText=JSONObject().put("modelVersion",model.version).put("status",if (mean==null) "insufficient_data" else "complete")
            .put("label",prediction.label?:JSONObject.NULL).put("abnormalProbability",mean?:JSONObject.NULL)
            .put("confidence",prediction.confidence?:JSONObject.NULL).put("windows",predictions.size)
            .put("quality",quality.fields()).put("qualityGate",meta.getJSONObject("qualityGate"))
            .put("message",quality.message).put("purpose",model.purpose).put("weights_sha256",digest)
            .put("preprocessing",PressureContract.preprocessing).put("normalization",meta.getJSONObject("normalization"))
            .put("decisionThreshold",model.threshold).put("channelNames",JSONArray(PressureContract.channels))
            .put("fsm",JSONObject().put("version","pressure-contact-v2")
                .put("left",JSONObject(feet[0].metrics())).put("right",JSONObject(feet[1].metrics()))
                .put("cycleAsymmetryPct",asymmetry?:JSONObject.NULL))
            .put("interpolatedFrames",quality.repairedFrames).put("findings",JSONArray(findings))
            .put("channels",15).put("samplingRate",50).toString(2)
        // Publish the result last so a cancelled computation has no final label.
        if (vault!=null) vault.put(folder.name,output.name+"/result.json",resultText)
        else File(output,"result.json").writeText(resultText)
    }
    result
}
