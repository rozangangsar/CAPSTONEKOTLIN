package com.example.smart_insole_gait_app

import kotlin.math.abs

class SignalPreprocessor(private val alpha: Double) {
    private var filtered = emptyList<Double>()
    fun apply(values: List<Double>): List<Double> {
        if (filtered.size != values.size) filtered = values
        else filtered = values.indices.map { filtered[it] + alpha * (values[it] - filtered[it]) }
        return filtered
    }
}

class ContactStateDetector(private var profile: SensorThresholdProfile, private val side: InsoleSide = InsoleSide.LEFT) {
    private var active = BooleanArray(profile.activationThresholds.size)

    private var totalLow = 0.0
    private var totalSpan = 0.0

    fun setTotalRange(low: Double, span: Double) {
        totalLow = low
        totalSpan = span
    }

    fun updateProfile(value: SensorThresholdProfile) {
        profile = value
        if(active.size!=value.activationThresholds.size)active = BooleanArray(value.activationThresholds.size)
    }

    fun detect(values: List<Double>): ContactState {
        if (active.size != values.size) active = BooleanArray(values.size)
        values.indices.forEach { index ->
            val on = profile.activationThresholds.getOrElse(index) { 120.0 }
            val off = profile.deactivationThresholds.getOrElse(index) { 80.0 }
            active[index] = if (active[index]) values[index] > off else values[index] > on
        }
        if (active.size == 8) {
            val total = values.sum() - if (side == InsoleSide.RIGHT) values[5] else 0.0
            val dynamic = totalSpan >= (if (side == InsoleSide.RIGHT) 7 else 8) * 40.0
            if (dynamic && total <= totalLow + .10 * totalSpan) return ContactState.AIR
            val heel = active[0]
            val front = active[2] && active[4] && (side == InsoleSide.RIGHT || active[5])
            val partial = active[2] || active[4] || (side == InsoleSide.LEFT && active[5])
            return when {
                heel && front -> ContactState.FOOT_FLAT
                heel -> ContactState.HEEL_ONLY
                front -> ContactState.FOREFOOT_ONLY
                partial || (dynamic && total > totalLow + .20 * totalSpan) -> ContactState.OTHER_CONTACT
                else -> ContactState.AIR
            }
        }
        val heel = if (active.size >= 8) SensorLayout.heel.any { active[it] } else active.getOrElse(0) { false }
        val mid = if (active.size >= 8) SensorLayout.midfoot.any { active[it] } else active.getOrElse(1) { false }
        val forefoot = if (active.size >= 8) SensorLayout.forefoot.any { active[it] } else active.getOrElse(2) { false }
        // The current layout has forefoot electrodes, no separately validated toe region.
        val toe = if (active.size >= 8) false else active.getOrElse(3) { false }
        return when {
            active.none { it } -> ContactState.AIR
            toe && !heel && !mid && !forefoot -> ContactState.TOE_ONLY
            forefoot && !heel && !mid -> ContactState.FOREFOOT_ONLY
            !heel && mid && (forefoot || toe) -> ContactState.MID_FRONT
            heel && (forefoot || toe) -> ContactState.FOOT_FLAT
            heel && mid -> ContactState.HEEL_MID
            heel -> ContactState.HEEL_ONLY
            else -> ContactState.FOREFOOT_ONLY
        }
    }
}

class GaitFsm(private val config: GaitFsmConfig = GaitFsmConfig()) {
    var stableState: ContactState = ContactState.AIR
        private set
    private var candidate = ContactState.AIR
    private var landmark = ContactState.AIR
    private var observedAir = false
    private var candidateSamples = 0
    private var candidateSinceNs = 0L
    private var lastEventNs = Long.MIN_VALUE / 2

