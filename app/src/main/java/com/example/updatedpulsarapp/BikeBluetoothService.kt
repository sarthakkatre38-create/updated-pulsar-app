@file:Suppress("DEPRECATION")

package com.example.updatedpulsarapp

import android.app.*
import android.bluetooth.*
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import java.nio.charset.StandardCharsets
import java.util.*

class BikeBluetoothService : Service() {

    companion object {
        private const val TAG = "BikeBluetoothService"
        private const val CHANNEL_ID = "bike_bt_channel"
        private const val NOTIF_ID = 1

        val GENERAL_CHAR_UUID: UUID = UUID.fromString("0210676e-6972-6565-6e69-676e4543544f")

        const val MAX_MESSAGE_LENGTH = 30

        private const val WRITE_INTERVAL_MS = 1000L
        private const val SCAN_TIMEOUT_MS = 10000L
        private const val REFRESH_EVERY_MS = 45_000L
        private const val RECONNECT_DELAY_MS = 3000L
        private const val MAX_RECONNECT_ATTEMPTS = 30

        const val ACTION_STATUS = "com.example.updatedpulsarapp.STATUS"
        const val EXTRA_STATUS = "status"
    }

    private val binder = LocalBinder()
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private var bluetoothGatt: BluetoothGatt? = null
    private var generalChar: BluetoothGattCharacteristic? = null
    private var isMtuIncreased = false

    @Volatile private var writeInProgress = false
    @Volatile private var writeStartedAt = 0L
    private var heartbeat = 0
    @Volatile private var repeatJob: Job? = null
    private var scanTimeoutJob: Job? = null

    @Volatile private var keepAlive = false
    @Volatile private var reconnecting = false
    @Volatile private var reconnectAttempts = 0
    private var lastDevice: BluetoothDevice? = null
    private var reconnectJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var disconnectJob: Job? = null
    private var scanner: BluetoothLeScanner? = null
    private var isScanning = false

    private var customMessage: String = "HI"
    private var targetDeviceAddress: String? = null

    @Volatile private var callState: Int = 1
    fun setCallState(value: Int) {
        callState = value
    }
    fun getCallState(): Int = callState

    @Volatile private var lastStatus: String = "Not connected"
    fun getLastStatus(): String = lastStatus
    fun isCurrentlyConnected(): Boolean = isMtuIncreased
    fun isReconnecting(): Boolean = reconnecting
    fun isDisplayingText(): Boolean = keepAlive && isMtuIncreased

    fun getBondedDeviceList(): List<String> {
        val adapter = BluetoothAdapter.getDefaultAdapter() ?: return emptyList()
        return try {
            adapter.bondedDevices?.map { device ->
                "${device.name ?: "(no name)"}|${device.address}"
            } ?: emptyList()
        } catch (e: SecurityException) {
            broadcastStatus("Permission denied listing bonded devices: ${e.message}")
            emptyList()
        }
    }

    fun setTargetDevice(address: String) {
        targetDeviceAddress = address
    }

