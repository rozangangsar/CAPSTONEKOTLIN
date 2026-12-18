package com.example.smart_insole_gait_app

import kotlin.math.abs
import kotlin.math.sqrt

class DeviceClockModel(private val config: SyncConfig = SyncConfig()) {
    // v2 uses a fixed ns/us conversion and the lowest corrected RTT over 20 s.
    private data class Exchange(val at: Long, val offset: Long, val rtt: Long)
    private val exchanges = ArrayDeque<Exchange>()
    private var fourStamp = false
    internal val usesFourStamps get() = fourStamp
    private var legacy = false
    internal val negotiated get() = fourStamp || legacy
    internal val selectedRttNs get() = exchanges.minOfOrNull { it.rtt }
    private var offsetNs = 0L
    fun syncReply(reply: BleProtocol.ClockReply, h1: Long, h4: Long) {
        if (h1 < 0 || h4 < h1 || h4 - h1 > 500_000_000L) return
        val e2 = reply.receivedUs
        if (e2 == null) {
            if (!fourStamp) {
                legacy = true
                addActive(reply.sentUs, h1 + (h4 - h1) / 2, h4 - h1)
            }
            return
        }
        if (e2 < 0 || reply.sentUs < e2 || reply.sentUs > Long.MAX_VALUE / 1000L) return
        val rtt = (h4 - h1) - (reply.sentUs - e2) * 1000L
        if (rtt !in 0L..500_000_000L) return
        if (!fourStamp) {
            reset()
            fourStamp = true
        }
        // Equivalent to ((h1 - e2_ns) + (h4 - e3_ns)) / 2.
        exchanges.addLast(Exchange(h4, h1 - e2 * 1000L + rtt / 2, rtt))
        refreshBest(h4)
    }

    private fun refresh(now: Long) {
        if (exchanges.isEmpty() || now - exchanges.first().at < 20_000_000_000L) return
        refreshBest(now)
    }

    private fun refreshBest(now: Long) {
        if (!fourStamp) return
        while (exchanges.isNotEmpty() && now - exchanges.first().at >= 20_000_000_000L)
            exchanges.removeFirst()
        val best = exchanges.minByOrNull { it.rtt }
        if (best != null) offsetNs = best.offset
        residualMs = if (best == null) Double.POSITIVE_INFINITY else sqrt(exchanges.map {
            val delta = (it.offset - offsetNs) / 1e6
            delta * delta
        }.average())
    }

    fun canMapAt(now: Long): Boolean {
        refresh(now)
        return !fourStamp || (selectedRttNs ?: Long.MAX_VALUE) <= 20_000_000L
    }

    private data class Anchor(val deviceUs: Double, val androidNs: Double, val weight: Double, val rttNs: Long)
    private val passiveAnchors = ArrayDeque<Anchor>()
    private val activeAnchors = ArrayDeque<Anchor>()
    private var slope = 1000.0
    private var intercept = 0.0
    var residualMs: Double = Double.POSITIVE_INFINITY
        private set
    val driftPpm get() = (slope / 1000.0 - 1.0) * 1_000_000.0
    val activeAnchorCount get() = if (fourStamp) exchanges.size else activeAnchors.size
    val stable get() = if (fourStamp) (selectedRttNs ?: Long.MAX_VALUE) <= 20_000_000L else (activeAnchors.size >= 4 || passiveAnchors.size >= config.minClockSamples) && residualMs <= config.degradedResidualMs

    fun reset() {
        fourStamp = false
        legacy = false
        exchanges.clear()
        offsetNs = 0
        passiveAnchors.clear()
        activeAnchors.clear()
        slope = 1000.0
        intercept = 0.0
        residualMs = Double.POSITIVE_INFINITY
    }

    fun add(deviceTimestampUs: Long, androidTimestampNs: Long, weight: Double = 1.0) {
        if (fourStamp) return
        passiveAnchors.addLast(Anchor(deviceTimestampUs.toDouble(), androidTimestampNs.toDouble(), weight, Long.MAX_VALUE))
        while (passiveAnchors.size > 3000) passiveAnchors.removeFirst()
        fit()
    }