    fun update(observed: ContactState, timestampNs: Long): GaitEvent? {
        if (observed != candidate || candidateSamples == 0) {
            candidate = observed
            candidateSamples = 1
            candidateSinceNs = timestampNs
            return null
        }
        candidateSamples++
        if (candidateSamples < config.minimumStableSamples ||
            timestampNs - candidateSinceNs < config.minimumStateDurationNs) return null
        if (candidate == ContactState.AIR) observedAir = true
        if (candidate == stableState) return null

        // A partial forefoot observation must not create a new contact or
        // erase the last confirmed phase. Wait for a clear region or release.
        val event = if (landmark == ContactState.AIR && !observedAir) null
                    else transition(landmark, candidate)
        if (event != null && timestampNs - lastEventNs < config.eventRefractoryPeriodNs) return null
        stableState = candidate
        if (stableState != ContactState.OTHER_CONTACT) landmark = stableState
        if (event == null) return null
        lastEventNs = timestampNs
        return event
    }

    private fun transition(from: ContactState, to: ContactState): GaitEvent? = when {
        from == ContactState.AIR && to in setOf(ContactState.HEEL_ONLY, ContactState.HEEL_MID) -> GaitEvent.HES
        from == ContactState.AIR && to == ContactState.FOOT_FLAT -> GaitEvent.IC_FLAT
        from == ContactState.AIR && to == ContactState.FOREFOOT_ONLY -> GaitEvent.IC_FRONT
        from in setOf(ContactState.HEEL_ONLY, ContactState.HEEL_MID) && to == ContactState.FOREFOOT_ONLY -> GaitEvent.HER_WITHOUT_FOF
        from in setOf(ContactState.HEEL_ONLY, ContactState.HEEL_MID) && to == ContactState.AIR -> GaitEvent.CONTACT_END
        from == ContactState.FOREFOOT_ONLY && to in setOf(ContactState.HEEL_ONLY, ContactState.FOOT_FLAT) -> GaitEvent.HEEL_RETURN
        from in setOf(ContactState.HEEL_ONLY, ContactState.HEEL_MID) && to == ContactState.FOOT_FLAT -> GaitEvent.FOF
        from in setOf(ContactState.HEEL_ONLY, ContactState.HEEL_MID, ContactState.FOOT_FLAT) && to in setOf(ContactState.MID_FRONT, ContactState.FOREFOOT_ONLY, ContactState.TOE_ONLY) -> GaitEvent.HER
        from in setOf(ContactState.TOE_ONLY, ContactState.FOREFOOT_ONLY, ContactState.MID_FRONT) && to == ContactState.AIR -> GaitEvent.TOF
        from == ContactState.FOOT_FLAT && to in setOf(ContactState.AIR, ContactState.SWING_HEEL_BIAS) -> GaitEvent.TOF_WITHOUT_PUSH_OFF
        from == ContactState.FOOT_FLAT && to in setOf(ContactState.HEEL_ONLY, ContactState.HEEL_MID) -> GaitEvent.STANCE_SHIFT_BACK
        else -> null
    }
}

internal val landingEvents = setOf(GaitEvent.HES, GaitEvent.IC_FLAT, GaitEvent.IC_FRONT)
internal val referenceEvents = listOf(GaitEvent.HES, GaitEvent.FOF, GaitEvent.HER, GaitEvent.TOF, GaitEvent.HES)

data class GaitCycle(
    val side: InsoleSide,
    val startTimestampNs: Long,
    val endTimestampNs: Long,
    val samples: Int,
    val events: List<GaitEvent>,
    val contactStates: List<ContactState>,
    val quality: Double,
)

class GaitCycleSegmenter(private val side: InsoleSide) {
    private var startNs: Long? = null
    private var sampleCount = 0
    var rejected = false
        private set
    private val events = mutableListOf<GaitEvent>()
    private val states = mutableListOf<ContactState>()