    inner class LocalBinder : android.os.Binder() {
        fun getService(): BikeBluetoothService = this@BikeBluetoothService
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        try {
            startForeground(NOTIF_ID, buildNotification("Bike text service running"))
        } catch (e: Exception) {
            Log.e(TAG, "Could not start foreground service", e)
            broadcastStatus("Could not start background service: ${e.message}")
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopKeepAlive()
        stopScan()
        stopContinuousDisplay()
        closeGatt()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    fun connect() {
        if (isMtuIncreased) {
            broadcastStatus("Already connected.")
            return
        }
        reconnectJob?.cancel()
        reconnecting = false
        reconnectAttempts = 0
        if (!hasBtConnectPermission() || !hasBtScanPermission()) {
            broadcastStatus("Missing Bluetooth permissions.")
            return
        }
        val adapter = BluetoothAdapter.getDefaultAdapter()
        if (adapter == null || !adapter.isEnabled) {
            broadcastStatus("Bluetooth is off.")
            return
        }

        val targetAddr = targetDeviceAddress
        if (targetAddr != null) {
            try {
                val device = adapter.getRemoteDevice(targetAddr)
                broadcastStatus("Connecting to selected device $targetAddr...")
                connectToDevice(device)
                return
            } catch (e: IllegalArgumentException) {
                broadcastStatus("Invalid device address: $targetAddr")
                return
            } catch (e: SecurityException) {
                broadcastStatus("Permission denied connecting to $targetAddr: ${e.message}")
                return
            }
        }

        try {
            val bonded = adapter.bondedDevices
            val bikeDevice = bonded?.firstOrNull { isBikeName(it.name) }
            if (bikeDevice != null) {
                broadcastStatus("Found paired device ${bikeDevice.name}, connecting...")
                connectToDevice(bikeDevice)
                return
            }
        } catch (e: SecurityException) {
            broadcastStatus("Permission denied reading bonded devices: ${e.message}")
            return
        }

        scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            broadcastStatus("BLE scanning not supported on this device.")
            return
        }
        startScan()
    }

    fun sendCustomText(rawText: String) {
        val text = sanitize(rawText)
        if (text.isEmpty()) {
            broadcastStatus("Type some text first.")
            return
        }
        customMessage = text
        if (generalChar == null || !isMtuIncreased) {
            broadcastStatus("Not connected — tap Connect first.")
            return
        }
        keepAlive = true
        acquireWakeLock()
        startContinuousDisplay()
        broadcastStatus("Sending: $text")
    }

    fun stopTextDisplay() {
        if (!keepAlive && repeatJob == null) {
            broadcastStatus("Nothing is currently displaying.")
            return
        }
        stopKeepAlive()
        stopContinuousDisplay()
        scope.launch {
            if (isMtuIncreased) {
                waitForWriteIdle()
                writeStatusFrame(forceCallState = 0)
            }
            broadcastStatus("Connected: text stopped")
        }
    }

    fun disconnect() {
        stopKeepAlive()
        stopScan()
        stopContinuousDisplay()
        disconnectJob?.cancel()
        disconnectJob = scope.launch {
            if (isMtuIncreased) {
                waitForWriteIdle()
                writeStatusFrame(forceCallState = 0)
                delay(400L)
            }
            closeGatt()
            broadcastStatus("Disconnected")
        }
    }

    private fun isBikeName(name: String?): Boolean {
        val n = name?.lowercase(Locale.ROOT) ?: return false
        return n.contains("pulsar") || n.contains("bajaj") ||
            n.contains("ns125") || n.contains("ns160") ||
            n.contains("ns200") || n.contains("ns400")
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (!hasBtConnectPermission()) return
            val device = result.device
            val name = device.name ?: return
            if (isBikeName(name)) {
                stopScan()
                broadcastStatus("Found $name, connecting...")
                connectToDevice(device)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            isScanning = false
            broadcastStatus("Scan failed: $errorCode")
        }
    }

    private fun startScan() {
        if (!hasBtScanPermission() || isScanning) {
            broadcastStatus("startScan skipped, isScanning=$isScanning")
            return
        }
        isScanning = true
        broadcastStatus("Scanning for bike...")
        try {
            scanner?.startScan(scanCallback)
        } catch (e: SecurityException) {
            broadcastStatus("Permission denied while scanning: ${e.message}")
            isScanning = false
            return
        }
        scanTimeoutJob?.cancel()
        scanTimeoutJob = scope.launch {
            delay(SCAN_TIMEOUT_MS)
            if (isScanning) {
                stopScan()
                broadcastStatus("No bike found. Make sure it's on and in range.")
            }
        }
    }

    private fun stopScan() {
        scanTimeoutJob?.cancel()
        if (!isScanning) return
        isScanning = false
        try {
            if (hasBtScanPermission()) scanner?.stopScan(scanCallback)
        } catch (e: SecurityException) {
            Log.w(TAG, "Error stopping scan", e)
        }
    }

    private fun connectToDevice(device: BluetoothDevice) {
        if (!hasBtConnectPermission()) {
            broadcastStatus("Missing BLUETOOTH_CONNECT permission.")
            return
        }
        lastDevice = device
        disconnectJob?.cancel()
        stopContinuousDisplay()
        closeGatt()
        try {
            bluetoothGatt = device.connectGatt(
                this, false, gattCallback, BluetoothDevice.TRANSPORT_LE
            )
        } catch (e: SecurityException) {
            broadcastStatus("Permission denied while connecting: ${e.message}")
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (bluetoothGatt != null && gatt !== bluetoothGatt) return
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                broadcastStatus("Connected, discovering services...")
                try {
                    if (hasBtConnectPermission()) gatt.discoverServices()
                } catch (e: SecurityException) {
                    broadcastStatus("Permission denied: ${e.message}")
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                isMtuIncreased = false
                writeInProgress = false
                generalChar = null
                stopContinuousDisplay()
                try {
                    gatt.close()
                } catch (e: Exception) {
                    Log.w(TAG, "Error closing gatt after disconnect", e)
                }
                if (bluetoothGatt === gatt) bluetoothGatt = null
                if (keepAlive && lastDevice != null) {
                    broadcastStatus("Connection lost (error $status). Reconnecting...")
                    scheduleReconnect()
                } else {
                    broadcastStatus(
                        if (status == BluetoothGatt.GATT_SUCCESS) "Disconnected"
                        else "Disconnected (error $status)"
                    )
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                broadcastStatus("Service discovery failed: $status")
                return
            }
            for (service in gatt.services) {
                for (characteristic in service.characteristics) {
                    if (characteristic.uuid == GENERAL_CHAR_UUID) {
                        generalChar = characteristic
                    }
                }
            }
            if (generalChar == null) {
                broadcastStatus("Connected, but this device doesn't use the expected Bluetooth ID.")
                return
            }
            try {
                if (hasBtConnectPermission()) gatt.requestMtu(256)
            } catch (e: SecurityException) {
                broadcastStatus("Permission denied: ${e.message}")
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            isMtuIncreased = true
            reconnectAttempts = 0
            reconnecting = false
            broadcastStatus("Connected: $mtu")
            if (keepAlive) {
                scope.launch { startContinuousDisplay() }
                broadcastStatus("Sending: $customMessage (reconnected)")
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            writeInProgress = false
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.e(TAG, "Write failed, status=$status")
                broadcastStatus("Write failed, status=$status")
            }
        }
    }

    private fun closeGatt() {
        try {
            if (hasBtConnectPermission()) {
                bluetoothGatt?.disconnect()
                bluetoothGatt?.close()
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "Error closing gatt", e)
        } finally {
            bluetoothGatt = null
            generalChar = null
            isMtuIncreased = false
        }
    }

    private fun startContinuousDisplay() {
        repeatJob?.cancel()
        repeatJob = scope.launch {
            var lastRefreshAt = SystemClock.elapsedRealtime()
            var refreshCount = 0

            while (isActive) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastRefreshAt >= REFRESH_EVERY_MS) {
                    refreshCount++
                    waitForWriteIdle()
                    writeStatusFrame(forceCallState = 0)
                    delay(600L)
                    waitForWriteIdle()
                    writeStatusFrame(forceCallState = 0)
                    delay(600L)
                    waitForWriteIdle()
                    writeStatusFrame(forceCallState = 1)
                    lastRefreshAt = SystemClock.elapsedRealtime()
                    broadcastStatus("Sending: $customMessage (refreshed $refreshCount)")
                } else {
                    writeStatusFrame()
                }
                delay(WRITE_INTERVAL_MS)
            }
        }
    }

    private fun scheduleReconnect() {
        reconnecting = true
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            reconnectAttempts++
            if (reconnectAttempts > MAX_RECONNECT_ATTEMPTS) {
                stopKeepAlive()
                broadcastStatus("Could not reconnect to the bike. Tap Connect to try again.")
                return@launch
            }
            delay(RECONNECT_DELAY_MS)
            val device = lastDevice
            if (keepAlive && device != null) {
                broadcastStatus("Reconnecting (attempt $reconnectAttempts)...")
                connectToDevice(device)
            }
        }
    }

