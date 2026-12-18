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
    private var synchronizer = DualInsoleSynchronizer(config, requireReply = true)
    private val ble = DualBleManager(context, scope)
    suspend fun configureWifi(side: InsoleSide, payload: ByteArray, pin: String? = null) = ble.configureWifi(side, payload, pin)
    private val leftGaitProcessor = AdaptivePressureGait(InsoleSide.LEFT)
    private val rightGaitProcessor = AdaptivePressureGait(InsoleSide.RIGHT)
    private var metricsAccumulator = GaitMetricsAccumulator()
    private val activityDetector = ActivityDetector()
    private val calibration = SensorCalibration()
    var onPacket: suspend (ReceivedMeasurement) -> Unit = {}
    var onFrame: suspend (ProcessedSynchronizedFrame) -> Unit = {}
    private val mutableSnapshot = MutableStateFlow(PipelineSnapshot())
    val snapshot: StateFlow<PipelineSnapshot> = mutableSnapshot.asStateFlow()
    private var latestLeftPacket: RawSensorPacket? = null
    private var latestRightPacket: RawSensorPacket? = null
    private val leftHistory = ArrayDeque<LiveSensorPoint>()
    private val rightHistory = ArrayDeque<LiveSensorPoint>()
    private var processingJob: Job? = null
    private var uiJob: Job? = null
    private var leftDevice = DeviceRuntimeState(InsoleSide.LEFT)
    private var rightDevice = DeviceRuntimeState(InsoleSide.RIGHT)
    private var leftGait = GaitSideState()
    private var rightGait = GaitSideState()
    private var metrics = GaitMetrics()
    private var latestFrame: SynchronizedFrame? = null
    private var lastLeftPacketNs: Long? = null
    private var lastRightPacketNs: Long? = null
    private var latestPrediction = Prediction()
    private var inferenceCount = 0
    private var predictionFinal = false

    fun start() {
        if (processingJob?.isActive == true) { ble.start(); return }
        processingJob = scope.launch {
            ble.events.collect { event ->
                when (event) {
                    is BleEvent.Packet -> processPacket(event.value)
                    is BleEvent.ClockAnchor -> synchronizer.syncReply(event.side, event.reply, event.sentNs, event.receivedNs)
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
        ble.stop()

    }

    private fun resetGait() {
        leftGaitProcessor.reset()
        rightGaitProcessor.reset()
        leftGait = GaitSideState()
        rightGait = GaitSideState()
        metricsAccumulator = GaitMetricsAccumulator()
        metrics = GaitMetrics()
    }
    fun beginRecording() {
        resetGait()
        activityDetector.start()
    }
    fun endRecording() { activityDetector.stop() }
    fun startCalibration(kind: CalibrationKind) {
        val now = SystemClock.elapsedRealtimeNanos()
        calibration.begin(kind, listOfNotNull(liveValues(latestLeftPacket, now, 500_000_000), liveValues(latestRightPacket, now, 500_000_000)), now)
        publishSnapshot()
    }

    private suspend fun processPacket(packet: RawSensorPacket) {
        val old = if (packet.side == InsoleSide.LEFT) latestLeftPacket else latestRightPacket
        if (old != null && (old.deviceId != packet.deviceId || packet.deviceTimestampUs < old.deviceTimestampUs)) {
            synchronizer = DualInsoleSynchronizer(config, requireReply = true)
            resetGait()
            latestFrame = null
            (if (packet.side == InsoleSide.LEFT) leftHistory else rightHistory).clear()
        }
        val derived = calibration.observe(packet)
        onPacket(ReceivedMeasurement(packet, derived))
        if (packet.side == InsoleSide.LEFT) latestLeftPacket = packet else latestRightPacket = packet
        val history = if (packet.side == InsoleSide.LEFT) leftHistory else rightHistory
        history.addLast(LiveSensorPoint(packet.androidReceiveTimestampNs, packet.sensorValues.mapIndexed { i,v -> if (packet.sensorValidMask and (1 shl i) != 0) v else -1 }, derived.filtered))
        while (history.size > AcquisitionConfig.SAMPLING_RATE_HZ * 10 + 20 || (history.firstOrNull()?.timestampNs ?: packet.androidReceiveTimestampNs) < packet.androidReceiveTimestampNs - 10_000_000_000L) history.removeFirst()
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
                val result = leftGaitProcessor.process(frame.timestampNs, frame.left.values.map { it.toFloat().toDouble() })
                leftEvent = result.event
                leftGait = leftGait.copy(contactState = result.state, lastEvent = result.event ?: leftGait.lastEvent, cycleCount = leftGait.cycleCount + if (result.completedCycle != null) 1 else 0)
                metrics = metricsAccumulator.accept(InsoleSide.LEFT, frame.timestampNs, result.event, result.completedCycle)
            }
            if (frame.rightValid && frame.right != null) {
                val result = rightGaitProcessor.process(frame.timestampNs, frame.right.values.map { it.toFloat().toDouble() })
                rightEvent = result.event
                rightGait = rightGait.copy(contactState = result.state, lastEvent = result.event ?: rightGait.lastEvent, cycleCount = rightGait.cycleCount + if (result.completedCycle != null) 1 else 0)
                metrics = metricsAccumulator.accept(InsoleSide.RIGHT, frame.timestampNs, result.event, result.completedCycle)
            }
            if (!frame.leftValid) {
                leftGaitProcessor.reset()
                leftGait = GaitSideState(cycleCount=leftGait.cycleCount)
            }
            if (!frame.rightValid) {
                rightGaitProcessor.reset()
                rightGait = GaitSideState(cycleCount=rightGait.cycleCount)
            }
            if (!frame.valid) {
                metricsAccumulator = GaitMetricsAccumulator()
                metrics = GaitMetrics()
            }
            val activity = activityDetector.accept(frame)
            val usedForMl = frame.valid && activity.state == ActivityState.WALKING
            onFrame(ProcessedSynchronizedFrame(
                frame, leftGait.contactState, rightGait.contactState,
                leftEvent, rightEvent, leftGait.cycleCount, rightGait.cycleCount,
                activity.state, usedForMl, latestPrediction,
            ))
        }
    }

    private fun updateConnection(event: BleEvent.State) {
        if (event.status == ConnectionStatus.DISCONNECTED || event.status == ConnectionStatus.STALE) {
            calibration.invalidate(event.side)
            resetGait()
            if (event.side == InsoleSide.LEFT) { latestLeftPacket = null; leftHistory.clear() }
            else { latestRightPacket = null; rightHistory.clear() }
            synchronizer = DualInsoleSynchronizer(config, requireReply = true)
            latestFrame = null
        }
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
                latestRightPacket?.let { now - it.androidReceiveTimestampNs < config.staleAfterNs && !it.sensorDataValid } == true -> "Sebagian kanal belum tersedia"
            liveValues(latestLeftPacket, now, config.staleAfterNs) == null && liveValues(latestRightPacket, now, config.staleAfterNs) == null -> "Menunggu insole"
            liveValues(latestLeftPacket, now, config.staleAfterNs) == null || liveValues(latestRightPacket, now, config.staleAfterNs) == null -> "Satu insole aktif"
            quality == SyncQuality.SYNCING -> "Menyinkronkan insole"
            quality == SyncQuality.LOST -> "Sinkronisasi terputus"
            quality == SyncQuality.DEGRADED -> "Sinkronisasi terbatas"
            else -> "Kedua insole tersinkron"
        }
        mutableSnapshot.value = PipelineSnapshot(
            leftDevice = leftDevice,
            rightDevice = rightDevice,
            syncQuality = quality,
            syncErrorMs = latestFrame?.synchronizationErrorMs,
            leftGait = leftGait,
            rightGait = rightGait,
            metrics = metrics,
            modelStatus = ModelStatus.TEST_MODEL,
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
            calibration = calibration.snapshot(now),
            message = message,
        )
    }

    private fun withPacketAge(device: DeviceRuntimeState, lastPacketNs: Long?, nowNs: Long): DeviceRuntimeState {
        if (lastPacketNs == null) return device
        val ageMs = (nowNs - lastPacketNs) / 1_000_000
        val currentStatus = if (ageMs > config.staleAfterNs / 1_000_000 && device.status == ConnectionStatus.CONNECTED) ConnectionStatus.STALE else device.status
        return device.copy(status = currentStatus, lastPacketAgeMs = ageMs)
    }
}