    fun accept(timestampNs: Long, state: ContactState, event: GaitEvent?): GaitCycle? {
        rejected = false
        // No transition history beyond the longest admissible cycle is needed.
        val currentStart = startNs
        if (currentStart != null && timestampNs-currentStart <= 4_000_000_000L) {
            sampleCount++
            states += state
            event?.let(events::add)
        }
        if (event == null || event !in landingEvents) return null
        val previousStart = startNs
        if (previousStart == null) {
            startNs = timestampNs
            sampleCount = 1
            states.clear()
            states += state
            events.clear()
            events += event
            return null
        }
        val quality = if (events == referenceEvents) 1.0 else 0.0
        rejected = timestampNs - previousStart !in 400_000_000L..4_000_000_000L
        val cycle = if (rejected) null else GaitCycle(side, previousStart, timestampNs, sampleCount, events.toList(), states.toList(), quality)
        startNs = timestampNs
        sampleCount = 1
        states.clear(); states += state
        events.clear(); events += event
        return cycle
    }
}

data class GaitProcessingResult(
    val state: ContactState,
    val event: GaitEvent?,
    val completedCycle: GaitCycle?,
    val rejectedInterval: Boolean = false,
)

class SideGaitProcessor(
    private val side: InsoleSide,
    thresholdProfile: SensorThresholdProfile,
    config: GaitFsmConfig = GaitFsmConfig(),
) {
    private val filter = SignalPreprocessor(config.filterAlpha)
    private val detector = ContactStateDetector(thresholdProfile, side)
    private val fsm = GaitFsm(config)
    private val segmenter = GaitCycleSegmenter(side)

    fun updateThresholdProfile(profile: SensorThresholdProfile, low: Double = 0.0, span: Double = 0.0) {
        detector.updateProfile(profile)
        detector.setTotalRange(low, span)
    }

    fun process(timestampNs: Long, values: List<Double>): GaitProcessingResult {
        val state = detector.detect(filter.apply(values))
        val event = fsm.update(state, timestampNs)
        val cycle = segmenter.accept(timestampNs, fsm.stableState, event)
        return GaitProcessingResult(fsm.stableState, event, cycle, segmenter.rejected)
    }
}

class GaitMetricsAccumulator {
    private var leftCycle: GaitCycle? = null
    private var rightCycle: GaitCycle? = null
    private var leftStanceStart: Long? = null
    private var rightStanceStart: Long? = null
    private var leftStanceMs: Double? = null
    private var rightStanceMs: Double? = null

    fun accept(side: InsoleSide, timestampNs: Long, event: GaitEvent?, cycle: GaitCycle?): GaitMetrics {
        if (cycle != null) if (side == InsoleSide.LEFT) leftCycle = cycle else rightCycle = cycle
        when (event) {
            GaitEvent.HES, GaitEvent.IC_FLAT, GaitEvent.IC_FRONT -> if (side == InsoleSide.LEFT) leftStanceStart = timestampNs else rightStanceStart = timestampNs
            GaitEvent.TOF, GaitEvent.TOF_WITHOUT_PUSH_OFF, GaitEvent.CONTACT_END -> {
                val start = if (side == InsoleSide.LEFT) leftStanceStart else rightStanceStart
                if (start != null && timestampNs - start in 1..4_000_000_000L) {
                    val duration = (timestampNs - start) / 1_000_000.0
                    if (side == InsoleSide.LEFT) leftStanceMs = duration else rightStanceMs = duration
                }
                if (side == InsoleSide.LEFT) leftStanceStart = null else rightStanceStart = null
            }
            else -> Unit
        }
        val leftMs = leftCycle?.let { (it.endTimestampNs - it.startTimestampNs) / 1_000_000.0 }
        val rightMs = rightCycle?.let { (it.endTimestampNs - it.startTimestampNs) / 1_000_000.0 }
        // A cycle on one foot spans two alternating steps. Estimate only with both sides.
        val cadence = if (leftMs != null && rightMs != null && leftMs + rightMs > 0) 240_000.0 / (leftMs + rightMs) else null
        val asymmetry = if (leftMs != null && rightMs != null && leftMs + rightMs > 0) abs(leftMs - rightMs) / ((leftMs + rightMs) / 2.0) * 100 else null
        return GaitMetrics(cadence, leftMs, rightMs, leftStanceMs, rightStanceMs, asymmetry)
    }
}