    private fun stopKeepAlive() {
        keepAlive = false
        reconnecting = false
        reconnectJob?.cancel()
        releaseWakeLock()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PulsarText:sending").apply {
                setReferenceCounted(false)
                acquire(8 * 60 * 60 * 1000L)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not acquire wake lock", e)
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Could not release wake lock", e)
        }
        wakeLock = null
    }

    private fun stopContinuousDisplay() {
        repeatJob?.cancel()
        repeatJob = null
    }

    private fun writeStatusFrame(forceCallState: Int? = null) {
        val gatt = bluetoothGatt ?: return
        val characteristic = generalChar ?: return
        if (!isMtuIncreased) return
        if (!hasBtConnectPermission()) return

        if (writeInProgress) {
            if (System.currentTimeMillis() - writeStartedAt < 3000L) return
            Log.w(TAG, "Previous write never acknowledged, continuing")
        }

        characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        characteristic.value = buildPhoneStatusFrame(customMessage, forceCallState)
        try {
            writeInProgress = true
            writeStartedAt = System.currentTimeMillis()
            val started = gatt.writeCharacteristic(characteristic)
            if (!started) writeInProgress = false
        } catch (e: SecurityException) {
            writeInProgress = false
            Log.w(TAG, "Permission denied during write", e)
        }
    }

    private suspend fun waitForWriteIdle() {
        var waited = 0L
        while (writeInProgress && waited < 1500L) {
            delay(50L)
            waited += 50L
        }
    }

    private fun buildPhoneStatusFrame(message: String, forceCallState: Int? = null): ByteArray {
        heartbeat++
        val frame = ByteArray(55)

        val currentVolume = 5
        val isHeadsetConnected = false
        frame[0] = (((if (isHeadsetConnected) 1 else 0) shl 4) or currentVolume or 0xC0).toByte()

        val callStateIncoming = forceCallState ?: callState
        val batteryPercentage = 4
        frame[1] = (callStateIncoming or (batteryPercentage shl 3)).toByte()

        frame[2] = 4
        frame[3] = 0
        frame[4] = 1

        val safeMessage = truncate(message)
        val nameBytes = safeMessage.toByteArray(StandardCharsets.UTF_8)
        val len = minOf(nameBytes.size, MAX_MESSAGE_LENGTH)
        frame[20] = len.toByte()
        System.arraycopy(nameBytes, 0, frame, 21, len)

        frame[53] = heartbeat.toByte()
        return frame
    }

    private fun sanitize(raw: String): String =
        truncate(raw.uppercase(Locale.ROOT).filter { it.code in 32..126 }.trim())

    private fun truncate(msg: String): String =
        if (msg.length > MAX_MESSAGE_LENGTH) msg.substring(0, MAX_MESSAGE_LENGTH) else msg

    private fun hasBtConnectPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ActivityCompat.checkSelfPermission(
            this, android.Manifest.permission.BLUETOOTH_CONNECT
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasBtScanPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ActivityCompat.checkSelfPermission(
            this, android.Manifest.permission.BLUETOOTH_SCAN
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun broadcastStatus(msg: String) {
        Log.d(TAG, msg)
        lastStatus = msg
        val intent = Intent(ACTION_STATUS)
            .putExtra(EXTRA_STATUS, msg)
            .setPackage(packageName)
        sendBroadcast(intent)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Bike Bluetooth", NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Pulsar Cluster")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        stopKeepAlive()
        stopScan()
        stopContinuousDisplay()
        closeGatt()
        scope.cancel()
        super.onDestroy()
    }
}