    private fun addActive(deviceTimestampUs: Long, androidTimestampNs: Long, rttNs: Long) {
        val rttMs = (rttNs / 1_000_000.0).coerceAtLeast(0.5)
        activeAnchors.addLast(Anchor(deviceTimestampUs.toDouble(), androidTimestampNs.toDouble(), 1.0 / rttMs, rttNs))
        while (activeAnchors.size > 64) activeAnchors.removeFirst()
        fit()
    }

    fun map(deviceTimestampUs: Long): Long = if (fourStamp) deviceTimestampUs * 1000L + offsetNs else (slope * deviceTimestampUs + intercept).toLong()

    private fun fit() {
        val source: Collection<Anchor> = if (activeAnchors.size >= 4) {
            activeAnchors.sortedBy { it.rttNs }.take(maxOf(4, activeAnchors.size / 2))
        } else passiveAnchors
        if (source.size < 2) return
        var selected = source.toList()
        repeat(2) {
            val model = regression(selected) ?: return
            slope = model.first
            intercept = model.second
            val residuals = selected.map { abs(it.androidNs - (slope * it.deviceUs + intercept)) }
            val median = residuals.sorted()[residuals.size / 2]
            val limit = maxOf(500_000.0, median * 3.0)
            selected = source.filter { abs(it.androidNs - (slope * it.deviceUs + intercept)) <= limit }
            if (selected.size < 2) return
        }
        val squared = selected.sumOf {
            val error = it.androidNs - (slope * it.deviceUs + intercept)
            error * error
        }
        residualMs = sqrt(squared / selected.size) / 1_000_000.0
    }

    private fun regression(values: List<Anchor>): Pair<Double, Double>? {
        if (values.size < 2) return null
        val totalWeight = values.sumOf { it.weight }
        val meanX = values.sumOf { it.deviceUs * it.weight } / totalWeight
        val meanY = values.sumOf { it.androidNs * it.weight } / totalWeight
        val xx = values.sumOf { (it.deviceUs - meanX) * (it.deviceUs - meanX) * it.weight }
        if (xx == 0.0) return null
        val xy = values.sumOf { (it.deviceUs - meanX) * (it.androidNs - meanY) * it.weight }
        val fittedSlope = (xy / xx).coerceIn(999.0, 1001.0)
        return fittedSlope to meanY - fittedSlope * meanX
    }
}

class SequenceTracker {
    private var lastSequence: Long? = null
    private var lastDeviceUs: Long? = null
    private var received = 0L
    private var lost = 0L
    private var duplicate = 0L
    private var outOfOrder = 0L
    private val intervalsNs = ArrayDeque<Long>()
    private var lastReceiveNs: Long? = null

    fun update(packet: RawSensorPacket): Boolean {
        val restarted = lastDeviceUs?.let { packet.deviceTimestampUs < it } == true
        if (restarted) resetCountersForEpoch()
        lastSequence?.let { previous ->
            val delta = (packet.sequence - previous) and 0xffff_ffffL
            when {
                delta == 0L -> duplicate++
                delta < 0x8000_0000L -> lost += (delta - 1).coerceAtLeast(0)
                else -> outOfOrder++
            }
        }
        lastReceiveNs?.let {
            intervalsNs.addLast(packet.androidReceiveTimestampNs - it)
            while (intervalsNs.size > 200) intervalsNs.removeFirst()
        }
        lastSequence = packet.sequence
        lastDeviceUs = packet.deviceTimestampUs
        lastReceiveNs = packet.androidReceiveTimestampNs
        received++
        return restarted
    }

