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
import com.dji.gpsstreamer.protocol.DjiRSdkProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.random.Random

/**
 * BLE Engine managing the scanning, connection, handshake, and telemetry streaming.
 */
@SuppressLint("MissingPermission")
class BleEngine(private val context: Context) {

    companion object {
        private const val TAG = "BleEngine"

        // DJI Bluetooth Service & Characteristic UUIDs
        val SERVICE_UUID: UUID = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
        val NOTIFY_CHAR_UUID: UUID = UUID.fromString("0000fff4-0000-1000-8000-00805f9b34fb")
        val WRITE_CHAR_UUID: UUID = UUID.fromString("0000fff5-0000-1000-8000-00805f9b34fb")

        // Standard Client Characteristic Configuration Descriptor (CCCD)
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        // Handshake Parameters
        private const val MY_DEVICE_ID = 0x00010002 // Arbitrary local device ID
    }

    enum class ConnectionState {
        DISCONNECTED,
        SCANNING,
        CONNECTING,
        CONNECTED,
        SERVICES_DISCOVERED,
        HANDSHAKING,
        PROTOCOL_CONNECTED,
        RECONNECTING,
        FAILED
    }

    // State flows for UI binding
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

    private val bluetoothAdapter: BluetoothAdapter? by lazy {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager
        manager.adapter
    }

    private var bluetoothGatt: BluetoothGatt? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null
    private var isScanning = false
    private var isPairingMode = false

    private val handler = Handler(Looper.getMainLooper())
    private var seqNumber: UShort = 1u
    private var activeDevice: BluetoothDevice? = null

    // Reconnection parameters
    private var reconnectAttempts = 0
    private val MAX_RECONNECT_ATTEMPTS = 3
    private var isDisconnectingActively = false

    // Handshake verification data
    private var sentVerifyData: Short = 0

    // List of scanned devices names to prevent duplicates in list
    private val deviceMap = mutableMapOf<String, BluetoothDevice>()

