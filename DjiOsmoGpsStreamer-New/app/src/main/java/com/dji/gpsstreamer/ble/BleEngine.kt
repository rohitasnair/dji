package com.dji.gpsstreamer.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.dji.gpsstreamer.protocol.CameraMode
import com.dji.gpsstreamer.protocol.CameraStatus
import com.dji.gpsstreamer.protocol.DjiRSdkProtocol
import com.dji.gpsstreamer.protocol.VersionInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.random.Random

/**
 * BLE Engine managing the scanning, connection, DJI R SDK handshake,
 * telemetry streaming, and all camera command channels.
 */
@SuppressLint("MissingPermission")
class BleEngine(private val context: Context) {

    companion object {
        private const val TAG = "BleEngine"

        val SERVICE_UUID: UUID = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
        val NOTIFY_CHAR_UUID: UUID = UUID.fromString("0000fff4-0000-1000-8000-00805f9b34fb")
        val WRITE_CHAR_UUID: UUID = UUID.fromString("0000fff5-0000-1000-8000-00805f9b34fb")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        private const val MY_DEVICE_ID = 0x00010002
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Connection State
    // ─────────────────────────────────────────────────────────────────────────

    enum class ConnectionState {
        DISCONNECTED, SCANNING, CONNECTING, CONNECTED,
        SERVICES_DISCOVERED, HANDSHAKING, PROTOCOL_CONNECTED,
        RECONNECTING, FAILED
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Public State Flows
    // ─────────────────────────────────────────────────────────────────────────

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState

    private val _discoveredDevices = MutableStateFlow<List<BluetoothDevice>>(emptyList())
    val discoveredDevices: StateFlow<List<BluetoothDevice>> = _discoveredDevices

    private val _cameraModel = MutableStateFlow("Unknown")
    val cameraModel: StateFlow<String> = _cameraModel

    private val _packetCount = MutableStateFlow(0)
    val packetCount: StateFlow<Int> = _packetCount

    private val _seqId = MutableStateFlow(0)
    val seqId: StateFlow<Int> = _seqId

    private val _rssi = MutableStateFlow(-127)
    val rssi: StateFlow<Int> = _rssi

    /** Live camera status from 0x1D/0x02 push frames. */
    private val _cameraStatus = MutableStateFlow<CameraStatus?>(null)
    val cameraStatus: StateFlow<CameraStatus?> = _cameraStatus

    /** Firmware/SDK version from 0x00/0x00 query response. */
    private val _versionInfo = MutableStateFlow<VersionInfo?>(null)
    val versionInfo: StateFlow<VersionInfo?> = _versionInfo

    /** Convenience flag derived from cameraStatus.isRecording. */
    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording

    // ─────────────────────────────────────────────────────────────────────────
    //  Internal state
    // ─────────────────────────────────────────────────────────────────────────

    private val bluetoothAdapter: BluetoothAdapter? by lazy {
        val mgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager
        mgr.adapter
    }

    private var bluetoothGatt: BluetoothGatt? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null
    private var isScanning = false
    private var isPairingMode = false

    private val handler = Handler(Looper.getMainLooper())
    private var seqNumber: UShort = 1u
    private var activeDevice: BluetoothDevice? = null

    private var reconnectAttempts = 0
    private val MAX_RECONNECT_ATTEMPTS = 3
    private var isDisconnectingActively = false

    private var sentVerifyData: Short = 0
    private val deviceMap = mutableMapOf<String, BluetoothDevice>()

    // ─────────────────────────────────────────────────────────────────────────
    //  Sequence counter
    // ─────────────────────────────────────────────────────────────────────────

    private fun nextSeq(): UShort {
        val s = seqNumber
        seqNumber = (seqNumber + 1u).toUShort()
        _seqId.value = s.toInt()
        return s
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Scan
    // ─────────────────────────────────────────────────────────────────────────

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device
            val name = device.name ?: return
            if (name.contains("Osmo", ignoreCase = true) || name.contains("DJI", ignoreCase = true)) {
                if (!deviceMap.containsKey(device.address)) {
                    deviceMap[device.address] = device
                    _discoveredDevices.value = deviceMap.values.toList()
                    Log.i(TAG, "Found camera: $name (${device.address}) RSSI: ${result.rssi}")
                }
            }
        }
        override fun onScanFailed(errorCode: Int) {
            Log.e(TAG, "Scan failed: $errorCode")
            _connectionState.value = ConnectionState.FAILED
        }
    }

    fun startScan() {
        val adapter = bluetoothAdapter ?: return
        if (isScanning) return
        deviceMap.clear()
        _discoveredDevices.value = emptyList()
        isScanning = true
        _connectionState.value = ConnectionState.SCANNING

        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        Log.i(TAG, "Starting BLE scan…")
        adapter.bluetoothLeScanner?.startScan(listOf(ScanFilter.Builder().build()), settings, scanCallback)

        handler.postDelayed({
            if (isScanning && _connectionState.value == ConnectionState.SCANNING) stopScan()
        }, 10_000)
    }

    fun stopScan() {
        if (!isScanning) return
        isScanning = false
        bluetoothAdapter?.bluetoothLeScanner?.stopScan(scanCallback)
        if (_connectionState.value == ConnectionState.SCANNING)
            _connectionState.value = ConnectionState.DISCONNECTED
    }

    fun setPairingMode(enabled: Boolean) { isPairingMode = enabled }

    // ─────────────────────────────────────────────────────────────────────────
    //  Connect / Disconnect
    // ─────────────────────────────────────────────────────────────────────────

    fun connect(device: BluetoothDevice) {
        val st = _connectionState.value
        if (st == ConnectionState.CONNECTING || st == ConnectionState.CONNECTED ||
            st == ConnectionState.SERVICES_DISCOVERED || st == ConnectionState.HANDSHAKING ||
            st == ConnectionState.PROTOCOL_CONNECTED) {
            Log.w(TAG, "connect: Already in progress ($st)"); return
        }
        stopScan()
        isDisconnectingActively = false
        activeDevice = device
        _connectionState.value = ConnectionState.CONNECTING
        Log.i(TAG, "Connecting → ${device.name} (${device.address})")
        bluetoothGatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    fun disconnect() {
        isDisconnectingActively = true
        reconnectAttempts = 0
        Log.i(TAG, "Actively disconnecting…")
        bluetoothGatt?.disconnect()
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Raw write helper
    // ─────────────────────────────────────────────────────────────────────────

    fun writeRawPacket(bytes: ByteArray, writeType: Int = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) {
        val gatt = bluetoothGatt ?: run { Log.e(TAG, "writeRawPacket: gatt null"); return }
        val char = writeCharacteristic ?: run { Log.e(TAG, "writeRawPacket: char null"); return }
        char.value = bytes
        char.writeType = writeType
        val ok = gatt.writeCharacteristic(char)
        Log.d(TAG, "write ${bytes.size} bytes, ok=$ok | TX: ${bytes.take(6).joinToString(" ") { "%02X".format(it) }}…")
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Public command API
    // ─────────────────────────────────────────────────────────────────────────

    /** Streams GPS location data to the camera (CmdSet=0x00, CmdID=0x17). */
    fun streamLocation(location: android.location.Location) {
        if (_connectionState.value != ConnectionState.PROTOCOL_CONNECTED) return
        val seq = nextSeq()
        val frame = DjiRSdkProtocol.serializeGpsToDjiFrame(location, seq)
        writeRawPacket(frame, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
        _packetCount.value++
        Log.i(TAG, "GPS → Lat:${location.latitude}, Lon:${location.longitude}, Seq:$seq")
    }

    /** Start recording (CmdSet=0x1D, CmdID=0x03, ctrl=0x00). */
    fun startRecording() {
        if (!requireProtocolConnected("startRecording")) return
        val frame = DjiRSdkProtocol.serializeRecordControlFrame(MY_DEVICE_ID, 0.toByte(), nextSeq())
        Log.i(TAG, "CMD: START Recording")
        writeRawPacket(frame)
    }

    /** Stop recording (CmdSet=0x1D, CmdID=0x03, ctrl=0x01). */
    fun stopRecording() {
        if (!requireProtocolConnected("stopRecording")) return
        val frame = DjiRSdkProtocol.serializeRecordControlFrame(MY_DEVICE_ID, 1.toByte(), nextSeq())
        Log.i(TAG, "CMD: STOP Recording")
        writeRawPacket(frame)
    }

    /** Switch camera to a new mode (CmdSet=0x1D, CmdID=0x04). */
    fun switchCameraMode(mode: CameraMode) {
        if (!requireProtocolConnected("switchCameraMode")) return
        val frame = DjiRSdkProtocol.serializeCameraModeFrame(MY_DEVICE_ID, mode, nextSeq())
        Log.i(TAG, "CMD: Mode Switch → ${mode.label}")
        writeRawPacket(frame)
    }

    /** Report QS key press (short press, cycles to next mode). */
    fun reportKeyQs() {
        if (!requireProtocolConnected("reportKeyQs")) return
        val frame = DjiRSdkProtocol.serializeKeyReportFrame(DjiRSdkProtocol.KEY_QS, nextSeq())
        Log.i(TAG, "CMD: Key QS press")
        writeRawPacket(frame)
    }

    /** Report Snapshot key press (quick-capture). */
    fun reportKeySnapshot() {
        if (!requireProtocolConnected("reportKeySnapshot")) return
        val frame = DjiRSdkProtocol.serializeKeyReportFrame(DjiRSdkProtocol.KEY_SNAPSHOT, nextSeq())
        Log.i(TAG, "CMD: Key Snapshot press")
        writeRawPacket(frame)
    }

    /** Query camera firmware/SDK version (CmdSet=0x00, CmdID=0x00). */
    fun queryVersion() {
        if (!requireProtocolConnected("queryVersion")) return
        val frame = DjiRSdkProtocol.serializeVersionQueryFrame(nextSeq())
        Log.i(TAG, "CMD: Version Query")
        writeRawPacket(frame)
    }

    /** Put camera to sleep or wake it (CmdSet=0x00, CmdID=0x1A). */
    fun setPowerMode(sleep: Boolean) {
        if (!requireProtocolConnected("setPowerMode")) return
        val frame = DjiRSdkProtocol.serializePowerModeFrame(sleep, nextSeq())
        Log.i(TAG, "CMD: Power Mode → ${if (sleep) "SLEEP" else "WAKE"}")
        writeRawPacket(frame)
    }

    /**
     * Subscribe to camera status pushes (CmdSet=0x1D, CmdID=0x05).
     * Called automatically after protocol handshake completes.
     * pushMode=3 (on-change + periodic), pushFreq=20 → 2 Hz.
     */
    fun subscribeStatus() {
        if (_connectionState.value != ConnectionState.PROTOCOL_CONNECTED) return
        val frame = DjiRSdkProtocol.serializeStatusSubscriptionFrame(nextSeq())
        Log.i(TAG, "CMD: Subscribe Camera Status (2 Hz)")
        writeRawPacket(frame)
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  GATT Callback
    // ─────────────────────────────────────────────────────────────────────────

    private val gattCallback = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.e(TAG, "Connection error status=$status, handling disconnect")
                handleDisconnection(); return
            }
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    Log.i(TAG, "GATT connected. Requesting MTU 500…")
                    _connectionState.value = ConnectionState.CONNECTED
                    gatt.requestMtu(500)
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    Log.i(TAG, "GATT disconnected")
                    handleDisconnection()
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            Log.i(TAG, "MTU=$mtu status=$status → discovering services…")
            gatt.discoverServices()
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.e(TAG, "Service discovery failed: $status")
                _connectionState.value = ConnectionState.FAILED; return
            }
            val service = gatt.getService(SERVICE_UUID)
            if (service == null) {
                Log.e(TAG, "DJI Service 0xFFF0 not found!")
                _connectionState.value = ConnectionState.FAILED; gatt.disconnect(); return
            }
            val notifyChar = service.getCharacteristic(NOTIFY_CHAR_UUID)
            writeCharacteristic = service.getCharacteristic(WRITE_CHAR_UUID)
            if (notifyChar == null || writeCharacteristic == null) {
                Log.e(TAG, "Required characteristics not found!")
                _connectionState.value = ConnectionState.FAILED; gatt.disconnect(); return
            }
            _connectionState.value = ConnectionState.SERVICES_DISCOVERED
            Log.i(TAG, "Services discovered. Enabling notifications on 0xFFF4…")
            gatt.setCharacteristicNotification(notifyChar, true)
            val descriptor = notifyChar.getDescriptor(CCCD_UUID)
            if (descriptor != null) {
                descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                gatt.writeDescriptor(descriptor)
            } else {
                Log.e(TAG, "CCCD descriptor not found!")
                _connectionState.value = ConnectionState.FAILED
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS && descriptor.characteristic.uuid == NOTIFY_CHAR_UUID) {
                Log.i(TAG, "Notification enabled. Starting handshake…")
                initiateHandshake()
            } else {
                Log.e(TAG, "Descriptor write failed: $status")
                _connectionState.value = ConnectionState.FAILED
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            handleNotificationData(characteristic.value ?: return)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleNotificationData(value)
        }

        override fun onReadRemoteRssi(gatt: BluetoothGatt, rssiValue: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) _rssi.value = rssiValue
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  RSSI polling
    // ─────────────────────────────────────────────────────────────────────────

    private val rssiRunnable = object : Runnable {
        override fun run() {
            if (_connectionState.value == ConnectionState.PROTOCOL_CONNECTED) {
                bluetoothGatt?.readRemoteRssi()
                handler.postDelayed(this, 3000)
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Handshake — Step 1
    // ─────────────────────────────────────────────────────────────────────────

    private fun initiateHandshake() {
        _connectionState.value = ConnectionState.HANDSHAKING
        reconnectAttempts = 0
        sentVerifyData = Random.nextInt(0, 65535).toShort()
        val dummyMac = byteArrayOf(0x12, 0x33, 0x44, 0x55, 0x66, 0x77)
        val verifyMode: Byte = if (isPairingMode) 1 else 0
        val payload = DjiRSdkProtocol.serializeConnectionRequest(
            deviceId = MY_DEVICE_ID,
            macAddress = dummyMac,
            verifyMode = verifyMode,
            verifyData = sentVerifyData
        )
        val seq = nextSeq()
        Log.i(TAG, "Handshake Step 1: verifyMode=$verifyMode verifyData=$sentVerifyData seq=$seq")
        val frame = DjiRSdkProtocol.createFrame(
            DjiRSdkProtocol.CMD_SET_COMMON, DjiRSdkProtocol.CMD_ID_CONNECTION,
            DjiRSdkProtocol.CMD_OPTIONAL_RESPONSE, payload, seq
        )
        writeRawPacket(frame)
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Inbound frame dispatcher
    // ─────────────────────────────────────────────────────────────────────────

    private fun handleNotificationData(data: ByteArray) {
        val hex = data.take(16).joinToString(" ") { "%02X".format(it) }
        Log.d(TAG, "RX (${data.size}B): $hex…")

        // ── Basic validation ──────────────────────────────────────────────────
        if (data.size < 16) { Log.w(TAG, "RX: too short (${data.size}B)"); return }
        if (data[0] != 0xAA.toByte()) { Log.w(TAG, "RX: bad SOF"); return }

        val verLen = (data[2].toInt() and 0xFF shl 8) or (data[1].toInt() and 0xFF)
        val expectedLen = verLen and 0x03FF
        if (expectedLen > data.size) { Log.w(TAG, "RX: length field > packet size"); return }

        val crc16Calc = DjiRSdkProtocol.calculateCrc16(data, 10)
        val crc16Recv = (data[11].toInt() and 0xFF shl 8) or (data[10].toInt() and 0xFF)
        if (crc16Calc != crc16Recv) {
            Log.e(TAG, "CRC-16 mismatch: calc=${crc16Calc.toString(16)}, recv=${crc16Recv.toString(16)}"); return
        }

        val crc32Calc = DjiRSdkProtocol.calculateCrc32(data, expectedLen - 4)
        val crc32Recv = (data[expectedLen - 1].toLong() and 0xFFL shl 24) or
                        (data[expectedLen - 2].toLong() and 0xFFL shl 16) or
                        (data[expectedLen - 3].toLong() and 0xFFL shl 8)  or
                        (data[expectedLen - 4].toLong() and 0xFFL)
        if (crc32Calc != crc32Recv) {
            Log.e(TAG, "CRC-32 mismatch: calc=${crc32Calc.toString(16)}, recv=${crc32Recv.toString(16)}"); return
        }

        val cmdType = data[3]
        val cmdSet  = data[12]
        val cmdId   = data[13]
        val isResponse = (cmdType.toInt() and 0x20) != 0
        val payloadOffset = 14  // bytes after CmdSet + CmdID

        Log.d(TAG, "Frame: cmdSet=0x%02X cmdId=0x%02X cmdType=0x%02X isResp=$isResponse".format(
            cmdSet.toInt() and 0xFF, cmdId.toInt() and 0xFF, cmdType.toInt() and 0xFF))

        // ── Dispatch ──────────────────────────────────────────────────────────
        when {
            // ── Connection Handshake (0x00/0x19) ─────────────────────────────
            cmdSet == DjiRSdkProtocol.CMD_SET_COMMON && cmdId == DjiRSdkProtocol.CMD_ID_CONNECTION -> {
                handleConnectionFrame(data, isResponse, expectedLen)
            }

            // ── Camera Status Push (0x1D/0x02) ───────────────────────────────
            cmdSet == DjiRSdkProtocol.CMD_SET_CAMERA && cmdId == DjiRSdkProtocol.CMD_ID_STATUS_PUSH -> {
                val status = DjiRSdkProtocol.parseStatusPush(data, payloadOffset)
                if (status != null) {
                    _cameraStatus.value = status
                    _isRecording.value = status.isRecording
                    Log.i(TAG, "Camera Status: mode=${status.modeName} status=${status.statusLabel} " +
                          "bat=${status.batPercent}% sd=${status.remainCapacityMb}MB " +
                          "recTime=${status.recordTimeSec}s")
                }
            }

            // ── Version Query Response (0x00/0x00) ───────────────────────────
            cmdSet == DjiRSdkProtocol.CMD_SET_COMMON && cmdId == DjiRSdkProtocol.CMD_ID_VERSION && isResponse -> {
                val info = DjiRSdkProtocol.parseVersionResponse(data, payloadOffset)
                if (info != null) {
                    _versionInfo.value = info
                    Log.i(TAG, "Version: productId='${info.productId}' sdk='${info.sdkVersion}'")
                }
            }

            // ── Record Control ACK (0x1D/0x03) ───────────────────────────────
            cmdSet == DjiRSdkProtocol.CMD_SET_CAMERA && cmdId == DjiRSdkProtocol.CMD_ID_RECORD && isResponse -> {
                val ret = DjiRSdkProtocol.parseRetCode(data, payloadOffset)
                Log.i(TAG, "Record ACK: retCode=${ret?.toInt() ?: "?"}")
            }

            // ── Mode Switch ACK (0x1D/0x04) ──────────────────────────────────
            cmdSet == DjiRSdkProtocol.CMD_SET_CAMERA && cmdId == DjiRSdkProtocol.CMD_ID_MODE_SWITCH && isResponse -> {
                val ret = DjiRSdkProtocol.parseRetCode(data, payloadOffset)
                Log.i(TAG, "Mode Switch ACK: retCode=${ret?.toInt() ?: "?"}")
            }

            // ── Status Subscription ACK (0x1D/0x05) ──────────────────────────
            cmdSet == DjiRSdkProtocol.CMD_SET_CAMERA && cmdId == DjiRSdkProtocol.CMD_ID_STATUS_SUB && isResponse -> {
                Log.i(TAG, "Status subscription confirmed")
            }

            // ── Key Report ACK (0x00/0x11) ───────────────────────────────────
            cmdSet == DjiRSdkProtocol.CMD_SET_COMMON && cmdId == DjiRSdkProtocol.CMD_ID_KEY_REPORT && isResponse -> {
                val ret = DjiRSdkProtocol.parseRetCode(data, payloadOffset)
                Log.i(TAG, "Key Report ACK: retCode=${ret?.toInt() ?: "?"}")
            }

            // ── Power Mode ACK (0x00/0x1A) ───────────────────────────────────
            cmdSet == DjiRSdkProtocol.CMD_ID_POWER && isResponse -> {
                val ret = DjiRSdkProtocol.parseRetCode(data, payloadOffset)
                Log.i(TAG, "Power Mode ACK: retCode=${ret?.toInt() ?: "?"}")
            }

            else -> {
                Log.d(TAG, "Unhandled frame: cmdSet=0x%02X cmdId=0x%02X isResp=$isResponse".format(
                    cmdSet.toInt() and 0xFF, cmdId.toInt() and 0xFF))
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Handshake frame handler (steps 2 + 3 + 4)
    // ─────────────────────────────────────────────────────────────────────────

    private fun handleConnectionFrame(data: ByteArray, isResponse: Boolean, expectedLen: Int) {
        if (isResponse) {
            // Step 2: Camera's ACK to our Step-1 request
            if (data.size < 19) return
            val retCode = data[18]
            val deviceIdLe = ByteBuffer.wrap(data, 14, 4).order(ByteOrder.LITTLE_ENDIAN).int
            Log.i(TAG, "Handshake Step 2: ACK deviceId=0x${deviceIdLe.toString(16)} retCode=$retCode")
            mapDeviceIdToModel(deviceIdLe)
            if (retCode != 0.toByte()) {
                Log.e(TAG, "Step 2 rejected: retCode=$retCode")
                _connectionState.value = ConnectionState.FAILED
                bluetoothGatt?.disconnect()
            } else {
                Log.i(TAG, "Step 2 OK. Waiting for camera's Step-3 command…")
            }
        } else {
            // Step 3: Camera sends its own connection request
            if (data.size < 43) return
            val verifyMode = data[40]
            val verifyData = (data[42].toInt() and 0xFF shl 8 or (data[41].toInt() and 0xFF)).toShort()
            val cameraSeq = (data[9].toInt() and 0xFF shl 8 or (data[8].toInt() and 0xFF)).toUShort()
            Log.i(TAG, "Handshake Step 3: verifyMode=$verifyMode verifyData=$verifyData seq=$cameraSeq")

            if (verifyMode == 2.toByte()) {
                if (verifyData == 0.toShort()) {
                    Log.i(TAG, "Step 3 approved. Sending Step 4 response…")
                    val responsePayload = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(MY_DEVICE_ID)
                        .put(0.toByte())   // retCode = OK
                        .put(0.toByte())   // camera index
                        .put(ByteArray(3))
                        .array()
                    val responseFrame = DjiRSdkProtocol.createFrame(
                        DjiRSdkProtocol.CMD_SET_COMMON, DjiRSdkProtocol.CMD_ID_CONNECTION,
                        0x20.toByte(), responsePayload, cameraSeq
                    )
                    writeRawPacket(responseFrame)
                    Log.i(TAG, "✅ Protocol Handshake complete!")
                    _connectionState.value = ConnectionState.PROTOCOL_CONNECTED
                    handler.post(rssiRunnable)
                    // Auto-subscribe to camera status and query version
                    handler.postDelayed({ subscribeStatus() }, 300)
                    handler.postDelayed({ queryVersion() }, 600)
                } else {
                    Log.e(TAG, "Step 3 rejected by camera: verifyData=$verifyData")
                    _connectionState.value = ConnectionState.FAILED
                    bluetoothGatt?.disconnect()
                }
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Helpers
    // ─────────────────────────────────────────────────────────────────────────

    private fun mapDeviceIdToModel(deviceId: Int) {
        _cameraModel.value = when (deviceId) {
            0xFF33 -> "Osmo Action 4"
            0xFF44 -> "Osmo Action 5 Pro"
            0xFF55 -> "Osmo Action 6"
            0xFF66 -> "Osmo 360"
            else   -> "DJI Camera (0x${deviceId.toString(16).uppercase()})"
        }
        Log.i(TAG, "Camera model identified: ${_cameraModel.value}")
    }

    private fun requireProtocolConnected(caller: String): Boolean {
        if (_connectionState.value != ConnectionState.PROTOCOL_CONNECTED) {
            Log.w(TAG, "$caller: not PROTOCOL_CONNECTED (${_connectionState.value})")
            return false
        }
        return true
    }

    private fun handleDisconnection() {
        bluetoothGatt?.close()
        bluetoothGatt = null
        writeCharacteristic = null
        handler.removeCallbacks(rssiRunnable)
        _cameraStatus.value = null
        _isRecording.value = false

        if (isDisconnectingActively) {
            _connectionState.value = ConnectionState.DISCONNECTED
            _discoveredDevices.value = emptyList()
            activeDevice = null
            Log.i(TAG, "Intentional disconnect. Done.")
        } else {
            if (reconnectAttempts < MAX_RECONNECT_ATTEMPTS && activeDevice != null) {
                reconnectAttempts++
                _connectionState.value = ConnectionState.RECONNECTING
                Log.w(TAG, "Reconnecting ${reconnectAttempts}/$MAX_RECONNECT_ATTEMPTS in 3s…")
                handler.postDelayed({
                    activeDevice?.let { if (_connectionState.value == ConnectionState.RECONNECTING) connect(it) }
                }, 3000)
            } else {
                Log.e(TAG, "Max reconnects reached or no active device.")
                _connectionState.value = ConnectionState.DISCONNECTED
                activeDevice = null
            }
        }
    }
}
