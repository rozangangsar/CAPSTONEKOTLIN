package com.example.smart_insole_gait_app

import android.content.Context
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class LiveSensorRepository(context: Context, private val scope: CoroutineScope) {
    private val config = SyncConfig()
    private val synchronizer = DualInsoleSynchronizer(config)
    private val ble = DualBleManager(context, scope)
    private val leftGaitProcessor = SideGaitProcessor(InsoleSide.LEFT, SensorThresholdProfile.defaults(8))
    private val rightGaitProcessor = SideGaitProcessor(InsoleSide.RIGHT, SensorThresholdProfile.defaults(8))
    private val metricsAccumulator = GaitMetricsAccumulator()
    private val activityDetector = ActivityDetector()
    private val classifier: GaitClassifier = runCatching { TfliteGaitClassifier(context) }
        .getOrElse { Log.e("SmartInsolePipeline", "Model load failed", it); ModelNotInstalledClassifier() }
    private val mlInputBuffer = ArrayDeque<SynchronizedFrame>()
    private val mutableSnapshot = MutableStateFlow(PipelineSnapshot())
    private val mutableFrames = MutableSharedFlow<ProcessedSynchronizedFrame>(extraBufferCapacity = 512)
    val snapshot: StateFlow<PipelineSnapshot> = mutableSnapshot.asStateFlow()
    val frames: SharedFlow<ProcessedSynchronizedFrame> = mutableFrames.asSharedFlow()
    private val mutablePackets = MutableSharedFlow<RawSensorPacket>(extraBufferCapacity = 512)
    val packets: SharedFlow<RawSensorPacket> = mutablePackets.asSharedFlow()
    private var latestLeftPacket: RawSensorPacket? = null
    private var latestRightPacket: RawSensorPacket? = null
    private val leftHistory = ArrayDeque<LiveSensorPoint>()
    private val rightHistory = ArrayDeque<LiveSensorPoint>()
    private var processingJob: Job? = null
    private var uiJob: Job? = null
    private var inferenceJob: Job? = null
    private var leftDevice = DeviceRuntimeState(InsoleSide.LEFT)
    private var rightDevice = DeviceRuntimeState(InsoleSide.RIGHT)
    private var leftGait = GaitSideState()
    private var rightGait = GaitSideState()
    private var metrics = GaitMetrics()
    private var latestFrame: SynchronizedFrame? = null
    private var lastLeftPacketNs: Long? = null
    private var lastRightPacketNs: Long? = null
    private val recentLeft = ArrayDeque<List<Int>>()
    private val recentRight = ArrayDeque<List<Int>>()
    private var uiTicks = 0
    private var framesSinceInference = 0
    private var latestPrediction = Prediction()
    private var modelError: String? = null
    private val windowPredictions = ArrayDeque<Prediction>()
    private var inferenceCount = 0
    private var predictionFinal = false

    fun start() {
        if (processingJob?.isActive == true) return
        processingJob = scope.launch {
            ble.events.collect { event ->
                when (event) {
                    is BleEvent.Packet -> processPacket(event.value)
                    is BleEvent.ClockAnchor -> synchronizer.addActiveClockAnchor(event.side, event.deviceUs, event.midpointAndroidNs, event.rttNs)
                    is BleEvent.State -> updateConnection(event)
                }
            }
        }
        uiJob = scope.launch {
            while (isActive) {
                publishSnapshot()
                delay(100)
            }
        }
        ble.start()
    }

    fun stop() {
        processingJob?.cancel()
        uiJob?.cancel()
        inferenceJob?.cancel()
        ble.stop()
        classifier.close()
    }

    fun startAnalysis() {
        activityDetector.start()
        mlInputBuffer.clear()
        windowPredictions.clear()
        latestPrediction = Prediction()
        inferenceCount = 0
        predictionFinal = false
        framesSinceInference = 0
    }

    fun stopAnalysis() {
        activityDetector.stop()
        predictionFinal = inferenceCount >= 3
    }

    fun calibrationBaseline(): Map<String, Double> = buildMap {
        val now = SystemClock.elapsedRealtimeNanos()
        require(liveValues(latestLeftPacket, now, config.staleAfterNs) != null && liveValues(latestRightPacket, now, config.staleAfterNs) != null) { "Both insoles must be sending fresh data" }
        require(latestLeftPacket?.sensorDataValid == true && latestRightPacket?.sensorDataValid == true) { "Sensor I2C invalid. Fix hardware before calibration" }
        require(recentLeft.size >= 60 && recentRight.size >= 60) { "Need at least 60 fresh samples from each insole" }
        require(recentLeft.all { it.size == 8 } && recentRight.all { it.size == 8 }) { "Expected eight sensors per insole" }
        averages(recentLeft).forEachIndexed { index, value -> put("left_fsr${index + 1}", value) }
        averages(recentRight).forEachIndexed { index, value -> put("right_fsr${index + 1}", value) }
    }

    fun beginCalibration() {
        recentLeft.clear()
        recentRight.clear()
    }

    fun applyCalibration(baseline: Map<String, Double>) {
        fun profile(prefix: String): SensorThresholdProfile {
            val activation = (1..8).map { index -> maxOf(80.0, (baseline["${prefix}_fsr$index"] ?: 0.0) * 0.20) }
            return SensorThresholdProfile(activation, activation.map { it * 0.70 })
        }
        leftGaitProcessor.updateThresholdProfile(profile("left"))
        rightGaitProcessor.updateThresholdProfile(profile("right"))
    }

    private fun averages(samples: ArrayDeque<List<Int>>): List<Double> {
        val count = samples.firstOrNull()?.size ?: return emptyList()
        return List(count) { index -> samples.map { it[index].toDouble() }.average() }
    }

    private fun processPacket(packet: RawSensorPacket) {
        mutablePackets.tryEmit(packet)
        if (packet.side == InsoleSide.LEFT) latestLeftPacket = packet else latestRightPacket = packet
        val history = if (packet.side == InsoleSide.LEFT) leftHistory else rightHistory
        history.addLast(LiveSensorPoint(packet.androidReceiveTimestampNs, packet.sensorValues))
        while (history.size > 180 || (history.firstOrNull()?.timestampNs ?: packet.androidReceiveTimestampNs) < packet.androidReceiveTimestampNs - 5_000_000_000L) history.removeFirst()
        val recent = if (packet.side == InsoleSide.LEFT) recentLeft else recentRight
        recent.addLast(packet.sensorValues)
        while (recent.size > 300) recent.removeFirst()
        val frames = synchronizer.accept(packet)
        val stats = synchronizer.statistics(packet.side)
        if (packet.side == InsoleSide.LEFT) {
            lastLeftPacketNs = packet.androidReceiveTimestampNs
            leftDevice = leftDevice.copy(deviceId = packet.deviceId, status = ConnectionStatus.CONNECTED, statistics = stats, lastPacketAgeMs = 0)
        } else {
            lastRightPacketNs = packet.androidReceiveTimestampNs
            rightDevice = rightDevice.copy(deviceId = packet.deviceId, status = ConnectionStatus.CONNECTED, statistics = stats, lastPacketAgeMs = 0)
        }

        frames.forEach { frame ->
            latestFrame = frame
            var leftEvent: GaitEvent? = null
            var rightEvent: GaitEvent? = null
            if (frame.leftValid && frame.left != null) {
                val result = leftGaitProcessor.process(frame.timestampNs, frame.left.values)
                leftEvent = result.event
                leftGait = leftGait.copy(contactState = result.state, lastEvent = result.event ?: leftGait.lastEvent, cycleCount = leftGait.cycleCount + if (result.completedCycle != null) 1 else 0)
                metrics = metricsAccumulator.accept(InsoleSide.LEFT, frame.timestampNs, result.event, result.completedCycle)
            }
            if (frame.rightValid && frame.right != null) {
                val result = rightGaitProcessor.process(frame.timestampNs, frame.right.values)
                rightEvent = result.event
                rightGait = rightGait.copy(contactState = result.state, lastEvent = result.event ?: rightGait.lastEvent, cycleCount = rightGait.cycleCount + if (result.completedCycle != null) 1 else 0)
                metrics = metricsAccumulator.accept(InsoleSide.RIGHT, frame.timestampNs, result.event, result.completedCycle)
            }
            val activity = activityDetector.accept(frame)
            if (activity.enteredWalking) {
                mlInputBuffer.clear()
                framesSinceInference = 0
            }
            val usedForMl = frame.valid && activity.state == ActivityState.WALKING
            if (usedForMl) {
                mlInputBuffer.addLast(frame)
                while (mlInputBuffer.size > 500) mlInputBuffer.removeFirst()
                scheduleInference()
            } else {
                mlInputBuffer.clear()
                framesSinceInference = 0
            }
            mutableFrames.tryEmit(ProcessedSynchronizedFrame(
                frame, leftGait.contactState, rightGait.contactState,
                leftEvent, rightEvent, leftGait.cycleCount, rightGait.cycleCount,
                activity.state, usedForMl, latestPrediction,
            ))
        }
    }

    private fun scheduleInference() {
        val metadata = classifier.metadata ?: return
        if (mlInputBuffer.size < metadata.inputLength || ++framesSinceInference < metadata.stride) return
        if (synchronizer.quality(SystemClock.elapsedRealtimeNanos()) == SyncQuality.LOST || inferenceJob?.isActive == true) return
        framesSinceInference = 0
        val frames = mlInputBuffer.takeLast(metadata.inputLength)
        val samples = frames.map { frame ->
            metadata.channelNames.mapIndexed { index, name -> channelValue(name, frame, metadata.normalizationMean[index]) }
        }
        inferenceJob = scope.launch {
            runCatching { classifier.classify(GaitModelInput(metadata.samplingRate, metadata.channelNames, samples)) }
                .onSuccess {
                    windowPredictions.addLast(it)
                    while (windowPredictions.size > 10) windowPredictions.removeFirst()
                    inferenceCount++
                    latestPrediction = aggregatePredictions(windowPredictions)
                    predictionFinal = windowPredictions.size >= 10
                    modelError = null
                }
                .onFailure { modelError = it.message ?: "Inference failed"; Log.e("SmartInsolePipeline", "Inference failed", it) }
        }
    }

    private fun aggregatePredictions(values: Collection<Prediction>): Prediction {
        val probabilities = values.mapNotNull { it.abnormalProbability }
        if (probabilities.isEmpty()) return values.lastOrNull() ?: Prediction()
        val abnormal = probabilities.average()
        return Prediction(
            label = if (abnormal >= 0.5) "ABNORMAL" else "NORMAL",
            confidence = maxOf(abnormal, 1.0 - abnormal),
            inferenceLatencyMs = values.lastOrNull()?.inferenceLatencyMs,
            abnormalProbability = abnormal,
        )
    }

    private fun channelValue(name: String, frame: SynchronizedFrame, missingValue: Float): Float {
        val side = if (name.startsWith("left_")) frame.left else frame.right
        val field = name.substringAfter('_')
        if (field.startsWith("fsr")) return side?.values?.getOrNull(field.removePrefix("fsr").toInt() - 1)?.toFloat() ?: missingValue
        val imuIndex = listOf("imu_ax", "imu_ay", "imu_az", "imu_gx", "imu_gy", "imu_gz").indexOf(field)
        return side?.packet?.imuValues?.getOrNull(imuIndex)?.toFloat() ?: missingValue
    }

    private fun updateConnection(event: BleEvent.State) {
        val current = if (event.side == InsoleSide.LEFT) leftDevice else rightDevice
        val updated = current.copy(deviceId = event.deviceId ?: current.deviceId, status = event.status)
        if (event.side == InsoleSide.LEFT) leftDevice = updated else rightDevice = updated
    }

    private fun publishSnapshot() {
        val now = SystemClock.elapsedRealtimeNanos()
        leftDevice = withPacketAge(leftDevice, lastLeftPacketNs, now)
        rightDevice = withPacketAge(rightDevice, lastRightPacketNs, now)
        val quality = synchronizer.quality(now)
        val message = when {
            latestLeftPacket?.let { now - it.androidReceiveTimestampNs < config.staleAfterNs && !it.sensorDataValid } == true ||
                latestRightPacket?.let { now - it.androidReceiveTimestampNs < config.staleAfterNs && !it.sensorDataValid } == true -> "Live packets received. Some sensors unavailable (I2C); gait analysis paused."
            liveValues(latestLeftPacket, now, config.staleAfterNs) == null && liveValues(latestRightPacket, now, config.staleAfterNs) == null -> "Waiting for sensor data"
            liveValues(latestLeftPacket, now, config.staleAfterNs) == null || liveValues(latestRightPacket, now, config.staleAfterNs) == null -> "One insole live. Connect both for gait analysis."
            quality == SyncQuality.SYNCING -> "Synchronizing device clocks"
            quality == SyncQuality.LOST -> "Synchronization lost"
            quality == SyncQuality.DEGRADED -> "Live data, synchronization degraded"
            else -> "Live bilateral sensor data"
        }
        mutableSnapshot.value = PipelineSnapshot(
            leftDevice = leftDevice,
            rightDevice = rightDevice,
            syncQuality = quality,
            syncErrorMs = latestFrame?.synchronizationErrorMs,
            leftGait = leftGait,
            rightGait = rightGait,
            metrics = metrics,
            modelStatus = if (modelError == null) classifier.status else ModelStatus.ERROR,
            prediction = latestPrediction,
            activityState = activityDetector.state,
            analysisActive = activityDetector.analysisActive,
            mlWindowCount = inferenceCount,
            predictionFinal = predictionFinal,
            latestFrame = latestFrame,
            leftLive = liveValues(latestLeftPacket, now, config.staleAfterNs),
            rightLive = liveValues(latestRightPacket, now, config.staleAfterNs),
            leftHistory = leftHistory.toList(),
            rightHistory = rightHistory.toList(),
            message = message,
        )
        if (++uiTicks % 10 == 0) {
            Log.i("SmartInsolePipeline", "quality=$quality left=${leftDevice.status} right=${rightDevice.status} " +
                "leftHz=${leftDevice.statistics.effectiveSampleRateHz} rightHz=${rightDevice.statistics.effectiveSampleRateHz} " +
                "leftResidual=${leftDevice.statistics.syncResidualMs} rightResidual=${rightDevice.statistics.syncResidualMs} " +
                "leftDrift=${leftDevice.statistics.clockDriftPpm} rightDrift=${rightDevice.statistics.clockDriftPpm} " +
                "active=${synchronizer.leftClock.activeAnchorCount}/${synchronizer.rightClock.activeAnchorCount} frame=${latestFrame != null} " +
                "activity=${activityDetector.state} model=${classifier.status} prediction=${latestPrediction.label} " +
                "windows=$inferenceCount final=$predictionFinal latency=${latestPrediction.inferenceLatencyMs} " +
                "activityMetrics=${activityDetector.diagnostics}")
        }
    }

    private fun withPacketAge(device: DeviceRuntimeState, lastPacketNs: Long?, nowNs: Long): DeviceRuntimeState {
        if (lastPacketNs == null) return device
        val ageMs = (nowNs - lastPacketNs) / 1_000_000
        val currentStatus = if (ageMs > config.staleAfterNs / 1_000_000 && device.status == ConnectionStatus.CONNECTED) ConnectionStatus.STALE else device.status
        return device.copy(status = currentStatus, lastPacketAgeMs = ageMs)
    }
}

