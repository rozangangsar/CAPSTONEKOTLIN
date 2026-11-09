package com.example.smart_insole_gait_app

// Compatibility for the old functional-test network, not a newly trained model.
fun adaptModelWindow(samples: List<List<Float>>, outputLength: Int): List<List<Float>> {
    require(samples.size >= 2 && outputLength >= 2)
    require(samples.all { row -> row.size == samples[0].size && row.all(Float::isFinite) })
    if (samples.size == outputLength) return samples
    return List(outputLength) { index ->
        val position = index.toDouble() * (samples.size - 1) / (outputLength - 1)
        val before = position.toInt()
        val after = minOf(before + 1, samples.lastIndex)
        val weight = (position - before).toFloat()
        samples[before].indices.map { c -> samples[before][c] + weight * (samples[after][c] - samples[before][c]) }
    }
}
