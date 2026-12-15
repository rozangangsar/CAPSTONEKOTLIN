package com.example.smart_insole_gait_app

enum class InsoleSide { LEFT, RIGHT }
enum class ConnectionStatus { DISCONNECTED, SCANNING, CONNECTING, DISCOVERING, CONNECTED, STALE }
enum class SyncQuality { SYNCING, GOOD, DEGRADED, LOST }
enum class ActivityState { IDLE, WAITING_FOR_WALKING, WALKING, WALKING_STOPPED, UNKNOWN }
enum class ContactState { AIR, HEEL_ONLY, HEEL_MID, FOOT_FLAT, MID_FRONT, FOREFOOT_ONLY, TOE_ONLY, OTHER_CONTACT, SWING_HEEL_BIAS }
enum class GaitEvent { HES, FOF, HER, TOF, TOF_WITHOUT_PUSH_OFF, STANCE_SHIFT_BACK, IC_FLAT, IC_FRONT, HER_WITHOUT_FOF, CONTACT_END, HEEL_RETURN }
enum class ModelStatus { NOT_INSTALLED, TEST_MODEL, READY, ERROR }

data class RawSensorPacket(
    val deviceId: String,
    val side: InsoleSide,
    val sequence: Long,
    val deviceTimestampUs: Long,
    val sensorValues: List<Int>,
    val imuValues: List<Int>,
    val androidReceiveTimestampNs: Long,
    val sensorDataValid: Boolean = true,
    val sensorValidMask: Int = if (sensorDataValid) 255 else 0,
)

data class MappedSensorSample(
    val packet: RawSensorPacket,
    val mappedAndroidTimestampNs: Long,
    val values: List<Double> = packet.sensorValues.map(Int::toDouble),
    val interpolated: Boolean = false,
)

data class SynchronizedFrame(
    val timestampNs: Long,
    val left: MappedSensorSample?,
    val right: MappedSensorSample?,
    val leftValid: Boolean,
    val rightValid: Boolean,
    val synchronizationErrorMs: Double,
) {
    val valid get() = leftValid && rightValid
}

data class ProcessedSynchronizedFrame(
    val frame: SynchronizedFrame,
    val leftContactState: ContactState,
    val rightContactState: ContactState,
    val leftEvent: GaitEvent?,
    val rightEvent: GaitEvent?,
    val leftCycleId: Int,
    val rightCycleId: Int,
    val activityState: ActivityState,
    val usedForMl: Boolean,
    val prediction: Prediction,
)

data class DeviceStatistics(
    val receivedPackets: Long = 0,
    val lostPackets: Long = 0,
    val duplicatePackets: Long = 0,
    val outOfOrderPackets: Long = 0,
    val packetLossPercent: Double = 0.0,
    val effectiveSampleRateHz: Double = 0.0,
    val averageJitterMs: Double = 0.0,
    val clockDriftPpm: Double = 0.0,
    val syncResidualMs: Double = Double.POSITIVE_INFINITY,
)

data class DeviceRuntimeState(
    val side: InsoleSide,
    val deviceId: String? = null,
    val status: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    val statistics: DeviceStatistics = DeviceStatistics(),
    val lastPacketAgeMs: Long? = null,
)

data class GaitSideState(
    val contactState: ContactState = ContactState.AIR,
    val lastEvent: GaitEvent? = null,
    val cycleCount: Int = 0,
)

data class GaitMetrics(
    val cadenceSpm: Double? = null,
    val leftCycleTimeMs: Double? = null,
    val rightCycleTimeMs: Double? = null,
    val leftStanceTimeMs: Double? = null,
    val rightStanceTimeMs: Double? = null,
    val asymmetryPercent: Double? = null,
)

data class Prediction(
    val label: String? = null,
    val confidence: Double? = null,
    val inferenceLatencyMs: Double? = null,
    val abnormalProbability: Double? = null,
)

