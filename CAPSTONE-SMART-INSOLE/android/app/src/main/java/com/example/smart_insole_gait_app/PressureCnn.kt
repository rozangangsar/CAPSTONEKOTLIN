package com.example.smart_insole_gait_app

import org.json.JSONObject
import kotlin.math.exp

/** The exported Conv1D/ReLU/4-bin pooling/dense network, shared with train_pressure16.py. */
class PressureCnn(
    val version: String,
    val threshold: Double,
    private val scale: Double,
    private val conv: Array<Array<DoubleArray>>,
    private val bias: DoubleArray,
    private val dense: Array<DoubleArray>,
    private val denseBias: DoubleArray,
) {
    companion object {
        fun fromJson(raw: String): PressureCnn {
            val json = JSONObject(raw)
            require(json.getInt("samplingRate")==50 && json.getInt("inputLength")==100)
            val weights = json.getJSONObject("weights")
            return PressureCnn(json.getString("modelVersion"),json.getDouble("decisionThreshold"),json.getDouble("scale"),
                Array(8) { f -> Array(15) { c -> DoubleArray(5) { k -> weights.getJSONArray("conv.weight").getJSONArray(f).getJSONArray(c).getDouble(k) } } },
                DoubleArray(8) { weights.getJSONArray("conv.bias").getDouble(it) },
                Array(2) { c -> DoubleArray(32) { weights.getJSONArray("fc.weight").getJSONArray(c).getDouble(it) } },
                DoubleArray(2) { weights.getJSONArray("fc.bias").getDouble(it) })
        }
    }
    init {
        require(scale.isFinite() && scale>0 && threshold in 0.0..1.0)
        require(conv.size==8 && conv.all { it.size==15 && it.all { row -> row.size==5 && row.all(Double::isFinite) } })
        require(bias.size==8 && bias.all(Double::isFinite))
        require(dense.size==2 && dense.all { it.size==32 && it.all(Double::isFinite) })
        require(denseBias.size==2 && denseBias.all(Double::isFinite))
    }
    fun predict(samples: List<List<Float>>): Double {
        require(samples.size==100 && samples.all { it.size==16 && it.all(Float::isFinite) })
        val mean = DoubleArray(16) { c -> samples.sumOf { it[c].toDouble() }/100 }
        val features = DoubleArray(32)
        for (f in 0..7) for (t in 0..95) {
            var value = bias[f]
            for (c in 0 until 15) {
                val channel = if (c < 13) c else c + 1
                for (k in 0..4) value += (samples[t+k][channel]-mean[channel])/scale*conv[f][c][k]
            }
            features[f*4+t/24] += maxOf(0.0,value)/24
        }
        val logits = DoubleArray(2) { c -> denseBias[c]+features.indices.sumOf { features[it]*dense[c][it] } }
        return 1/(1+exp((logits[0]-logits[1]).coerceIn(-700.0,700.0)))
    }
}
