package com.example.smart_insole_gait_app

import org.json.JSONObject
import kotlin.math.exp
import kotlin.math.sqrt

/** Pressure-only network exported by revision_c601/study.py. */
class PressureCnn(
    val version: String,
    val threshold: Double,
    private val conv: Array<Array<DoubleArray>>,
    private val bias: DoubleArray,
    private val dense: Array<DoubleArray>,
    private val denseBias: DoubleArray,
    val purpose: String,
) {
    companion object {
        fun fromJson(raw: String): PressureCnn {
            val json = JSONObject(raw)
            val norm = json.getJSONObject("normalization")
            val gate = json.getJSONObject("qualityGate")
            val names = json.getJSONArray("channelNames")
            val classes = json.getJSONArray("classNames")
            require(json.getInt("samplingRate") == 50 && json.getInt("inputLength") == PressureContract.size &&
                json.getInt("stride") == PressureContract.stride && json.getDouble("decisionThreshold") == .5)
            require(List(names.length()) { names.getString(it) } == PressureContract.channels)
            require(List(classes.length()) { classes.getString(it) } == listOf("NORMAL","ABNORMAL"))
            require(json.getString("preprocessing") == PressureContract.preprocessing &&
                norm.getString("method") == PressureContract.preprocessing &&
                norm.getDouble("denominatorFloor") == PressureContract.rmsFloor &&
                norm.getDouble("gain") == PressureContract.rmsGain)
            require(gate.getString("id") == PressureContract.version &&
                PressureContract.criteria.all { (name,value) -> gate.getDouble(name) == value.toDouble() })
            val weights = json.getJSONObject("weights")
            val kernel = weights.getJSONArray("conv.weight")
            val fc = weights.getJSONArray("fc.weight")
            require(kernel.length()==8 && fc.length()==2)
            fun vector(array: org.json.JSONArray, length: Int): DoubleArray {
                require(array.length()==length)
                return DoubleArray(length) { array.getDouble(it) }
            }
            return PressureCnn(json.getString("modelVersion"), json.getDouble("decisionThreshold"),
                Array(8) { f ->
                    val channels = kernel.getJSONArray(f)
                    require(channels.length()==15)
                    Array(15) { c -> vector(channels.getJSONArray(c),5) }
                },
                vector(weights.getJSONArray("conv.bias"),8),
                Array(2) { c -> vector(fc.getJSONArray(c),32) },
                vector(weights.getJSONArray("fc.bias"),2),
                json.getString("purpose"))
        }
    }
    init {
        require(threshold in 0.0..1.0)
        require(conv.size==8 && conv.all { it.size==15 && it.all { row -> row.size==5 && row.all(Double::isFinite) } })
        require(bias.size==8 && bias.all(Double::isFinite))
        require(dense.size==2 && dense.all { it.size==32 && it.all(Double::isFinite) })
        require(denseBias.size==2 && denseBias.all(Double::isFinite))
    }

    fun predict(samples: List<List<Float>>): Double {
        require(samples.size==100 && samples.all { it.size==16 })
        val normalized = Array(15) { c ->
            val channel = PressureContract.indices[c]
            val mean = samples.sumOf { it[channel].toDouble() } / 100
            val x = DoubleArray(100) { samples[it][channel] - mean }
            require(x.all(Double::isFinite))
            val rms = sqrt(x.sumOf { it*it } / 100)
            val gain = PressureContract.rmsGain / maxOf(rms, PressureContract.rmsFloor)
            for (t in x.indices) x[t] *= gain
            x
        }
        val features = DoubleArray(32)
        for (f in 0..7) for (t in 0..95) {
            var value = bias[f]
            for (c in 0 until 15) for (k in 0..4) value += normalized[c][t+k]*conv[f][c][k]
            features[f*4+t/24] += maxOf(0.0,value)/24
        }
        val logits = DoubleArray(2) { c -> denseBias[c]+features.indices.sumOf { features[it]*dense[c][it] } }
        return 1/(1+exp((logits[0]-logits[1]).coerceIn(-700.0,700.0)))
    }
}
