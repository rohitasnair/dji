package com.dji.gpsstreamer.protocol

import android.location.Location
import android.os.Build
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar
import java.util.TimeZone

// ─────────────────────────────────────────────────────────────────────────────
//  Data classes for inbound camera frames
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Parsed representation of the 38-byte Camera Status Push frame (CmdSet=0x1D, CmdID=0x02).
 * Field names and offsets mirror the C struct camera_status_push_frame_t.
 */
data class CameraStatus(
    val cameraMode: Int,           // offset 0  — see CameraMode enum
    val cameraStatus: Int,         // offset 1  — 0=screen off, 1=preview, 2=playback, 3=recording, 5=pre-rec
    val videoResolution: Int,      // offset 2
    val fpsIdx: Int,               // offset 3  — 1=24,2=25,3=30,4=48,5=50,6=60,7=120
    val eisMode: Int,              // offset 4  — 0=Off,1=RS,2=HS,3=RS+,4=HB
    val recordTimeSec: Int,        // offset 5  — seconds elapsed recording
    val remainCapacityMb: Int,     // offset 19 — MB remaining on SD
    val remainTimeSec: Int,        // offset 23 — recording seconds remaining
    val powerMode: Int,            // offset 28 — 0=normal, 3=sleep
    val batPercent: Int            // offset 37 — 0–100 %
) {
    val isRecording: Boolean get() = cameraStatus == 3
    val modeName: String get() = CameraMode.fromCode(cameraMode)?.label ?: "Mode 0x%02X".format(cameraMode)
    val fpsLabel: String get() = when (fpsIdx) {
        1 -> "24fps"; 2 -> "25fps"; 3 -> "30fps"
        4 -> "48fps"; 5 -> "50fps"; 6 -> "60fps"; 7 -> "120fps"
        else -> "---"
    }
    val resolutionLabel: String get() = when (videoResolution) {
        10 -> "1080P"; 16 -> "4K 16:9"; 45 -> "2.7K"
        103 -> "4K 4:3"; else -> "Res $videoResolution"
    }
    val eisLabel: String get() = when (eisMode) {
        0 -> "Off"; 1 -> "RS"; 2 -> "HS"; 3 -> "RS+"; 4 -> "HB"; else -> "EIS $eisMode"
    }
    val statusLabel: String get() = when (cameraStatus) {
        0 -> "SCREEN OFF"; 1 -> "PREVIEW"; 2 -> "PLAYBACK"
        3 -> "RECORDING"; 5 -> "PRE-REC"; else -> "STATUS $cameraStatus"
    }
}

/**
 * Parsed Version Query response (CmdSet=0x00, CmdID=0x00).
 */
data class VersionInfo(
    val ackResult: Int,
    val productId: String,
    val sdkVersion: String
)

// ─────────────────────────────────────────────────────────────────────────────
//  Camera Mode enum
// ─────────────────────────────────────────────────────────────────────────────

enum class CameraMode(val code: Int, val label: String) {
    SLOW_MOTION(0x00, "Slow Motion"),
    VIDEO(0x01, "Video"),
    TIMELAPSE(0x02, "Timelapse"),
    PHOTO(0x05, "Photo"),
    HYPERLAPSE(0x0A, "Hyperlapse"),
    LIVE_STREAMING(0x1A, "Live Streaming"),
    UVC_LIVE(0x23, "UVC Live"),
    SUPER_NIGHT(0x28, "SuperNight"),
    SUBJECT_TRACKING(0x34, "Subject Tracking");

