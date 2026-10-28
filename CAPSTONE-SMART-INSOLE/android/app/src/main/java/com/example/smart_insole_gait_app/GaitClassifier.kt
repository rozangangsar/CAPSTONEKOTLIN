package com.example.smart_insole_gait_app

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder

interface GaitClassifier : AutoCloseable {
    val status: ModelStatus
    val metadata: ModelMetadata?
    suspend fun classify(input: GaitModelInput): Prediction
    override fun close() = Unit
}

class ModelNotInstalledClassifier : GaitClassifier {
    override val status = ModelStatus.NOT_INSTALLED
    override val metadata: ModelMetadata? = null
    override suspend fun classify(input: GaitModelInput) = Prediction()
}

class TfliteGaitClassifier(context: Context) : GaitClassifier {
    override val metadata = parseMetadata(context.assets.open(METADATA_FILE).bufferedReader().use { it.readText() })
    override val status = if (metadata.purpose == "FUNCTIONAL_TEST_ONLY") ModelStatus.TEST_MODEL else ModelStatus.READY
    private val interpreter = Interpreter(directBuffer(context.assets.open(MODEL_FILE).use { it.readBytes() }), Interpreter.Options().setNumThreads(2))

    init {
        val inputShape = interpreter.getInputTensor(0).shape().toList()
        require(inputShape == listOf(1, metadata.networkInputLength, metadata.channelNames.size)) {
            "Model shape $inputShape does not match metadata"
        }
        require(metadata.normalizationMean.size == metadata.channelNames.size && metadata.normalizationStd.size == metadata.channelNames.size)
    }

    override suspend fun classify(input: GaitModelInput): Prediction = withContext(Dispatchers.Default) {
        require(input.samples.size == metadata.inputLength)
        require(input.samplingRateHz == metadata.samplingRate)
        require(input.channelNames == metadata.channelNames)
        val samples = adaptModelWindow(input.samples, metadata.networkInputLength)
        val tensor = Array(1) { Array(metadata.networkInputLength) { FloatArray(metadata.channelNames.size) } }
        samples.forEachIndexed { time, channels ->
            require(channels.size == metadata.channelNames.size)
            channels.forEachIndexed { channel, value ->
                require(value.isFinite() && metadata.normalizationStd[channel].isFinite() && metadata.normalizationStd[channel] > 0) { "Normalisasi/input model tidak valid" }
                tensor[0][time][channel] = (value - metadata.normalizationMean[channel]) / metadata.normalizationStd[channel]
            }
        }
        val output = Array(1) { FloatArray(1) }
        val started = SystemClock.elapsedRealtimeNanos()
        interpreter.run(tensor, output)
        val latencyMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0
        val abnormalProbability = output[0][0].toDouble()
        require(abnormalProbability.isFinite() && abnormalProbability in 0.0..1.0) { "Output model tidak valid" }
        val abnormal = abnormalProbability >= metadata.decisionThreshold
        Prediction(
            label = metadata.classNames[if (abnormal) 1 else 0],
            confidence = if (abnormal) abnormalProbability else 1.0 - abnormalProbability,
            inferenceLatencyMs = latencyMs,
            abnormalProbability = abnormalProbability,
        )
    }

    override fun close() = interpreter.close()

    private companion object {
        const val MODEL_FILE = "gait_test_model.tflite"
        const val METADATA_FILE = "gait_test_model.json"

        fun directBuffer(bytes: ByteArray): ByteBuffer = ByteBuffer.allocateDirect(bytes.size)
            .order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() }

        fun parseMetadata(raw: String): ModelMetadata {
            val json = JSONObject(raw)
            fun JSONArray.strings() = List(length()) { getString(it) }
            fun JSONArray.floats() = List(length()) { getDouble(it).toFloat() }
            return ModelMetadata(
                modelVersion = json.getString("modelVersion"),
                purpose = json.getString("purpose"),
                samplingRate = json.getInt("samplingRate"),
                windowType = json.getString("windowType"),
                inputLength = json.getInt("inputLength"),
                stride = json.getInt("stride"),
                channelNames = json.getJSONArray("channelNames").strings(),
                normalizationMean = json.getJSONArray("normalizationMean").floats(),
                normalizationStd = json.getJSONArray("normalizationStd").floats(),
                classNames = json.getJSONArray("classNames").strings(),
                decisionThreshold = json.getDouble("decisionThreshold").toFloat(),
                networkInputLength = json.optInt("networkInputLength", json.getInt("inputLength")),
            )
        }
    }
}
