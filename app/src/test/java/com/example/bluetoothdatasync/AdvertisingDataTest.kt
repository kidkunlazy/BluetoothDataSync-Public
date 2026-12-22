package com.example.bluetoothdatasync

import android.bluetooth.BluetoothDevice
import com.example.bluetoothdatasync.scanner.AdField
import com.example.bluetoothdatasync.scanner.Advertisement
import com.example.bluetoothdatasync.scanner.companyName
import com.example.bluetoothdatasync.scanner.parseAdvertisingData
import org.junit.Assert.*
import org.junit.Test

class AdvertisingDataTest {
    private fun bytes(hex: String) = hex.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun mideaAdvertisementAndScanResponseKeepBothNamesAndPayloads() {
        val packet = bytes(
            "020106 06096D69646561 06FFA806013233 0000" +
            "06096D69646561 050390FF80FF 07FFA80601030032 00"
        )
        val original = packet.copyOf()
        val parsed = parseAdvertisingData(packet)
        assertFalse(parsed.truncated)
        assertArrayEquals(original, packet)
        val fields = parsed.fields
        assertEquals(6, fields.size)
        val flags = (fields[0] as AdField.Flags).bytes.single().toInt()
        assertEquals(6, flags)
        assertEquals(listOf(R.string.flag_general, R.string.flag_no_classic), flagDescriptions(flags))
        assertEquals(AdField.LocalName("midea", complete = true), fields[1])
        assertEquals(fields[1], fields[3])
        assertEquals(AdField.ServiceList(16, true, listOf("0xFF90", "0xFF80")), fields[4])
        val manufacturers = fields.filterIsInstance<AdField.Manufacturer>()
        assertEquals(listOf(0x06A8, 0x06A8), manufacturers.map { it.companyId })
        assertEquals("GD Midea Air-Conditioning Equipment Co., Ltd.", companyName(0x06A8))
        assertEquals(listOf("01 32 33", "01 03 00 32"), manufacturers.map { it.data.displayHex() })
    }

    @Test fun shortenedUtf8NameAndUnsignedCompanyId() {
        val fields = parseAdvertisingData(bytes("0408E7A9BA 02 0A F6 05FFFFFFABCD")).fields
        assertEquals(AdField.LocalName("空", complete = false), fields[0])
        assertEquals(AdField.TxPower(-10), fields[1])
        val manufacturer = fields[2] as AdField.Manufacturer
        assertEquals(0xffff, manufacturer.companyId)
        assertNull(companyName(manufacturer.companyId))
        assertEquals("AB CD", manufacturer.data.displayHex())
    }

    @Test fun wideUuidsAndServiceDataAreLittleEndian() {
        val uuid = "ffeeddccbbaa99887766554433221100"
        val fields = parseAdvertisingData(bytes("050478563412 1107$uuid 04160F18FF 1121$uuid")).fields
        val canonical = "00112233-4455-6677-8899-aabbccddeeff"
        assertEquals(AdField.ServiceList(32, false, listOf("0x12345678")), fields[0])
        assertEquals(AdField.ServiceList(128, true, listOf(canonical)), fields[1])
        assertEquals("0x180F", (fields[2] as AdField.ServiceData).uuid)
        assertEquals("FF", (fields[2] as AdField.ServiceData).data.displayHex())
        assertEquals(canonical, (fields[3] as AdField.ServiceData).uuid)
    }

    @Test fun invalidLengthsDoNotHideCompleteFieldsOrReadPastEnd() {
        assertTrue(parseAdvertisingData(byteArrayOf()).fields.isEmpty())
        assertTrue(parseAdvertisingData(bytes("0000")).fields.isEmpty())
        val parsed = parseAdvertisingData(bytes("02FF01 020390 02FEAA 020101 060961"))
        assertTrue(parsed.truncated)
        assertEquals(listOf(0xff, 3, 0xfe), parsed.fields.filterIsInstance<AdField.Other>().map { it.type })
        assertEquals(1, (parsed.fields.last() as AdField.Flags).bytes.single().toInt())
        assertTrue(flagDescriptions(0).isEmpty())
        assertEquals(listOf(R.string.flag_limited, R.string.flag_controller), flagDescriptions(0x09))
    }

    @Test fun emptyReportKeepsPacketMetadataUntilAnotherPacketArrives() {
        val first = Advertisement("AA:BB:CC:DD:EE:FF", "Sensor", -65, bytes("020106"),
            BluetoothDevice.DEVICE_TYPE_DUAL, isLegacy = false, isTruncated = true)
        val empty = Advertisement(first.mac, null, -60, byteArrayOf()).mergeWith(first)
        assertEquals(first.copy(rssi = -60), empty)
        val next = first.copy(bytes = bytes("020101"), isLegacy = true, isTruncated = false)
        assertEquals(next, next.mergeWith(empty))
    }
}