    companion object {
        fun fromCode(code: Int): CameraMode? = values().firstOrNull { it.code == code }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
//  Protocol object
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Port of the DJI R SDK Protocol structure from C/ESP-IDF.
 * Handles custom CRC calculations and serialization/deserialization of all commands.
 */
object DjiRSdkProtocol {

    // ── Command Sets ──────────────────────────────────────────────────────────
    const val CMD_SET_COMMON: Byte = 0x00
    const val CMD_SET_CAMERA: Byte = 0x1D

    // ── Common Command IDs (CmdSet 0x00) ──────────────────────────────────────
    const val CMD_ID_VERSION: Byte = 0x00
    const val CMD_ID_KEY_REPORT: Byte = 0x11
    const val CMD_ID_RESTART: Byte = 0x16
    const val CMD_ID_GPS: Byte = 0x17
    const val CMD_ID_CONNECTION: Byte = 0x19
    const val CMD_ID_POWER: Byte = 0x1A.toByte()

    // ── Camera Command IDs (CmdSet 0x1D) ─────────────────────────────────────
    const val CMD_ID_RECORD: Byte = 0x03
    const val CMD_ID_MODE_SWITCH: Byte = 0x04
    const val CMD_ID_STATUS_PUSH: Byte = 0x02
    const val CMD_ID_STATUS_SUB: Byte = 0x05

    // ── Command Types ─────────────────────────────────────────────────────────
    const val CMD_NO_RESPONSE: Byte = 0x00      // Fire and forget
    const val CMD_OPTIONAL_RESPONSE: Byte = 0x01 // Response preferred but not mandatory
    const val CMD_MANDATORY_RESPONSE: Byte = 0x02 // Response mandatory

    // ── Key Codes (for CMD_ID_KEY_REPORT) ────────────────────────────────────
    const val KEY_RECORD: Byte = 0x01
    const val KEY_QS: Byte = 0x02
    const val KEY_SNAPSHOT: Byte = 0x03

    // ── Device IDs ───────────────────────────────────────────────────────────
    const val REMOTE_DEVICE_ID = 0xFF330000.toInt()  // Remote side (this app)

    // ─────────────────────────────────────────────────────────────────────────
    //  CRC Tables (ported from custom_crc16.c and custom_crc32.c)
    // ─────────────────────────────────────────────────────────────────────────

    private val crc16Table = intArrayOf(
        0x0000, 0xc0c1, 0xc181, 0x0140, 0xc301, 0x03c0, 0x0280, 0xc241,
        0xc601, 0x06c0, 0x0780, 0xc741, 0x0500, 0xc5c1, 0xc481, 0x0440,
        0xcc01, 0x0cc0, 0x0d80, 0xcd41, 0x0f00, 0xcfc1, 0xce81, 0x0e40,
        0x0a00, 0xcac1, 0xcb81, 0x0b40, 0xc901, 0x09c0, 0x0880, 0xc841,
        0xd801, 0x18c0, 0x1980, 0xd941, 0x1b00, 0xdbc1, 0xda81, 0x1a40,
        0x1e00, 0xdec1, 0xdf81, 0x1f40, 0xdd01, 0x1dc0, 0x1c80, 0xdc41,
        0x1400, 0xd4c1, 0xd581, 0x1540, 0xd701, 0x17c0, 0x1680, 0xd641,
        0xd201, 0x12c0, 0x1380, 0xd341, 0x1100, 0xd1c1, 0xd081, 0x1040,
        0xf001, 0x30c0, 0x3180, 0xf141, 0x3300, 0xf3c1, 0xf281, 0x3240,
        0x3600, 0xf6c1, 0xf781, 0x3740, 0xf501, 0x35c0, 0x3480, 0xf441,
        0x3c00, 0xfcc1, 0xfd81, 0x3d40, 0xff01, 0x3fc0, 0x3e80, 0xfe41,
        0xfa01, 0x3ac0, 0x3b80, 0xfb41, 0x3900, 0xf9c1, 0xf881, 0x3840,
        0x2800, 0xe8c1, 0xe981, 0x2940, 0xeb01, 0x2bc0, 0x2a80, 0xea41,
        0xee01, 0x2ec0, 0x2f80, 0xef41, 0x2d00, 0xedc1, 0xec81, 0x2c40,
        0xe401, 0x24c0, 0x2580, 0xe541, 0x2700, 0xe7c1, 0xe681, 0x2640,
        0x2200, 0xe2c1, 0xe381, 0x2340, 0xe101, 0x21c0, 0x2080, 0xe041,
        0xa001, 0x60c0, 0x6180, 0xa141, 0x6300, 0xa3c1, 0xa281, 0x6240,
        0x6600, 0xa6c1, 0xa781, 0x6740, 0xa501, 0x65c0, 0x6480, 0xa441,
        0x6c00, 0xacc1, 0xad81, 0x6d40, 0xaf01, 0x6fc0, 0x6e80, 0xae41,
        0xaa01, 0x6ac0, 0x6b80, 0xab41, 0x6900, 0xa9c1, 0xa881, 0x6840,
        0x7800, 0xb8c1, 0xb981, 0x7940, 0xbb01, 0x7bc0, 0x7a80, 0xba41,
        0xbe01, 0x7ec0, 0x7f80, 0xbf41, 0x7d00, 0xbdc1, 0xbc81, 0x7c40,
        0xb401, 0x74c0, 0x7580, 0xb541, 0x7700, 0xb7c1, 0xb681, 0x7640,
        0x7200, 0xb2c1, 0xb381, 0x7340, 0xb101, 0x71c0, 0x7080, 0xb041,
        0x5000, 0x90c1, 0x9181, 0x5140, 0x9301, 0x53c0, 0x5280, 0x9241,
        0x9601, 0x56c0, 0x5780, 0x9741, 0x5500, 0x95c1, 0x9481, 0x5440,
        0x9c01, 0x5cc0, 0x5d80, 0x9d41, 0x5f00, 0x9fc1, 0x9e81, 0x5e40,
        0x5a00, 0x9ac1, 0x9b81, 0x5b40, 0x9901, 0x59c0, 0x5880, 0x9841,
        0x8801, 0x48c0, 0x4980, 0x8941, 0x4b00, 0x8bc1, 0x8a81, 0x4a40,
        0x4e00, 0x8ec1, 0x8f81, 0x4f40, 0x8d01, 0x4dc0, 0x4c80, 0x8c41,
        0x4400, 0x84c1, 0x8581, 0x4540, 0x8701, 0x47c0, 0x4680, 0x8641,
        0x8201, 0x42c0, 0x4380, 0x8341, 0x4100, 0x81c1, 0x8081, 0x4040
    )

    private val crc32Table = longArrayOf(
        0x00000000L, 0x77073096L, 0xee0e612cL, 0x990951baL, 0x076dc419L, 0x706af48fL, 0xe963a535L, 0x9e6495a3L,
        0x0edb8832L, 0x79dcb8a4L, 0xe0d5e91eL, 0x97d2d988L, 0x09b64c2bL, 0x7eb17cbdL, 0xe7b82d07L, 0x90bf1d91L,
        0x1db71064L, 0x6ab020f2L, 0xf3b97148L, 0x84be41deL, 0x1adad47dL, 0x6ddde4ebL, 0xf4d4b551L, 0x83d385c7L,
        0x136c9856L, 0x646ba8c0L, 0xfd62f97aL, 0x8a65c9ecL, 0x14015c4fL, 0x63066cd9L, 0xfa0f3d63L, 0x8d080df5L,
        0x3b6e20c8L, 0x4c69105eL, 0xd56041e4L, 0xa2677172L, 0x3c03e4d1L, 0x4b04d447L, 0xd20d85fdL, 0xa50ab56bL,
        0x35b5a8faL, 0x42b2986cL, 0xdbbbc9d6L, 0xacbcf940L, 0x32d86ce3L, 0x45df5c75L, 0xdcd60dcfL, 0xabd13d59L,
        0x26d930acL, 0x51de003aL, 0xc8d75180L, 0xbfd06116L, 0x21b4f4b5L, 0x56b3c423L, 0xcfba9599L, 0xb8bda50fL,
        0x2802b89eL, 0x5f058808L, 0xc60cd9b2L, 0xb10be924L, 0x2f6f7c87L, 0x58684c11L, 0xc1611dabL, 0xb6662d3dL,
        0x76dc4190L, 0x01db7106L, 0x98d220bcL, 0xefd5102aL, 0x71b18589L, 0x06b6b51fL, 0x9fbfe4a5L, 0xe8b8d433L,
        0x7807c9a2L, 0x0f00f934L, 0x9609a88eL, 0xe10e9818L, 0x7f6a0dbbL, 0x086d3d2dL, 0x91646c97L, 0xe6635c01L,
        0x6b6b51f4L, 0x1c6c6162L, 0x856530d8L, 0xf262004eL, 0x6c0695edL, 0x1b01a57bL, 0x8208f4c1L, 0xf50fc457L,
        0x65b0d9c6L, 0x12b7e950L, 0x8bbeb8eaL, 0xfcb9887cL, 0x62dd1ddfL, 0x15da2d49L, 0x8cd37cf3L, 0xfbd44c65L,
        0x4db26158L, 0x3ab551ceL, 0xa3bc0074L, 0xd4bb30e2L, 0x4adfa541L, 0x3dd895d7L, 0xa4d1c46dL, 0xd3d6f4fbL,
        0x4369e96aL, 0x346ed9fcL, 0xad678846L, 0xda60b8d0L, 0x44042d73L, 0x33031de5L, 0xaa0a4c5fL, 0xdd0d7cc9L,
        0x5005713cL, 0x270241aaL, 0xbe0b1010L, 0xc90c2086L, 0x5768b525L, 0x206f85b3L, 0xb966d409L, 0xce61e49fL,
        0x5edef90eL, 0x29d9c998L, 0xb0d09822L, 0xc7d7a8b4L, 0x59b33d17L, 0x2eb40d81L, 0xb7bd5c3bL, 0xc0ba6cadL,
        0xedb88320L, 0x9abfb3b6L, 0x03b6e20cL, 0x74b1d29aL, 0xead54739L, 0x9dd277afL, 0x04db2615L, 0x73dc1683L,
        0xe3630b12L, 0x94643b84L, 0x0d6d6a3eL, 0x7a6a5aa8L, 0xe40ecf0bL, 0x9309ff9dL, 0x0a00ae27L, 0x7d079eb1L,
        0xf00f9344L, 0x8708a3d2L, 0x1e01f268L, 0x6906c2feL, 0xf762575dL, 0x806567cbL, 0x196c3671L, 0x6e6b06e7L,
        0xfed41b76L, 0x89d32be0L, 0x10da7a5aL, 0x67dd4accL, 0xf9b9df6fL, 0x8ebeeff9L, 0x17b7be43L, 0x60b08ed5L,
        0xd6d6a3e8L, 0xa1d1937eL, 0x38d8c2c4L, 0x4fdff252L, 0xd1bb67f1L, 0xa6bc5767L, 0x3fb506ddL, 0x48b2364bL,
        0xd80d2bdaL, 0xaf0a1b4cL, 0x36034af6L, 0x41047a60L, 0xdf60efc3L, 0xa867df55L, 0x316e8eefL, 0x4669be79L,
        0xcb61b38cL, 0xbc66831aL, 0x256fd2a0L, 0x5268e236L, 0xcc0c7795L, 0xbb0b4703L, 0x220216b9L, 0x5505262fL,
        0xc5ba3bbeL, 0xb2bd0b28L, 0x2bb45a92L, 0x5cb36a04L, 0xc2d7ffa7L, 0xb5d0cf31L, 0x2cd99e8bL, 0x5bdeae1dL,
        0x9b64c2b0L, 0xec63f226L, 0x756aa39cL, 0x026d930aL, 0x9c0906a9L, 0xeb0e363fL, 0x72076785L, 0x05005713L,
        0x95bf4a82L, 0xe2b87a14L, 0x7bb12baeL, 0x0cb61b38L, 0x92d28e9bL, 0xe5d5be0dL, 0x7cdcefb7L, 0x0bdbdf21L,
        0x86d3d2d4L, 0xf1d4e242L, 0x68ddb3f8L, 0x1fda836eL, 0x81be16cdL, 0xf6b9265bL, 0x6fb077e1L, 0x18b74777L,
        0x88085ae6L, 0xff0f6a70L, 0x66063bcaL, 0x11010b5cL, 0x8f659effL, 0xf862ae69L, 0x616bffd3L, 0x166ccf45L,
        0xa00ae278L, 0xd70dd2eeL, 0x4e048354L, 0x3903b3c2L, 0xa7672661L, 0xd06016f7L, 0x4969474dL, 0x3e6e77dbL,
        0xaed16a4aL, 0xd9d65adcL, 0x40df0b66L, 0x37d83bf0L, 0xa9bcae53L, 0xdebb9ec5L, 0x47b2cf7fL, 0x30b5ffe9L,
        0xbdbdf21cL, 0xcabac28aL, 0x53b39330L, 0x24b4a3a6L, 0xbad03605L, 0xcdd70693L, 0x54de5729L, 0x23d967bfL,
        0xb3667a2eL, 0xc4614ab8L, 0x5d681b02L, 0x2a6f2b94L, 0xb40bbe37L, 0xc30c8ea1L, 0x5a05df1bL, 0x2d02ef8dL
    )

    // ─────────────────────────────────────────────────────────────────────────
    //  CRC Calculations
    // ─────────────────────────────────────────────────────────────────────────

    /** CRC-16 with custom initial value 0x3AA3 (from custom_crc16.c). */
    fun calculateCrc16(data: ByteArray, length: Int): Int {
        var crc = 0x3AA3
        for (i in 0 until length) {
            val byteVal = data[i].toInt() and 0xFF
            val tblIdx = (crc xor byteVal) and 0xFF
            crc = (crc16Table[tblIdx] xor (crc ushr 8)) and 0xFFFF
        }
        return crc
    }

    /** CRC-32 with custom initial value 0x3AA3, no final XOR (from custom_crc32.c). */
    fun calculateCrc32(data: ByteArray, length: Int): Long {
        var crc = 0x3AA3L
        for (i in 0 until length) {
            val byteVal = data[i].toLong() and 0xFFL
            val tblIdx = ((crc xor byteVal) and 0xFFL).toInt()
            crc = (crc32Table[tblIdx] xor (crc ushr 8)) and 0xFFFFFFFFL
        }
        return crc
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Frame builder
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Assembles a complete DJI R SDK protocol frame.
     *
     * Layout:
     *  [0]      SOF = 0xAA
     *  [1-2]    Ver/Len  (little-endian, bits [9:0]=total length, bits [15:10]=version=0)
     *  [3]      CmdType
     *  [4]      ENC = 0x00
     *  [5-7]    RES = 0x00 0x00 0x00
     *  [8-9]    SEQ (little-endian)
     *  [10-11]  CRC-16 over bytes 0-9
     *  [12]     CmdSet
     *  [13]     CmdID
     *  [14..]   Payload
     *  [tail]   CRC-32 over bytes 0..(14+payloadSize-1)
     */
    fun createFrame(
        cmdSet: Byte,
        cmdId: Byte,
        cmdType: Byte,
        payload: ByteArray,
        seq: UShort
    ): ByteArray {
        val payloadSize = payload.size
        val totalLength = 14 + payloadSize + 4
        val frame = ByteArray(totalLength)

        frame[0] = 0xAA.toByte()
        val verLength = (0 shl 10) or (totalLength and 0x03FF)
        frame[1] = (verLength and 0xFF).toByte()
        frame[2] = ((verLength shr 8) and 0xFF).toByte()
        frame[3] = cmdType
        frame[4] = 0x00
        frame[5] = 0x00; frame[6] = 0x00; frame[7] = 0x00
        frame[8] = (seq.toInt() and 0xFF).toByte()
        frame[9] = ((seq.toInt() shr 8) and 0xFF).toByte()

        val crc16 = calculateCrc16(frame, 10)
        frame[10] = (crc16 and 0xFF).toByte()
        frame[11] = ((crc16 shr 8) and 0xFF).toByte()

        frame[12] = cmdSet
        frame[13] = cmdId
        System.arraycopy(payload, 0, frame, 14, payloadSize)

        val crc32 = calculateCrc32(frame, 14 + payloadSize)
        val tail = 14 + payloadSize
        frame[tail]     = (crc32 and 0xFFL).toByte()
        frame[tail + 1] = ((crc32 shr 8) and 0xFFL).toByte()
        frame[tail + 2] = ((crc32 shr 16) and 0xFFL).toByte()
        frame[tail + 3] = ((crc32 shr 24) and 0xFFL).toByte()

        return frame
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Outbound payload serializers
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * 33-byte Connection Request payload (connection_request_command_frame).
     */
    fun serializeConnectionRequest(
        deviceId: Int,
        macAddress: ByteArray,
        verifyMode: Byte,
        verifyData: Short
    ): ByteArray {
        val buf = ByteBuffer.allocate(33).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(deviceId)
        buf.put(macAddress.size.toByte())
        val macPad = ByteArray(16)
        System.arraycopy(macAddress, 0, macPad, 0, minOf(macAddress.size, 16))
        buf.put(macPad)
        buf.putInt(0)            // fw_version
        buf.put(0.toByte())      // conidx
        buf.put(verifyMode)
        buf.putShort(verifyData)
        buf.put(ByteArray(4))    // reserved[4]
        return buf.array()
    }

    /**
     * 48-byte GPS data push payload (gps_data_push_command_frame).
     */
    fun serializeGpsToDjiPayload(location: Location): ByteArray {
        val buf = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN)

        val cal = Calendar.getInstance(TimeZone.getTimeZone("GMT+8")).apply { timeInMillis = location.time }
        val ymd = cal.get(Calendar.YEAR) * 10000 +
                  (cal.get(Calendar.MONTH) + 1) * 100 +
                  cal.get(Calendar.DAY_OF_MONTH)
        val hms = cal.get(Calendar.HOUR_OF_DAY) * 10000 +
                  cal.get(Calendar.MINUTE) * 100 +
                  cal.get(Calendar.SECOND)
        buf.putInt(ymd)
        buf.putInt(hms)
        buf.putInt((location.longitude * 10_000_000).toInt())
        buf.putInt((location.latitude  * 10_000_000).toInt())
        buf.putInt((location.altitude  * 1000).toInt())

        val speedCmS = location.speed * 100f
        var speedN = 0f; var speedE = 0f
        if (location.hasBearing()) {
            val rad = Math.toRadians(location.bearing.toDouble())
            speedN = (speedCmS * Math.cos(rad)).toFloat()
            speedE = (speedCmS * Math.sin(rad)).toFloat()
        }
        buf.putFloat(speedN)
        buf.putFloat(speedE)
        buf.putFloat(0f) // downward

        val vertAccMm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasVerticalAccuracy())
            (location.verticalAccuracyMeters * 1000).toInt() else 5000
        val horizAccMm = if (location.hasAccuracy()) (location.accuracy * 1000).toInt() else 3000
        val speedAccCmS = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasSpeedAccuracy())
            (location.speedAccuracyMetersPerSecond * 100).toInt() else 100
        buf.putInt(vertAccMm)
        buf.putInt(horizAccMm)
        buf.putInt(speedAccCmS)
        buf.putInt(location.extras?.getInt("satellites") ?: 10)
        return buf.array()
    }

    fun serializeGpsToDjiFrame(location: Location, seq: UShort): ByteArray =
        createFrame(CMD_SET_COMMON, CMD_ID_GPS, CMD_NO_RESPONSE, serializeGpsToDjiPayload(location), seq)

    /**
     * 9-byte Recording Control payload (record_control_command_frame).
     * recordCtrl: 0x00 = Start, 0x01 = Stop
     */
    fun serializeRecordControl(deviceId: Int, recordCtrl: Byte): ByteArray {
        val buf = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(deviceId); buf.put(recordCtrl); buf.put(ByteArray(4))
        return buf.array()
    }

    fun serializeRecordControlFrame(deviceId: Int, recordCtrl: Byte, seq: UShort): ByteArray =
        createFrame(CMD_SET_CAMERA, CMD_ID_RECORD, CMD_OPTIONAL_RESPONSE,
            serializeRecordControl(deviceId, recordCtrl), seq)

    /**
     * 9-byte Camera Mode Switch payload (camera_mode_switch_command_frame).
     * Mirrors C struct: device_id(4) + mode(1) + reserved[4]
     */
    fun serializeCameraMode(deviceId: Int, mode: CameraMode): ByteArray {
        val buf = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(deviceId)
        buf.put(mode.code.toByte())
        buf.put(byteArrayOf(0x01, 0x47, 0x39, 0x36)) // reserved — matches C reference
        return buf.array()
    }

    fun serializeCameraModeFrame(deviceId: Int, mode: CameraMode, seq: UShort): ByteArray =
        createFrame(CMD_SET_CAMERA, CMD_ID_MODE_SWITCH, CMD_OPTIONAL_RESPONSE,
            serializeCameraMode(deviceId, mode), seq)

    /**
     * 3-byte Key Report payload (key_report_command_frame).
     * keyCode: KEY_RECORD / KEY_QS / KEY_SNAPSHOT
     * mode: 0x01 = event-mode (short/long/double); 0x00 = state-mode (press/release)
     * keyValue: 0x00 = short press event
     */
    fun serializeKeyReport(keyCode: Byte, mode: Byte = 0x01, keyValue: Byte = 0x00): ByteArray =
        byteArrayOf(keyCode, mode, keyValue)

    fun serializeKeyReportFrame(keyCode: Byte, seq: UShort): ByteArray =
        createFrame(CMD_SET_COMMON, CMD_ID_KEY_REPORT, CMD_OPTIONAL_RESPONSE,
            serializeKeyReport(keyCode), seq)

    /**
     * Camera Status Subscription payload (camera_status_subscribe_command_frame).
     * Sent to CmdSet=0x1D, CmdID=0x05.
     * pushMode=3 → periodic + on-change; pushFreq=20 → 2 Hz (period in 100ms units → 20×100ms=2s)
     * Note: pushFreq field value 20 = 2 Hz was verified from the ESP32 source (status_logic.c).
     */
    fun serializeStatusSubscription(pushMode: Byte = 3, pushFreq: Byte = 20): ByteArray =
        byteArrayOf(pushMode, pushFreq)

    fun serializeStatusSubscriptionFrame(seq: UShort): ByteArray =
        createFrame(CMD_SET_CAMERA, CMD_ID_STATUS_SUB, CMD_OPTIONAL_RESPONSE,
            serializeStatusSubscription(), seq)

    /**
     * Power Mode payload (camera_power_mode_command_frame).
     * powerMode: 0 = normal/wake, 3 = sleep
     */
    fun serializePowerMode(sleep: Boolean): ByteArray =
        byteArrayOf(if (sleep) 3.toByte() else 0.toByte())

    fun serializePowerModeFrame(sleep: Boolean, seq: UShort): ByteArray =
        createFrame(CMD_SET_COMMON, CMD_ID_POWER, CMD_OPTIONAL_RESPONSE,
            serializePowerMode(sleep), seq)

    /**
     * Version Query — no payload (version_query_command_frame).
     */
    fun serializeVersionQueryFrame(seq: UShort): ByteArray =
        createFrame(CMD_SET_COMMON, CMD_ID_VERSION, CMD_MANDATORY_RESPONSE, ByteArray(0), seq)

    // ─────────────────────────────────────────────────────────────────────────
    //  Inbound frame parsers
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Parses a Camera Status Push frame payload starting at [offset] (after CmdSet/CmdID bytes).
     * Payload must be at least 38 bytes from [offset].
     * Offsets mirror camera_status_push_frame_t in dji_protocol_data_structures.h.
     */
    fun parseStatusPush(data: ByteArray, offset: Int): CameraStatus? {
        if (data.size < offset + 38) return null
        val buf = ByteBuffer.wrap(data, offset, data.size - offset).order(ByteOrder.LITTLE_ENDIAN)
        val cameraMode    = buf.get().toInt() and 0xFF       // +0
        val cameraStatus  = buf.get().toInt() and 0xFF       // +1
        val videoRes      = buf.get().toInt() and 0xFF       // +2
        val fpsIdx        = buf.get().toInt() and 0xFF       // +3
        val eisMode       = buf.get().toInt() and 0xFF       // +4
        val recordTime    = buf.int                          // +5  (4 bytes)
        // bytes +9..+18 = various counters, skip
        buf.position(buf.position() + 10)                   // advance 10 bytes (+9..+18)
        val remainCap     = buf.int                          // +19 (4 bytes)
        val remainTime    = buf.int                          // +23 (4 bytes)
        // +27 = 1 byte skip
        buf.get()                                            // +27
        val powerMode     = buf.get().toInt() and 0xFF       // +28
        // +29..+36 = skip 8 bytes
        buf.position(buf.position() + 8)
        val batPercent    = buf.get().toInt() and 0xFF       // +37
        return CameraStatus(
            cameraMode, cameraStatus, videoRes, fpsIdx, eisMode,
            recordTime, remainCap, remainTime, powerMode, batPercent
        )
    }

    /**
     * Parses a Version Query Response payload starting at [offset].
     * Layout: ack_result(2) + product_id(16 bytes ASCII) + sdk_version(variable)
     */
    fun parseVersionResponse(data: ByteArray, offset: Int): VersionInfo? {
        if (data.size < offset + 18) return null
        val ack = ((data[offset + 1].toInt() and 0xFF) shl 8) or (data[offset].toInt() and 0xFF)
        val productId = String(data, offset + 2, 16).trimEnd('\u0000')
        val sdkVer = if (data.size > offset + 18)
            String(data, offset + 18, data.size - (offset + 18)).trimEnd('\u0000')
        else ""
        return VersionInfo(ack, productId, sdkVer)
    }

    /**
     * Reads a single return-code byte from a generic ACK payload at [offset].
     */
    fun parseRetCode(data: ByteArray, offset: Int): Byte? {
        if (data.size <= offset) return null
        return data[offset]
    }
}
