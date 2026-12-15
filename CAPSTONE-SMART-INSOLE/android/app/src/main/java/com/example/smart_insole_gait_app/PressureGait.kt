package com.example.smart_insole_gait_app

import kotlin.math.max

/** Contact thresholds follow the recent unloaded/loaded envelope, never the other foot. */
class AdaptivePressureGait(private val side: InsoleSide) {
    private val recent = ArrayDeque<List<Double>>()
    private var processor = SideGaitProcessor(side, SensorThresholdProfile.defaults(8))
    private var lastNs: Long? = null
    private var count = 0

    fun reset() {
        recent.clear()
        processor = SideGaitProcessor(side, SensorThresholdProfile.defaults(8))
        lastNs = null
        count = 0
    }

    fun process(timestampNs: Long, values: List<Double>?, noise: List<Double> = emptyList()): GaitProcessingResult {
        if (values == null || values.size != 8 || values.any { !it.isFinite() }) {
            reset()
            return GaitProcessingResult(ContactState.AIR, null, null)
        }
        if (lastNs?.let { timestampNs-it !in 1..50_000_000L } == true) reset()
        lastNs = timestampNs
        recent.addLast(values)
        while (recent.size > 200) recent.removeFirst()
        count++
        if (recent.size < 50) return GaitProcessingResult(ContactState.AIR, null, null)
        if (count % 25 == 0) {
            val on = mutableListOf<Double>()
            val off = mutableListOf<Double>()
            for (channel in 0..7) {
                val sorted = recent.map { it[channel] }.sorted()
                val low = sorted[((sorted.size-1)*.05).toInt()]
                val high = sorted[((sorted.size-1)*.95).toInt()]
                val floor = max(40.0, 6*(noise.getOrNull(channel) ?: 0.0))
                val amplitude = high-low
                // A flat channel cannot establish contact timing from its offset alone.
                on += if (amplitude < floor) Double.MAX_VALUE else low+max(floor, amplitude*.20)
                off += if (amplitude < floor) Double.MAX_VALUE else low+max(floor*.5, amplitude*.10)
            }
            val totals = recent.map { it.sum() - if (side == InsoleSide.RIGHT) it[5] else 0.0 }.sorted()
            val low = totals[((totals.size - 1) * .05).toInt()]
            val span = totals[((totals.size - 1) * .95).toInt()] - low
            processor.updateThresholdProfile(SensorThresholdProfile(on, off), low, span)
        }
        return processor.process(timestampNs, values)
    }
}

data class PressureSample(
    val timestampNs: Long,
    val values: List<Float>?,
    val repaired: Boolean = false,
    val observedLeft: List<Float>? = values?.take(8),
    val observedRight: List<Float>? = values?.drop(8),
)

fun repairPressureGaps(input: List<PressureSample>, maximumGapNs: Long = 100_000_000L): List<PressureSample> {
    require(input.zipWithNext().all { (a,b) -> b.timestampNs > a.timestampNs }) { "Timestamp tidak berurutan" }
    val result = input.toMutableList()
    var index = 0
    while (index < input.size) {
        if (input[index].values != null) { index++; continue }
        val start = index
        while (index < input.size && input[index].values == null) index++
        if (start == 0 || index == input.size) continue
        val before = input[start-1]
        val after = input[index]
        val gap = after.timestampNs-before.timestampNs
        if (gap > maximumGapNs || (start..index).any {
                input[it].timestampNs - input[it - 1].timestampNs != 20_000_000L
            }) continue
        for (missing in start until index) {
            val weight = (input[missing].timestampNs-before.timestampNs).toDouble()/gap
            val values = before.values!!.indices.map { channel ->
                (before.values[channel]+weight*(after.values!![channel]-before.values[channel])).toFloat()
            }
            result[missing] = input[missing].copy(values=values,repaired=true)
        }
    }
    return result
}

fun pressureWindows(samples: List<PressureSample>, length: Int = 100, stride: Int = 25): List<List<PressureSample>> {
    if (samples.size < length) return emptyList()
    return (0..samples.size-length step stride).mapNotNull { start ->
        val window = samples.subList(start,start+length)
        window.takeIf {
            it.all { sample -> sample.values?.let { v -> v.size==16 && v.all(Float::isFinite) } == true } &&
                it.count { sample -> sample.repaired } <= length/10 &&
                it.zipWithNext().all { (a,b) -> b.timestampNs-a.timestampNs == 20_000_000L }
        }
    }
}

internal class PressureFootSummary(val side: InsoleSide) {
    private val gait = AdaptivePressureGait(side)
    val events = mutableListOf<Pair<Long,GaitEvent>>()
    private val counts = mutableMapOf<GaitEvent,Int>()
    private val intervals = mutableListOf<Long>()
    var complete = 0
        private set
    var rejected = 0
        private set

    fun accept(t: Long, values: List<Float>?) {
        val r = gait.process(t, values?.map(Float::toDouble))
        r.event?.let { event ->
            counts[event] = (counts[event] ?: 0) + 1
            events += t to event
        }
        if (r.rejectedInterval) rejected++
        r.completedCycle?.let { cycle ->
            intervals += cycle.endTimestampNs - cycle.startTimestampNs
            if (cycle.events == referenceEvents) complete++
        }
    }
    private fun count(event: GaitEvent) = counts[event] ?: 0
    val candidates get() = intervals.size
    val medianMs: Double? get() {
        if (intervals.isEmpty()) return null
        val a = intervals.sorted()
        return (a[(a.size-1)/2]+a[a.size/2])/2_000_000.0
    }
    fun metrics(): Map<String,Any?> = mapOf(
        "initialContacts" to landingEvents.sumOf { count(it) },
        "heelContacts" to count(GaitEvent.HES),
        "flatContacts" to count(GaitEvent.IC_FLAT),
        "frontContacts" to count(GaitEvent.IC_FRONT),
        "candidateCycles" to candidates,
        "referenceCycles" to complete,
        "skippedFlat" to count(GaitEvent.HER_WITHOUT_FOF),
        "rejectedIntervals" to rejected,
        "medianCycleMs" to medianMs,
        "events" to counts.mapKeys { it.key.name },
    )
    fun summary(): String = buildString {
        val name = if (side==InsoleSide.LEFT) "Kiri" else "Kanan"
        append("$name: $candidates kandidat siklus, $complete urutan lengkap. ")
        append("Kontak awal: "+count(GaitEvent.HES)+" tumit, "+count(GaitEvent.IC_FLAT)+" datar, "+count(GaitEvent.IC_FRONT)+" depan.")
        medianMs?.let { append(" Median siklus "+it.toLong()+" ms.") }
        val skipped=count(GaitEvent.HER_WITHOUT_FOF)
        if (skipped>0) append(" $skipped transisi tumit ke depan tanpa fase datar terdeteksi.")
        if (rejected>0) append(" $rejected interval di luar 0,4–4 detik.")
    }
}

internal fun cycleAsymmetry(left: PressureFootSummary, right: PressureFootSummary): Double? {
    if (minOf(left.candidates,right.candidates)<3) return null
    val a=left.medianMs ?: return null
    val b=right.medianMs ?: return null
    return 200*kotlin.math.abs(a-b)/(a+b)
}
