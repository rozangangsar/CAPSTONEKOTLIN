package com.example.smart_insole_gait_app

enum class InsoleSide { LEFT, RIGHT }
enum class ConnectionStatus { DISCONNECTED, SCANNING, CONNECTING, DISCOVERING, CONNECTED, STALE }
enum class SyncQuality { SYNCING, GOOD, DEGRADED, LOST }
enum class ContactState { AIR, HEEL_ONLY, HEEL_MID, FOOT_FLAT, MID_FRONT, FOREFOOT_ONLY, TOE_ONLY, SWING_HEEL_BIAS }
enum class GaitEvent { HES, FOF, HER, TOF, TOF_WITHOUT_PUSH_OFF, STANCE_SHIFT_BACK }
enum class ModelStatus { NOT_INSTALLED, TEST_MODEL, READY, ERROR }

data class RawSensorPacket(
    val deviceId: String,
    val side: InsoleSide,
    val sequence: Long,
    val deviceTimestampUs: Long,
    val sensorValues: List<Int>,
    val imuValues: List<Int>,
    val androidReceiveTimestampNs: Long,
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
    val latestFrame: SynchronizedFrame? = null,
    val message: String = "NO LIVE SENSOR DATA",
)

data class SyncConfig(
    val samplePeriodNs: Long = 10_000_000L,
    val bufferCapacity: Int = 512,
    val maxInterpolationGapNs: Long = 20_000_000L,
    val maxNearestErrorNs: Long = 7_000_000L,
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
)
