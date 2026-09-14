package com.example.smart_insole_gait_app

data class ActivityDetectionResult(
    val state: ActivityState,
    val enteredWalking: Boolean = false,
    val stoppedWalking: Boolean = false,
)

data class ActivityDiagnostics(
    val leftRange: Double = 0.0,
    val rightRange: Double = 0.0,
    val leftTransitions: Int = 0,
    val rightTransitions: Int = 0,
    val validRatio: Double = 0.0,
)

class ActivityDetector(private val config: ActivityDetectionConfig = ActivityDetectionConfig()) {
    private data class Observation(
        val timestampNs: Long,
        val leftPressure: Double,
        val rightPressure: Double,
        val valid: Boolean,
    )

    private val observations = ArrayDeque<Observation>()
    private var evidenceSinceNs: Long? = null
    var state: ActivityState = ActivityState.IDLE
        private set
    var analysisActive: Boolean = false
        private set
    var diagnostics = ActivityDiagnostics()
        private set

    fun start() {
        observations.clear()
        evidenceSinceNs = null
        analysisActive = true
        state = ActivityState.WAITING_FOR_WALKING
    }

    fun stop() {
        observations.clear()
        evidenceSinceNs = null
        analysisActive = false
        state = ActivityState.IDLE
    }

    fun accept(frame: SynchronizedFrame): ActivityDetectionResult {
        if (!analysisActive) return ActivityDetectionResult(ActivityState.IDLE)
        val left = selectedPressure(frame.left?.values, config.leftSensorIndices)
        val right = selectedPressure(frame.right?.values, config.rightSensorIndices)
        observations.addLast(Observation(
            frame.timestampNs, left, right,
            frame.valid,
        ))
        while (observations.firstOrNull()?.let { frame.timestampNs - it.timestampNs > config.windowNs } == true) observations.removeFirst()

        val windowDuration = observations.lastOrNull()?.timestampNs?.minus(observations.firstOrNull()?.timestampNs ?: 0) ?: 0
        if (windowDuration < config.windowNs * 8 / 10) return ActivityDetectionResult(state)
        val validRatio = observations.count { it.valid }.toDouble() / observations.size
        if (validRatio < config.minimumValidFrameRatio) {
            state = ActivityState.UNKNOWN
            evidenceSinceNs = null
            return ActivityDetectionResult(state)
        }
        if (state == ActivityState.UNKNOWN) state = ActivityState.WAITING_FOR_WALKING

        val leftRange = pressureRange { it.leftPressure }
        val rightRange = pressureRange { it.rightPressure }
        val leftTransitions = pressureTransitions { it.leftPressure }
        val rightTransitions = pressureTransitions { it.rightPressure }
        val walkingEvidence = leftRange >= config.leftMinimumPressureRange && rightRange >= config.rightMinimumPressureRange &&
            leftTransitions >= config.minimumTransitionsPerSide && rightTransitions >= config.minimumTransitionsPerSide
        // Current prototype has one clean LEFT FSR while unpopulated RIGHT ADC
        // channels can oscillate. IMU/bilateral consensus replaces this gate
        // when the final sensor set is installed.
        val stoppedEvidence = leftRange <= config.stoppedPressureRange && leftTransitions == 0
        diagnostics = ActivityDiagnostics(leftRange, rightRange, leftTransitions, rightTransitions, validRatio)

        return when (state) {
            ActivityState.WAITING_FOR_WALKING, ActivityState.WALKING_STOPPED -> {
                if (!walkingEvidence) evidenceSinceNs = null
                else if (evidenceSinceNs == null) evidenceSinceNs = frame.timestampNs
                else if (frame.timestampNs - evidenceSinceNs!! >= config.walkingStableNs) {
                    state = ActivityState.WALKING
                    evidenceSinceNs = null
                    return ActivityDetectionResult(state, enteredWalking = true)
                }
                ActivityDetectionResult(state)
            }
            ActivityState.WALKING -> {
                if (!stoppedEvidence) evidenceSinceNs = null
                else if (evidenceSinceNs == null) evidenceSinceNs = frame.timestampNs
                else if (frame.timestampNs - evidenceSinceNs!! >= config.stoppedStableNs) {
                    state = ActivityState.WALKING_STOPPED
                    evidenceSinceNs = null
                    return ActivityDetectionResult(state, stoppedWalking = true)
                }
                ActivityDetectionResult(state)
            }
            else -> ActivityDetectionResult(state)
        }
    }

    private fun selectedPressure(values: List<Double>?, indices: Set<Int>) =
        indices.sumOf { values?.getOrNull(it) ?: 0.0 }

    private fun pressureRange(selector: (Observation) -> Double): Double {
        val values = observations.filter { it.valid }.map(selector)
        return (values.maxOrNull() ?: 0.0) - (values.minOrNull() ?: 0.0)
    }

    private fun pressureTransitions(selector: (Observation) -> Double): Int {
        val values = observations.filter { it.valid }.map(selector)
        if (values.size < 2) return 0
        val min = values.minOrNull() ?: return 0
        val range = (values.maxOrNull() ?: min) - min
        if (range < config.stoppedPressureRange) return 0
        val threshold = min + range * 0.35
        return values.map { it >= threshold }.zipWithNext().count { (before, after) -> before != after }
    }
}