    fun snapshot(clock: DeviceClockModel): DeviceStatistics {
        val intervalMean = intervalsNs.takeIf { it.isNotEmpty() }?.average() ?: 0.0
        val jitter = intervalsNs.takeIf { it.isNotEmpty() }
            ?.map { abs(it - intervalMean) }?.average()?.div(1_000_000.0) ?: 0.0
        val total = received + lost
        return DeviceStatistics(
            receivedPackets = received,
            lostPackets = lost,
            duplicatePackets = duplicate,
            outOfOrderPackets = outOfOrder,
            packetLossPercent = if (total == 0L) 0.0 else lost * 100.0 / total,
            effectiveSampleRateHz = if (intervalMean <= 0.0) 0.0 else 1_000_000_000.0 / intervalMean,
            averageJitterMs = jitter,
            clockDriftPpm = clock.driftPpm,
            syncResidualMs = clock.residualMs,
        )
    }

    private fun resetCountersForEpoch() {
        lastSequence = null
        lastDeviceUs = null
        intervalsNs.clear()
        lastReceiveNs = null
    }
}

class SampleRingBuffer(private val capacity: Int) {
    private val samples = ArrayDeque<MappedSensorSample>()
    fun clear() = samples.clear()
    fun add(sample: MappedSensorSample) {
        samples.addLast(sample)
        while (samples.size > capacity) samples.removeFirst()
    }
    fun earliest() = samples.firstOrNull()?.mappedAndroidTimestampNs
    fun latestTimestamp(): Long? = samples.lastOrNull()?.mappedAndroidTimestampNs

    fun sampleAt(timestampNs: Long, config: SyncConfig): MappedSensorSample? {
        if (samples.isEmpty()) return null
        val before = samples.lastOrNull { it.mappedAndroidTimestampNs <= timestampNs }
        val after = samples.firstOrNull { it.mappedAndroidTimestampNs >= timestampNs }
        if (before != null && after != null && before !== after) {
            val gap = after.mappedAndroidTimestampNs - before.mappedAndroidTimestampNs
            if (gap in 1..config.maxInterpolationGapNs && before.values.size == after.values.size) {
                val ratio = (timestampNs - before.mappedAndroidTimestampNs).toDouble() / gap
                return before.copy(
                    mappedAndroidTimestampNs = timestampNs,
                    values = before.values.indices.map { before.values[it] + (after.values[it] - before.values[it]) * ratio },
                    interpolated = true,
                )
            }
        }
        val nearest = listOfNotNull(before, after).minByOrNull { abs(it.mappedAndroidTimestampNs - timestampNs) }
        return nearest?.takeIf { abs(it.mappedAndroidTimestampNs - timestampNs) <= config.maxNearestErrorNs }
    }
}