data class PipelineSnapshot(
    val leftDevice: DeviceRuntimeState = DeviceRuntimeState(InsoleSide.LEFT),
    val rightDevice: DeviceRuntimeState = DeviceRuntimeState(InsoleSide.RIGHT),
    val syncQuality: SyncQuality = SyncQuality.LOST,
    val syncErrorMs: Double? = null,
    val leftGait: GaitSideState = GaitSideState(),
    val rightGait: GaitSideState = GaitSideState(),
    val metrics: GaitMetrics = GaitMetrics(),
    val modelStatus: ModelStatus = ModelStatus.NOT_INSTALLED,
    val prediction: Prediction = Prediction(),
    val activityState: ActivityState = ActivityState.IDLE,
    val analysisActive: Boolean = false,
    val mlWindowCount: Int = 0,
    val predictionFinal: Boolean = false,
    val latestFrame: SynchronizedFrame? = null,
    val leftLive: RawSensorPacket? = null,
    val rightLive: RawSensorPacket? = null,
    val leftHistory: List<LiveSensorPoint> = emptyList(),
    val rightHistory: List<LiveSensorPoint> = emptyList(),
    val calibration: CalibrationSnapshot = CalibrationSnapshot(),
    val message: String = "Menunggu insole",
)

object AcquisitionConfig {
    const val IMU_ENABLED = true
    const val IMU_CAPTURE_ENABLED = false // Temporarily disable IMU acquisition while preserving UI.
    const val SAMPLING_RATE_HZ = 50
    const val SAMPLE_PERIOD_NS = 1_000_000_000L / SAMPLING_RATE_HZ
}

data class SyncConfig(
    val samplePeriodNs: Long = AcquisitionConfig.SAMPLE_PERIOD_NS,
    val bufferCapacity: Int = 512,
    val maxInterpolationGapNs: Long = 45_000_000L,
    val maxNearestErrorNs: Long = 16_000_000L,
    val staleAfterNs: Long = 750_000_000L,
    val goodResidualMs: Double = 4.0,
    val degradedResidualMs: Double = 12.0,
    val minClockSamples: Int = 20,
)

data class SensorThresholdProfile(
    val activationThresholds: List<Double>,
    val deactivationThresholds: List<Double>,
) {
    companion object {
        fun defaults(count: Int) = SensorThresholdProfile(
            activationThresholds = List(count) { 120.0 },
            deactivationThresholds = List(count) { 80.0 },
        )
    }
}

data class GaitFsmConfig(
    val minimumStableSamples: Int = 3,
    val minimumStateDurationNs: Long = 30_000_000L,
    val eventRefractoryPeriodNs: Long = 50_000_000L,
    val filterAlpha: Double = 0.35,
)

data class ActivityDetectionConfig(
    val windowNs: Long = 1_000_000_000L,
    val walkingStableNs: Long = 300_000_000L,
    val stoppedStableNs: Long = 1_000_000_000L,
    val leftMinimumPressureRange: Double = 40.0,
    val rightMinimumPressureRange: Double = 80.0,
    val stoppedPressureRange: Double = 35.0,
    val minimumTransitionsPerSide: Int = 2,
    val minimumValidFrameRatio: Double = 0.90,
    val leftSensorIndices: Set<Int> = (0..7).toSet(),
    val rightSensorIndices: Set<Int> = (0..7).toSet(),
)

data class GaitModelInput(
    val samplingRateHz: Int,
    val channelNames: List<String>,
    val samples: List<List<Float>>,
)

data class ModelMetadata(
    val modelVersion: String,
    val purpose: String,
    val samplingRate: Int,
    val windowType: String,
    val inputLength: Int,
    val stride: Int,
    val channelNames: List<String>,
    val normalizationMean: List<Float>,
    val normalizationStd: List<Float>,
    val classNames: List<String>,
    val decisionThreshold: Float,
    val networkInputLength: Int = inputLength,
)
