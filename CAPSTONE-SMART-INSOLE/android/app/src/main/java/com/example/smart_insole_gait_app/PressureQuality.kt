package com.example.smart_insole_gait_app

/** Same units, cutoffs and order statistics as pressure_pipeline.py. */
internal object PressureContract {
    const val version = "pressure-v2"
    const val preprocessing = "per_channel_centered_rms"
    const val size = 100
    const val stride = 25
    const val periodNs = 20_000_000L
    const val maxGap = 100_000_000L
    const val maxRepairs = 10
    const val minActive = 2
    const val minSpan = 40.0
    const val minObserved = 500
    const val minWindows = 10
    const val minCoverage = 80
    const val rmsFloor = 40.0
    const val rmsGain = .2
    val indices = (0..15).filter { it != 13 } // Right channel 6 is absent from the trained model.
    val channels = indices.map { (if (it<8) "left_fsr" else "right_fsr")+(it%8+1) }
    val criteria = mapOf(
        "samplingRateHz" to 50L, "windowFrames" to size.toLong(), "strideFrames" to stride.toLong(),
        "maxGapNs" to maxGap, "maxRepairs" to maxRepairs.toLong(),
        "minActivePerFoot" to minActive.toLong(), "minSpanCounts" to minSpan.toLong(),
        "minObservedFrames" to minObserved.toLong(), "minWindows" to minWindows.toLong(),
        "minCoveragePercent" to minCoverage.toLong()
    )
}

data class PressureQuality(
    val frames: Int,
    val bilateralFrames: Int,
    val repairedFrames: Int,
    val discontinuities: Int,
    val possibleWindows: Long,
    val validWindows: Int,
    val motionWindows: Int,
    val observedMotionFrames: Int,
    val reason: String,
) {
    val accepted get() = reason == "ok"
    val observedMotionSeconds get() = observedMotionFrames / 50.0
    val coveragePercent get() = if (possibleWindows > 0) validWindows * 100.0 / possibleWindows else 0.0
    val message get() = when (reason) {
        "no_bilateral" -> "Belum ada data valid dari kedua kaki."
        "too_short" -> "Durasi gerak valid kurang dari 10 detik."
        "coverage" -> "Kurang dari 80% jendela memiliki data lengkap."
        "no_motion" -> "Perubahan pijakan kedua kaki belum cukup."
        "few_windows" -> "Belum terkumpul 10 jendela gerak."
        else -> "Analisis selesai"
    }
}

internal data class PressureSelection(
    val windows: List<List<PressureSample>>,
    val quality: PressureQuality,
)

/** Reject flat signals and simple monotonic drift. Does not identify a medical condition. */
internal fun hasBilateralMotion(window: List<PressureSample>): Boolean {
    if (window.size != PressureContract.size) return false
    var most = 0
    for (indices in listOf(0..7, 8..15)) {
        val total = DoubleArray(window.size)
        var active = 0
        for (c in indices) {
            if (c == 13) continue
            val values = DoubleArray(window.size)
            for (t in window.indices) {
                val value = window[t].values?.getOrNull(c)?.toDouble() ?: return false
                if (value !in 0.0..65535.0) return false
                total[t] += value
                values[t] = value
            }
            values.sort()
            if (values[94]-values[4] >= PressureContract.minSpan) active++
        }
        if (active < PressureContract.minActive) return false
        val sorted = total.sortedArray()
        val low = sorted[4]
        val span = sorted[94]-low
        val count = if (indices.first == 0) 8 else 7
        if (span < count*PressureContract.minSpan) return false
        var previous: Boolean? = null
        var changes = 0
        for (v in total) {
            val high = when {
                v <= low + .35*span -> false
                v >= low + .65*span -> true
                else -> continue
            }
            if (previous != null && previous != high) changes++
            previous = high
        }
        if (changes < 1) return false
        most = maxOf(most,changes)
    }
    return most >= 2
}

internal fun selectPressureRecording(input: List<PressureSample>): PressureSelection {
    require(input.all { it.timestampNs >= 0 })
    val rows = repairPressureGaps(input,PressureContract.maxGap)
    val technical = pressureWindows(rows,PressureContract.size,PressureContract.stride)
    val moving = technical.filter(::hasBilateralMotion)
    // Use the union of observed timestamps. A 75% overlap must not quadruple the duration.
    val covered = BooleanArray(rows.size)
    var first = 0
    for (window in moving) {
        while (rows[first].timestampNs < window.first().timestampNs) first++
        for (i in first until first + window.size) covered[i] = !rows[i].repaired
    }
    val observed = covered.count { it }
    val grid = if (input.isEmpty()) 0L else maxOf(input.size.toLong(),
        1L + (input.last().timestampNs - input.first().timestampNs) / PressureContract.periodNs)
    val possible = if (grid < PressureContract.size) 0L else
        1L + (grid - PressureContract.size) / PressureContract.stride
    val valid = input.count { it.values != null }
    val reason = when {
        valid == 0 -> "no_bilateral"
        possible == 0L -> "too_short"
        technical.size * 100L < possible * PressureContract.minCoverage -> "coverage"
        moving.isEmpty() -> "no_motion"
        moving.size < PressureContract.minWindows -> "few_windows"
        observed < PressureContract.minObserved -> "too_short"
        else -> "ok"
    }
    val quality = PressureQuality(rows.size,valid,rows.count { it.repaired },
        input.zipWithNext().count { (a,b) -> b.timestampNs-a.timestampNs != PressureContract.periodNs },
        possible,technical.size,moving.size,observed,reason)
    return PressureSelection(if (quality.accepted) moving else emptyList(), quality)
}
