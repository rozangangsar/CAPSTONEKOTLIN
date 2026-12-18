package com.example.smart_insole_gait_app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

sealed interface BleEvent {
    data class Packet(val value: RawSensorPacket) : BleEvent
    data class ClockAnchor(val side: InsoleSide, val reply: BleProtocol.ClockReply, val sentNs: Long, val receivedNs: Long) : BleEvent
    data class State(val side: InsoleSide, val deviceId: String?, val status: ConnectionStatus, val message: String? = null) : BleEvent
}

class DualBleManager(private val context: Context, private val scope: CoroutineScope) {
    private val eventsChannel = Channel<BleEvent>(Channel.BUFFERED)
    val events = eventsChannel.receiveAsFlow()
    private val bluetoothManager = context.getSystemService(BluetoothManager::class.java)
    private val adapter: BluetoothAdapter? get() = bluetoothManager?.adapter
    private val scanner: BluetoothLeScanner? get() = adapter?.bluetoothLeScanner
    private var scanning = false
    private var retryJob: Job? = null

    private val connections = mapOf(
        InsoleSide.LEFT to InsoleConnection(context, InsoleSide.LEFT, "SmartInsole-Left", scope, eventsChannel, ::ensureScanning),
        InsoleSide.RIGHT to InsoleConnection(context, InsoleSide.RIGHT, "SmartInsole-Right", scope, eventsChannel, ::ensureScanning),
    )

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val name = result.device.name ?: result.scanRecord?.deviceName ?: return
            connections.values.firstOrNull { it.expectedName == name }?.connect(result.device)
            if (connections.values.all { it.isBusyOrConnected }) stopScan()
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            connections.values.filter { !it.isBusyOrConnected }.forEach {
                eventsChannel.trySend(BleEvent.State(it.side, null, ConnectionStatus.DISCONNECTED, "BLE scan failed: $errorCode"))
            }
            scheduleRetry()
        }
    }

    suspend fun configureWifi(side: InsoleSide, payload: ByteArray, pin: String? = null): String =
        connections.getValue(side).configureWifi(payload,pin)

    fun start() = ensureScanning()

    @SuppressLint("MissingPermission")
    fun stop() {
        retryJob?.cancel()
        if (scanning && hasPermissions()) runCatching { scanner?.stopScan(scanCallback) }
        scanning = false
        connections.values.forEach(InsoleConnection::close)
    }

    @SuppressLint("MissingPermission")
    private fun ensureScanning() {
        if (connections.values.all { it.isBusyOrConnected }) return
        if (!hasPermissions()) {
            connections.values.filter { !it.isBusyOrConnected }.forEach {
                eventsChannel.trySend(BleEvent.State(it.side, null, ConnectionStatus.DISCONNECTED, "Bluetooth permission required"))
            }
            scheduleRetry()
            return
        }
        if (adapter?.isEnabled != true || scanner == null) {
            connections.values.filter { !it.isBusyOrConnected }.forEach {
                eventsChannel.trySend(BleEvent.State(it.side, null, ConnectionStatus.DISCONNECTED, "Bluetooth is off"))
            }
            scheduleRetry()
            return
        }
        if (scanning) return
        scanning = true
        connections.values.filter { !it.isBusyOrConnected }.forEach {
            eventsChannel.trySend(BleEvent.State(it.side, null, ConnectionStatus.SCANNING))
        }
        scanner?.startScan(scanCallback)
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        if (!scanning || !hasPermissions()) return
        runCatching { scanner?.stopScan(scanCallback) }
        scanning = false
    }

    private fun scheduleRetry() {
        if (retryJob?.isActive == true) return
        retryJob = scope.launch {
            delay(2_000)
            retryJob = null
            ensureScanning()
        }
    }

    private fun hasPermissions(): Boolean = Build.VERSION.SDK_INT < 31 ||
        (ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)
}