    // Scan callback
    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device
            val name = device.name
            if (name != null && name.contains("Osmo", ignoreCase = true)) {
                if (!deviceMap.containsKey(device.address)) {
                    deviceMap[device.address] = device
                    _discoveredDevices.value = deviceMap.values.toList()
                    Log.i(TAG, "Scanned Osmo camera: $name (${device.address}) RSSI: ${result.rssi}")
                }
            }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.e(TAG, "Scan failed with error code: $errorCode")
            _connectionState.value = ConnectionState.FAILED
        }
    }

    /**
     * Start scanning for Osmo cameras
     */
    fun startScan() {
        val adapter = bluetoothAdapter ?: return
        if (isScanning) return

        deviceMap.clear()
        _discoveredDevices.value = emptyList()
        isScanning = true
        _connectionState.value = ConnectionState.SCANNING

        val scanner = adapter.bluetoothLeScanner
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        // Name filter is done in onScanResult to support broad matching
        val filters = listOf(ScanFilter.Builder().build())

        Log.i(TAG, "Starting BLE Scan...")
        scanner?.startScan(filters, settings, scanCallback)

        // Stop scanning after 10 seconds automatically if no connection initiated
        handler.postDelayed({
            if (isScanning && _connectionState.value == ConnectionState.SCANNING) {
                stopScan()
            }
        }, 10000)
    }

    /**
     * Stop scanning
     */
    fun stopScan() {
        if (!isScanning) return
        isScanning = false
        val scanner = bluetoothAdapter?.bluetoothLeScanner
        Log.i(TAG, "Stopping BLE Scan...")
        scanner?.stopScan(scanCallback)
        if (_connectionState.value == ConnectionState.SCANNING) {
            _connectionState.value = ConnectionState.DISCONNECTED
        }
    }

    /**
     * Configure whether to pair or reconnect
     */
    fun setPairingMode(enabled: Boolean) {
        isPairingMode = enabled
    }

    /**
     * Connect to a specific camera device
     */
    fun connect(device: BluetoothDevice) {
        val state = _connectionState.value
        if (state == ConnectionState.CONNECTING ||
            state == ConnectionState.CONNECTED ||
            state == ConnectionState.SERVICES_DISCOVERED ||
            state == ConnectionState.HANDSHAKING ||
            state == ConnectionState.PROTOCOL_CONNECTED) {
            Log.w(TAG, "connect: Already connecting or connected (state: $state). Ignoring request.")
            return
        }
        stopScan()
        isDisconnectingActively = false
        activeDevice = device
        _connectionState.value = ConnectionState.CONNECTING
        Log.i(TAG, "Connecting to device: ${device.name} (${device.address})")

        // Connect with transport auto-set to LE for dual-mode devices
        bluetoothGatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    /**
     * Disconnect active connection
     */
    fun disconnect() {
        isDisconnectingActively = true
        reconnectAttempts = 0
        Log.i(TAG, "Actively disconnecting from camera...")
        bluetoothGatt?.let { gatt ->
            gatt.disconnect()
        }
    }

    /**
     * Writes raw framed packet to the write characteristic
     */
    fun writeRawPacket(bytes: ByteArray, writeType: Int = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) {
        val gatt = bluetoothGatt
        val char = writeCharacteristic
        if (gatt == null) {
            Log.e(TAG, "writeRawPacket: BluetoothGatt is null!")
            return
        }
        if (char == null) {
            Log.e(TAG, "writeRawPacket: Write characteristic is null!")
            return
        }

        char.value = bytes
        char.writeType = writeType
        val success = gatt.writeCharacteristic(char)
        Log.d(TAG, "writeRawPacket: Written ${bytes.size} bytes. success=$success")
    }

    /**
     * Streams GPS location data frame
     */
    fun streamLocation(location: android.location.Location) {
        val state = _connectionState.value
        Log.d(TAG, "streamLocation called. State: $state, Lat: ${location.latitude}, Lon: ${location.longitude}")
        if (state != ConnectionState.PROTOCOL_CONNECTED) {
            Log.w(TAG, "streamLocation: Ignored because state is $state (needs PROTOCOL_CONNECTED)")
            return
        }

        val seq = seqNumber
        seqNumber = (seqNumber + 1u).toUShort()
        _seqId.value = seq.toInt()

        val frame = DjiRSdkProtocol.serializeGpsToDjiFrame(location, seq)
        Log.d(TAG, "streamLocation: Serialized frame size: ${frame.size} bytes. Writing...")
        writeRawPacket(frame, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
        _packetCount.value = _packetCount.value + 1
        Log.i(TAG, "GPS frame sent. Lat: ${location.latitude}, Lon: ${location.longitude}, Seq: $seq")
    }

    // GATT Callback implementations
    private val gattCallback = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.e(TAG, "Connection status error: $status. Disconnecting...")
                handleDisconnection()
                return
            }

            if (newState == BluetoothProfile.STATE_CONNECTED) {
                Log.i(TAG, "GATT connected. Requesting MTU change...")
                _connectionState.value = ConnectionState.CONNECTED
                
                // Request MTU negotiation (size 500)
                gatt.requestMtu(500)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                Log.i(TAG, "GATT disconnected.")
                handleDisconnection()
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            Log.i(TAG, "MTU changed to $mtu, status: $status. Starting service discovery...")
            gatt.discoverServices()
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.e(TAG, "Services discovery failed: $status")
                _connectionState.value = ConnectionState.FAILED
                return
            }

            val service = gatt.getService(SERVICE_UUID)
            if (service == null) {
                Log.e(TAG, "DJI Service not found on camera!")
                _connectionState.value = ConnectionState.FAILED
                gatt.disconnect()
                return
            }

            val notifyChar = service.getCharacteristic(NOTIFY_CHAR_UUID)
            writeCharacteristic = service.getCharacteristic(WRITE_CHAR_UUID)

            if (notifyChar == null || writeCharacteristic == null) {
                Log.e(TAG, "Required DJI characteristics not found!")
                _connectionState.value = ConnectionState.FAILED
                gatt.disconnect()
                return
            }

            _connectionState.value = ConnectionState.SERVICES_DISCOVERED
            Log.i(TAG, "DJI Services and characteristics discovered. Registering notify...")

            // Register notification
            gatt.setCharacteristicNotification(notifyChar, true)
            val descriptor = notifyChar.getDescriptor(CCCD_UUID)
            if (descriptor != null) {
                descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                gatt.writeDescriptor(descriptor)
            } else {
                Log.e(TAG, "CCCD descriptor not found for Notify characteristic!")
                _connectionState.value = ConnectionState.FAILED
            }
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            if (status == BluetoothGatt.GATT_SUCCESS && descriptor.characteristic.uuid == NOTIFY_CHAR_UUID) {
                Log.i(TAG, "Notification subscription successful. Initiating handshake...")
                initiateHandshake()
            } else {
                Log.e(TAG, "Descriptor write failed: $status")
                _connectionState.value = ConnectionState.FAILED
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            val data = characteristic.value ?: return
            handleNotificationData(data)
        }

        // Support Android 13+ callback
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleNotificationData(value)
        }

        override fun onReadRemoteRssi(gatt: BluetoothGatt, rssiValue: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                _rssi.value = rssiValue
            }
        }
    }

    /**
     * Start reading RSSI value periodically
     */
    private val rssiRunnable = object : Runnable {
        override fun run() {
            if (_connectionState.value == ConnectionState.PROTOCOL_CONNECTED) {
                bluetoothGatt?.readRemoteRssi()
                handler.postDelayed(this, 3000) // Poll RSSI every 3 seconds
            }
        }
    }

    /**
     * Initiates Step 1 of the Handshake (CmdSet=0x00, CmdID=0x19)
     */
    private fun initiateHandshake() {
        _connectionState.value = ConnectionState.HANDSHAKING
        reconnectAttempts = 0 // Reset attempts on successful connection

        // Random verification data
        sentVerifyData = Random.nextInt(0, 65535).toShort()

        // 6-byte dummy MAC address padded to 16
        val dummyMac = byteArrayOf(0x12, 0x33, 0x44, 0x55, 0x66, 0x77)
        val verifyMode: Byte = if (isPairingMode) 1 else 0

        val payload = DjiRSdkProtocol.serializeConnectionRequest(
            deviceId = MY_DEVICE_ID,
            macAddress = dummyMac,
            verifyMode = verifyMode,
            verifyData = sentVerifyData
        )

        val seq = seqNumber
        seqNumber = (seqNumber + 1u).toUShort()
        _seqId.value = seq.toInt()

        Log.i(TAG, "Handshake Step 1: Sending Connection Request, verifyMode=$verifyMode, verifyData=$sentVerifyData, seq=$seq")
        val frame = DjiRSdkProtocol.createFrame(
            cmdSet = DjiRSdkProtocol.CMD_SET_COMMON,
            cmdId = DjiRSdkProtocol.CMD_ID_CONNECTION,
            cmdType = DjiRSdkProtocol.CMD_OPTIONAL_RESPONSE,
            payload = payload,
            seq = seq
        )
        writeRawPacket(frame)
    }

    /**
     * Parses notification bytes received from camera and processes handshake state
     */
    private fun handleNotificationData(data: ByteArray) {
        Log.d(TAG, "Incoming BLE notification raw: ${data.joinToString("") { "%02X".format(it) }}")
        if (data.size < 16) {
            Log.w(TAG, "handleNotificationData: Packet too small (${data.size} bytes)")
            return
        }
        if (data[0] != 0xAA.toByte()) {
            Log.w(TAG, "handleNotificationData: Invalid SOF byte ${"%02X".format(data[0])}")
            return
        }

        // Verify length
        val verLength = (data[2].toInt() and 0xFF shl 8) or (data[1].toInt() and 0xFF)
        val expectedLen = verLength and 0x03FF
        if (expectedLen > data.size) return

        // Validate Header CRC16
        val crc16Calc = DjiRSdkProtocol.calculateCrc16(data, 10)
        val crc16Recv = (data[11].toInt() and 0xFF shl 8) or (data[10].toInt() and 0xFF)
        if (crc16Calc != crc16Recv) {
            Log.e(TAG, "Header CRC-16 mismatch: calculated ${crc16Calc.toString(16)}, received ${crc16Recv.toString(16)}")
            return
        }

        // Validate Packet CRC32
        val crc32Calc = DjiRSdkProtocol.calculateCrc32(data, expectedLen - 4)
        val crc32Recv = (data[expectedLen - 1].toLong() and 0xFFL shl 24) or
                (data[expectedLen - 2].toLong() and 0xFFL shl 16) or
                (data[expectedLen - 3].toLong() and 0xFFL shl 8) or
                (data[expectedLen - 4].toLong() and 0xFFL)

        if (crc32Calc != crc32Recv) {
            Log.e(TAG, "Packet CRC-32 mismatch: calculated ${crc32Calc.toString(16)}, received ${crc32Recv.toString(16)}")
            return
        }

        val cmdType = data[3]
        val cmdSet = data[12]
        val cmdId = data[13]

        // Parse Connection Handshake command
        if (cmdSet == DjiRSdkProtocol.CMD_SET_COMMON && cmdId == DjiRSdkProtocol.CMD_ID_CONNECTION) {
            val isResponse = (cmdType.toInt() and 0x20) != 0
            if (isResponse) {
                // Handshake Step 2: Camera returns response to our request
                // Payload offset = 14
                val cameraDeviceId = (data[17].toInt() and 0xFF shl 24) or
                        (data[16].toInt() and 0xFF shl 16) or
                        (data[15].toInt() and 0xFF shl 8) or
                        (data[14].toInt() and 0xFF)
                val retCode = data[18]
                Log.i(TAG, "Handshake Step 2: Camera Response received. deviceId=${cameraDeviceId.toString(16)}, retCode=$retCode")

                // Map Device ID to Model Name
                mapDeviceIdToModel(cameraDeviceId)

                if (retCode != 0.toByte()) {
                    Log.e(TAG, "Connection rejected in Step 2. Error retCode=$retCode")
                    _connectionState.value = ConnectionState.FAILED
                    bluetoothGatt?.disconnect()
                } else {
                    Log.i(TAG, "Handshake Step 2 successful. Waiting for Camera active Connection Command...")
                }
            } else {
                // Handshake Step 3: Camera sends active connection request to remote
                // Payload offset = 14
                // verify_mode field is at offset 26 (absolute data offset = 14 + 26 = 40)
                // verify_data field is at offset 27-28 (absolute data offset = 14 + 27 = 41-42)
                if (data.size < 43) return
                val verifyMode = data[40]
                val verifyData = (data[42].toInt() and 0xFF shl 8 or (data[41].toInt() and 0xFF)).toShort()
                val cameraSeq = (data[9].toInt() and 0xFF shl 8 or (data[8].toInt() and 0xFF)).toUShort()

                Log.i(TAG, "Handshake Step 3: Camera Command received. verifyMode=$verifyMode, verifyData=$verifyData, seq=$cameraSeq")

                if (verifyMode == 2.toByte()) {
                    if (verifyData == 0.toShort()) {
                        Log.i(TAG, "Handshake Step 3 approved. Sending Step 4 Response frame...")

                        // Construct Response frame (retCode = 0, camera index = 0 in reserved[0])
                        val responsePayload = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
                            .putInt(MY_DEVICE_ID)
                            .put(0.toByte()) // retCode
                            .put(0.toByte()) // camera index in reserved[0]
                            .put(ByteArray(3)) // padding rest reserved
                            .array()

                        // Create response frame, setting response bit 5 in CmdType
                        val responseFrame = DjiRSdkProtocol.createFrame(
                            cmdSet = DjiRSdkProtocol.CMD_SET_COMMON,
                            cmdId = DjiRSdkProtocol.CMD_ID_CONNECTION,
                            cmdType = 0x20.toByte(), // Response frame type
                            payload = responsePayload,
                            seq = cameraSeq
                        )

                        writeRawPacket(responseFrame)
                        
                        // Handshake Completed!
                        Log.i(TAG, "Protocol Handshake completed successfully!")
                        _connectionState.value = ConnectionState.PROTOCOL_CONNECTED
                        
                        // Start polling RSSI
                        handler.post(rssiRunnable)
                    } else {
                        Log.e(TAG, "Handshake Step 3 rejected by camera. verifyData=$verifyData")
                        _connectionState.value = ConnectionState.FAILED
                        bluetoothGatt?.disconnect()
                    }
                }
            }
        }
    }

    private fun mapDeviceIdToModel(deviceId: Int) {
        val model = when (deviceId) {
            0xFF33 -> "Osmo Action 4"
            0xFF44 -> "Osmo Action 5 Pro"
            0xFF55 -> "Osmo Action 6"
            0xFF66 -> "Osmo 360"
            else -> "Osmo Device (${deviceId.toString(16).uppercase()})"
        }
        _cameraModel.value = model
    }

    /**
     * Handle disconnection and reconnection logic
     */
    private fun handleDisconnection() {
        bluetoothGatt?.close()
        bluetoothGatt = null
        writeCharacteristic = null
        handler.removeCallbacks(rssiRunnable)

        if (isDisconnectingActively) {
            _connectionState.value = ConnectionState.DISCONNECTED
            _discoveredDevices.value = emptyList()
            activeDevice = null
            Log.i(TAG, "Actively disconnected. No reconnection attempted.")
        } else {
            // Reconnection handler (3-strike policy)
            if (reconnectAttempts < MAX_RECONNECT_ATTEMPTS && activeDevice != null) {
                reconnectAttempts++
                _connectionState.value = ConnectionState.RECONNECTING
                Log.w(TAG, "BLE Connection dropped. Attempting reconnect $reconnectAttempts of $MAX_RECONNECT_ATTEMPTS in 3s...")
                
                handler.postDelayed({
                    activeDevice?.let { device ->
                        if (_connectionState.value == ConnectionState.RECONNECTING) {
                            connect(device)
                        }
                    }
                }, 3000)
            } else {
                Log.e(TAG, "Connection failed or maximum reconnection attempts reached.")
                _connectionState.value = ConnectionState.DISCONNECTED
                activeDevice = null
            }
        }
    }

    /**
     * Sends start recording command to the camera (0x1D, 0x03, ctrl=0)
     */
    fun startRecording() {
        if (_connectionState.value != ConnectionState.PROTOCOL_CONNECTED) {
            Log.w(TAG, "startRecording: Cannot send, state is not PROTOCOL_CONNECTED")
            return
        }
        val seq = seqNumber
        seqNumber = (seqNumber + 1u).toUShort()
        _seqId.value = seq.toInt()

        val frame = DjiRSdkProtocol.serializeRecordControlFrame(MY_DEVICE_ID, 0.toByte(), seq)
        Log.i(TAG, "Sending START recording command. Seq: $seq")
        writeRawPacket(frame)
    }

    /**
     * Sends stop recording command to the camera (0x1D, 0x03, ctrl=1)
     */
    fun stopRecording() {
        if (_connectionState.value != ConnectionState.PROTOCOL_CONNECTED) {
            Log.w(TAG, "stopRecording: Cannot send, state is not PROTOCOL_CONNECTED")
            return
        }
        val seq = seqNumber
        seqNumber = (seqNumber + 1u).toUShort()
        _seqId.value = seq.toInt()

        val frame = DjiRSdkProtocol.serializeRecordControlFrame(MY_DEVICE_ID, 1.toByte(), seq)
        Log.i(TAG, "Sending STOP recording command. Seq: $seq")
        writeRawPacket(frame)
    }
}