class DualInsoleSynchronizer(
    private val config: SyncConfig = SyncConfig(),
    private val requireReply: Boolean = false,
) {
    val leftClock = DeviceClockModel(config)
    val rightClock = DeviceClockModel(config)
    val leftTracker = SequenceTracker()
    val rightTracker = SequenceTracker()
    private val leftBuffer = SampleRingBuffer(config.bufferCapacity)
    private val rightBuffer = SampleRingBuffer(config.bufferCapacity)
    private var nextTimelineNs: Long? = null
    private var lastLeftReceiveNs: Long? = null
    private var lastRightReceiveNs: Long? = null
    fun syncReply(side: InsoleSide, reply: BleProtocol.ClockReply, h1: Long, h4: Long) {
        val model = clock(side)
        val oldOffset = model.map(0)
        val active = model.usesFourStamps
        model.syncReply(reply, h1, h4)
        if (model.usesFourStamps && (!active || model.map(0) != oldOffset)) buffer(side).clear()
    }

    fun accept(packet: RawSensorPacket): List<SynchronizedFrame> {
        val clock = clock(packet.side)
        val tracker = tracker(packet.side)
        if (tracker.update(packet)) {
            clock.reset()
            buffer(packet.side).clear()
            nextTimelineNs = null
        }
        val now = packet.androidReceiveTimestampNs
        if (!leftClock.canMapAt(now) || !rightClock.canMapAt(now)) {
            leftBuffer.clear()
            rightBuffer.clear()
            return emptyList()
        }
        clock.add(packet.deviceTimestampUs, now)
        if (!packet.sensorDataValid || (requireReply && !clock.negotiated)) return emptyList()
        val mapped = MappedSensorSample(packet, clock.map(packet.deviceTimestampUs))
        val ring = buffer(packet.side)
        if (clock.usesFourStamps && abs(now - mapped.mappedAndroidTimestampNs) > 100_000_000L) {
            ring.clear()
            return emptyList()
        }
        if ((ring.latestTimestamp() ?: Long.MIN_VALUE) >= mapped.mappedAndroidTimestampNs) ring.clear()
        ring.add(mapped)
        if (packet.side == InsoleSide.LEFT) lastLeftReceiveNs = packet.androidReceiveTimestampNs else lastRightReceiveNs = packet.androidReceiveTimestampNs

        if (!leftClock.stable || !rightClock.stable) return emptyList()
        if (leftClock.usesFourStamps || rightClock.usesFourStamps) {
            val first = maxOf(leftBuffer.earliest() ?: return emptyList(), rightBuffer.earliest() ?: return emptyList())
            val period = config.samplePeriodNs
            nextTimelineNs = maxOf(nextTimelineNs ?: 0L, ((first + period - 1) / period) * period)
        } else if (nextTimelineNs == null) {
            val start = maxOf(leftBuffer.latestTimestamp() ?: return emptyList(), rightBuffer.latestTimestamp() ?: return emptyList())
            nextTimelineNs = start - start % config.samplePeriodNs
        }

        val limit = minOf(leftBuffer.latestTimestamp() ?: return emptyList(), rightBuffer.latestTimestamp() ?: return emptyList())
        val frames = mutableListOf<SynchronizedFrame>()
        while ((nextTimelineNs ?: Long.MAX_VALUE) <= limit && frames.size < 50) {
            val timestamp = nextTimelineNs!!
            val left = leftBuffer.sampleAt(timestamp, config)
            val right = rightBuffer.sampleAt(timestamp, config)
            val error = maxOf(
                left?.let { abs(leftClock.map(it.packet.deviceTimestampUs) - timestamp) / 1_000_000.0 } ?: Double.POSITIVE_INFINITY,
                right?.let { abs(rightClock.map(it.packet.deviceTimestampUs) - timestamp) / 1_000_000.0 } ?: Double.POSITIVE_INFINITY,
            )
            frames += SynchronizedFrame(timestamp, left, right, left != null, right != null, error)
            nextTimelineNs = timestamp + config.samplePeriodNs
        }
        return frames
    }

    fun quality(nowNs: Long): SyncQuality {
        if (requireReply && (!leftClock.negotiated || !rightClock.negotiated)) return SyncQuality.SYNCING
        if (!leftClock.canMapAt(nowNs) || !rightClock.canMapAt(nowNs)) return SyncQuality.SYNCING
        if (lastLeftReceiveNs == null || lastRightReceiveNs == null) return SyncQuality.LOST
        if (nowNs - lastLeftReceiveNs!! > config.staleAfterNs || nowNs - lastRightReceiveNs!! > config.staleAfterNs) return SyncQuality.LOST
        if (!leftClock.stable || !rightClock.stable) return SyncQuality.SYNCING
        val residual = maxOf(leftClock.residualMs, rightClock.residualMs)
        return when {
            residual <= config.goodResidualMs -> SyncQuality.GOOD
            residual <= config.degradedResidualMs -> SyncQuality.DEGRADED
            else -> SyncQuality.LOST
        }
    }

    fun statistics(side: InsoleSide) = tracker(side).snapshot(clock(side))
    private fun clock(side: InsoleSide) = if (side == InsoleSide.LEFT) leftClock else rightClock
    private fun tracker(side: InsoleSide) = if (side == InsoleSide.LEFT) leftTracker else rightTracker
    private fun buffer(side: InsoleSide) = if (side == InsoleSide.LEFT) leftBuffer else rightBuffer
}