private class InsoleConnection(
    private val context: Context,
    val side: InsoleSide,
    val expectedName: String,
    private val scope: CoroutineScope,
    private val events: Channel<BleEvent>,
    private val requestScan: () -> Unit,
) {
    private val serviceUuid = UUID.fromString(BleProtocol.SERVICE_UUID)
    private val dataUuid = UUID.fromString(BleProtocol.DATA_UUID)
    private val controlUuid = UUID.fromString(BleProtocol.CONTROL_UUID)
    private val cccdUuid = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    private var gatt: BluetoothGatt? = null
    private var status = ConnectionStatus.DISCONNECTED
    private var deviceId: String? = null
    private var dataCharacteristic: BluetoothGattCharacteristic? = null
    private var controlCharacteristic: BluetoothGattCharacteristic? = null
    private val descriptors = ArrayDeque<BluetoothGattDescriptor>()
    private val requestIds = AtomicInteger()
    private val pendingSync = ConcurrentHashMap<Int, Long>()
    @Volatile private var clockVersion = 0
    private var syncJob: Job? = null
    private var staleJob: Job? = null
    @Volatile private var lastNotificationNs = 0L
    val isBusyOrConnected get() = status in setOf(ConnectionStatus.CONNECTING, ConnectionStatus.DISCOVERING, ConnectionStatus.CONNECTED)

    @SuppressLint("MissingPermission")
    fun connect(device: android.bluetooth.BluetoothDevice) {
        if (isBusyOrConnected) return
        deviceId = device.address
        update(ConnectionStatus.CONNECTING)
        gatt = device.connectGatt(context, false, callback, android.bluetooth.BluetoothDevice.TRANSPORT_LE)
    }

    @SuppressLint("MissingPermission")
    fun close() {
        syncJob?.cancel()
        staleJob?.cancel()
        syncJob = null
        pendingSync.clear()
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
        status = ConnectionStatus.DISCONNECTED
    }

    private val wifiUuid = UUID.fromString("44b16861-5f8e-4f69-9f94-2a7d9c566f33")
    @Volatile private var pairBusy = false
    @Volatile private var transfer: CompletableDeferred<ByteArray>? = null
    private var negotiatedMtu = 23

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    suspend fun configureWifi(payload: ByteArray, pin: String?): String {
        val link = gatt ?: return "Insole belum terhubung"
        if (status != ConnectionStatus.CONNECTED) return "Insole belum siap"
        val attr = link.getService(serviceUuid)?.getCharacteristic(wifiUuid) ?: return "Perbarui firmware insole"
        if (negotiatedMtu < 448) return "MTU BLE terlalu kecil. Sambungkan ulang."
        if (pairBusy) return "Pengaturan sedang berjalan"
        pairBusy = true
        suspend fun exchange(data: ByteArray): ByteArray {
            val reply = CompletableDeferred<ByteArray>()
            transfer = reply
            val started = if (Build.VERSION.SDK_INT >= 33)
                link.writeCharacteristic(attr,data,BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
            else {
                attr.value = data
                attr.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                link.writeCharacteristic(attr)
            }
            check(started)
            return kotlinx.coroutines.withTimeout(18000) { reply.await() }
        }
        try {
            delay(300)
            val identity = PairIdentity(context,link.device.address)
            val secret = identity.credential(pin != null) ?: return "Pasangkan insole terlebih dahulu"
            val user = "D07-" + side.name.lowercase(java.util.Locale.ROOT)
            val session = com.espressif.provisioning.security.Security2(user,pin ?: secret,1)
            val hello = session.getNextRequestInSession(null)
            val challenge = exchange(byteArrayOf(if(pin != null) 1 else 4) + identity.slot.toByteArray() + hello)
            val proof = session.getNextRequestInSession(challenge)
            session.getNextRequestInSession(exchange(byteArrayOf(2) + proof))
            suspend fun command(data: ByteArray): ByteArray =
                session.decrypt(exchange(byteArrayOf(3) + session.encrypt(data)))
            if (pin != null) {
                check(command(byteArrayOf(80) + secret.toByteArray()).contentEquals(byteArrayOf(1)))
                return "Terpasang"
            }
            val ack = command(byteArrayOf(87) + payload)
            check(ack.size == 5 && ack[0] == 2.toByte())
            val ticket = byteArrayOf(83) + ack.copyOfRange(1,5)
            repeat(24) {
                delay(1000)
                when (command(ticket).single().toInt()) {
                    1 -> return "Terhubung ke Wi-Fi dan tersimpan"
                    0 -> return "Wi-Fi gagal. Konfigurasi lama dipertahankan."
                }
            }
            return "Belum ada konfirmasi dari insole"
        } catch (e: kotlinx.coroutines.CancellationException) {
            if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            return "Waktu koneksi habis"
        } catch (e: Exception) {
            return if (pin != null) "Pairing gagal. Periksa kode dan coba lagi setelah 30 detik." else "Koneksi aman gagal. Periksa pasangan insole."
        } finally {
            transfer = null
            pairBusy = false
        }
    }

    private val callback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(currentGatt: BluetoothGatt, statusCode: Int, newState: Int) {
            if (statusCode == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                gatt = currentGatt
                update(ConnectionStatus.DISCOVERING)
                // Ask for a shorter interval. Android and the peripheral negotiate it.
                currentGatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                if (!currentGatt.requestMtu(517)) currentGatt.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || statusCode != BluetoothGatt.GATT_SUCCESS) {
                syncJob?.cancel()
                staleJob?.cancel()
                pendingSync.clear()
                transfer?.completeExceptionally(IllegalStateException("Disconnected"))
                currentGatt.close()
                if (gatt === currentGatt) gatt = null
                update(ConnectionStatus.DISCONNECTED, "Disconnected ($statusCode)")
                scope.launch { delay(1_500); requestScan() }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onMtuChanged(currentGatt: BluetoothGatt, mtu: Int, statusCode: Int) {
            if (statusCode != BluetoothGatt.GATT_SUCCESS || mtu < 33) {
                update(ConnectionStatus.DISCONNECTED, "BLE MTU $mtu is too small")
                currentGatt.disconnect()
                return
            }
            negotiatedMtu = mtu
            currentGatt.discoverServices()
        }

        override fun onCharacteristicWrite(currentGatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, statusCode: Int) {
            if (currentGatt !== gatt || characteristic.uuid != wifiUuid) return
            if (statusCode != BluetoothGatt.GATT_SUCCESS || !currentGatt.readCharacteristic(characteristic))
                transfer?.completeExceptionally(IllegalStateException("GATT write/read failed"))
        }

        @Deprecated("Android legacy callback")
        override fun onCharacteristicRead(g: BluetoothGatt,c: BluetoothGattCharacteristic,status: Int) {
            onCharacteristicRead(g,c,c.value ?: byteArrayOf(),status)
        }
        override fun onCharacteristicRead(g: BluetoothGatt,c: BluetoothGattCharacteristic,value: ByteArray,status: Int) {
            if (g !== gatt || c.uuid != wifiUuid) return
            if (status == BluetoothGatt.GATT_SUCCESS) transfer?.complete(value.copyOf())
            else transfer?.completeExceptionally(IllegalStateException("GATT read failed"))
        }

        override fun onServicesDiscovered(currentGatt: BluetoothGatt, statusCode: Int) {
            if (statusCode != BluetoothGatt.GATT_SUCCESS || !configureNotifications(currentGatt)) {
                update(ConnectionStatus.DISCONNECTED, "Required BLE service not found")
                runCatching { currentGatt.disconnect() }
            }
        }

        override fun onDescriptorWrite(currentGatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, statusCode: Int) {
            if (statusCode != BluetoothGatt.GATT_SUCCESS) {
                update(ConnectionStatus.DISCONNECTED, "Notification setup failed")
                runCatching { currentGatt.disconnect() }
                return
            }
            writeNextDescriptor(currentGatt)
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(currentGatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            handleNotification(characteristic.uuid, characteristic.value ?: return)
        }

        override fun onCharacteristicChanged(currentGatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            handleNotification(characteristic.uuid, value)
        }
    }

    @SuppressLint("MissingPermission")
    private fun configureNotifications(currentGatt: BluetoothGatt): Boolean {
        val service: BluetoothGattService = currentGatt.getService(serviceUuid) ?: return false
        dataCharacteristic = service.getCharacteristic(dataUuid) ?: return false
        controlCharacteristic = service.getCharacteristic(controlUuid) ?: return false
        descriptors.clear()
        listOf(dataCharacteristic, controlCharacteristic).forEach { characteristic ->
            val value = characteristic ?: return false
            if (!currentGatt.setCharacteristicNotification(value, true)) return false
            descriptors += value.getDescriptor(cccdUuid) ?: return false
        }
        writeNextDescriptor(currentGatt)
        return true
    }

    @SuppressLint("MissingPermission")
    private fun writeNextDescriptor(currentGatt: BluetoothGatt) {
        val descriptor = descriptors.removeFirstOrNull()
        if (descriptor == null) {
            update(ConnectionStatus.CONNECTED)
            lastNotificationNs = SystemClock.elapsedRealtimeNanos()
            startClockSync()
            startStaleWatchdog()
            return
        }
        val started = if (Build.VERSION.SDK_INT >= 33) {
            currentGatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            currentGatt.writeDescriptor(descriptor)
        }
        if (!started) {
            update(ConnectionStatus.DISCONNECTED, "Could not subscribe to BLE notifications")
            currentGatt.disconnect()
        }
    }

    private fun handleNotification(uuid: UUID, value: ByteArray) {
        val now = SystemClock.elapsedRealtimeNanos()
        when (uuid) {
            dataUuid -> BleProtocol.decodeSensorPacket(deviceId ?: expectedName, value, now)
                ?.takeIf { it.side == side }
                ?.let { lastNotificationNs = now; events.trySend(BleEvent.Packet(it)) }
            controlUuid -> BleProtocol.decodeSyncResponse(value)?.let { reply ->
                val sent = pendingSync.remove(reply.id) ?: return
                if (reply.receivedUs != null) clockVersion = BleProtocol.CLOCK_V2
                else if (clockVersion == 0) clockVersion = BleProtocol.VERSION
                else if (clockVersion != BleProtocol.VERSION) return
                lastNotificationNs = now
                events.trySend(BleEvent.ClockAnchor(side, reply, sent, now))
            }
        }
    }

    private fun startClockSync() {
        syncJob?.cancel()
        clockVersion = 0
        syncJob = scope.launch {
            var probes = 0
            while (isActive && status == ConnectionStatus.CONNECTED) {
                if (!pairBusy) {
                    // Probe v2 first. Legacy firmware rejects it, so alternate until a reply.
                    val known = clockVersion
                    val version = if (known != 0) known else if (probes % 2 == 0) BleProtocol.CLOCK_V2 else BleProtocol.VERSION
                    probes++
                    sendSyncRequest(version)
                }
                delay(when {
                    clockVersion == 0 -> 750L
                    clockVersion == BleProtocol.CLOCK_V2 && probes < 8 -> 250L
                    clockVersion == BleProtocol.CLOCK_V2 -> 5_000L
                    else -> 2_000L
                })
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startStaleWatchdog() {
        staleJob?.cancel()
        staleJob = scope.launch {
            while (isActive && status == ConnectionStatus.CONNECTED) {
                delay(1_000)
                if (!pairBusy && SystemClock.elapsedRealtimeNanos() - lastNotificationNs > 6_000_000_000L) {
                    update(ConnectionStatus.STALE, "No BLE notifications")
                    gatt?.disconnect()
                    break
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendSyncRequest(version: Int) {
        val currentGatt = gatt ?: return
        val characteristic = controlCharacteristic ?: return
        val id = requestIds.getAndIncrement() and 0xffff
        val value = BleProtocol.syncRequest(id, version)
        val sent = SystemClock.elapsedRealtimeNanos()
        pendingSync[id] = sent
        val started = if (Build.VERSION.SDK_INT >= 33) {
            currentGatt.writeCharacteristic(characteristic, value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            characteristic.value = value
            characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION")
            currentGatt.writeCharacteristic(characteristic)
        }
        if (!started) pendingSync.remove(id)
        pendingSync.entries.removeIf { sent - it.value > 10_000_000_000L }
    }

    private fun update(newStatus: ConnectionStatus, message: String? = null) {
        status = newStatus
        events.trySend(BleEvent.State(side, deviceId, newStatus, message))
    }
}
