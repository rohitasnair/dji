package com.dji.gpsstreamer

import com.dji.gpsstreamer.protocol.DjiRSdkProtocol
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Local unit test to verify that the ported CRC-16 and CRC-32 algorithms
 * match the official DJI protocol specifications.
 */
class DjiRSdkProtocolTest {

    @Test
    fun testOfficialDjiCrcVerification() {
        // Example from documentation for switching the camera to Hyperlapse mode.
        // Full packet (27 bytes):
        // [AA, 1B, 00, 01, 00, 00, 00, 00, 05, 00, 57, EE, 1D, 04, 00, 00, 33, FF, 0A, 01, 47, 39, 36, F4, FA, E1, D0]
        val packet = byteArrayOf(
            0xAA.toByte(), 0x1B.toByte(), 0x00.toByte(), 0x01.toByte(), 0x00.toByte(),
            0x00.toByte(), 0x00.toByte(), 0x00.toByte(), 0x05.toByte(), 0x00.toByte(),
            0x57.toByte(), 0xEE.toByte(), 0x1D.toByte(), 0x04.toByte(), 0x00.toByte(),
            0x00.toByte(), 0x33.toByte(), 0xFF.toByte(), 0x0A.toByte(), 0x01.toByte(),
            0x47.toByte(), 0x39.toByte(), 0x36.toByte(), 0xF4.toByte(), 0xFA.toByte(),
            0xE1.toByte(), 0xD0.toByte()
        )

        // 1. Verify CRC-16
        // Calculated on the first 10 bytes (offsets 0 to 9)
        // Expected value from packet: 0xEE57 (little endian: [57, EE] at offsets 10, 11)
        val calculatedCrc16 = DjiRSdkProtocol.calculateCrc16(packet, 10)
        assertEquals(0xEE57, calculatedCrc16)
        println("CRC-16 verification passed! Calculated: 0x${calculatedCrc16.toString(16).uppercase()}")

        // 2. Verify CRC-32
        // Calculated on the first 23 bytes (offsets 0 to 22)
        // Expected value from packet: 0xD0E1FAF4 (little endian: [F4, FA, E1, D0] at offsets 23..26)
        val calculatedCrc32 = DjiRSdkProtocol.calculateCrc32(packet, 23)
        assertEquals(0xD0E1FAF4L, calculatedCrc32)
        println("CRC-32 verification passed! Calculated: 0x${calculatedCrc32.toString(16).uppercase()}")
    }
}
