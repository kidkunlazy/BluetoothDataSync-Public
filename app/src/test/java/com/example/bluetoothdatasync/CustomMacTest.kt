package com.example.bluetoothdatasync

import com.example.bluetoothdatasync.broadcast.BroadcastPayload
import com.example.bluetoothdatasync.broadcast.StaticRandomMac
import com.example.bluetoothdatasync.manager.toHexString
import org.junit.Assert.*
import org.junit.Test

class CustomMacTest {
    private val mac = "C2:34:56:78:9A:BC"
    private val manufacturer = "05ff3412abcd"
    // AD type 0x21, little-endian service UUID, six bytes in display order.
    private val field = "17213acef55bc2895f9b7f47acaca899966dc23456789abc"

    @Test fun sevenConsecutiveTapsUnlockOnceAndLongGapsResetTheCount() {
        val taps = VersionTaps()
        repeat(3) { assertFalse(taps.tap(it * 100L)) }
        assertTrue(taps.inProgress)
        taps.reset()
        assertFalse(taps.inProgress)
        repeat(6) { assertFalse(taps.tap(300L + it * 100L)) }
        repeat(6) { assertFalse(taps.tap(2100L + it * 100L)) }
        assertTrue(taps.tap(2700L))
        assertFalse(taps.inProgress)
        assertFalse(taps.tap(2800L))
    }

    @Test fun acceptsOnlyStaticRandomAddressesWithBothZeroAndOneInTheRandomPart() {
        for (input in listOf(mac, " c2-34-56-78-9a-bc ", "c23456789abc")) {
            assertEquals(mac, StaticRandomMac.parse(input))
        }
        for (input in listOf("C0:00:00:00:00:01", "FF:FF:FF:FF:FF:FE", "C1:00:00:00:00:00")) {
            assertEquals(input, StaticRandomMac.parse(input))
        }
        for (bad in listOf("", "C0:00:00:00:00:00", "FF:FF:FF:FF:FF:FF", "bf0123456789",
            "010203040506", "420000000001", "C2:34:56-78:9A:BC", "C23456789AB", "C23456789ABG",
            "ﬀ:00:00:00:00:01")) {
            assertNull(bad, StaticRandomMac.parse(bad))
        }
    }

    @Test fun generatedAddressesAreUsable() {
        val values = List(128) { StaticRandomMac.generate() }
        assertTrue(values.toSet().size > 1)
        values.forEach { assertEquals(it, StaticRandomMac.parse(it)) }
    }

    @Test fun smallPacketsContainBothTheCloudDataAndCustomMac() {
        val original = BroadcastPayload.forAdvertising(manufacturer, null)!!
        assertEquals(6, original.size)
        assertNull(original.customMac)
        assertFalse(original.wideServiceData)
        val sent = BroadcastPayload.forAdvertising(manufacturer, mac)!!
        assertEquals(30, sent.size)
        assertTrue(sent.wideServiceData)
        assertNull(sent.scanResponseMac)
        assertEquals("abcd", sent.manufacturers.getValue(0x1234).toHexString())
        assertEquals("c23456789abc", sent.services.getValue(BroadcastPayload.MAC_SERVICE).toHexString())
        assertEquals(mac, BroadcastPayload.parse(manufacturer + field)!!.customMac)
    }

    @Test fun legacyOverflowUsesScanResponseAndExtendedPacketsCountAllBytes() {
        fun tagged(size: Int): BroadcastPayload {
            val raw = "%02xff3412".format(size - 1) + "ab".repeat(size - 4)
            return BroadcastPayload.forAdvertising(raw, mac)!!
        }
        assertEquals(31, tagged(7).size)
        for (size in listOf(8, 31)) {
            val packet = tagged(size)
            assertEquals(size, packet.size)
            assertTrue(packet.services.isEmpty())
            assertEquals("c23456789abc", packet.scanResponseMac!!.toHexString())
        }
        assertEquals(mac, BroadcastPayload.parse(manufacturer + "00".repeat(25) + field)!!.customMac)
        assertEquals(56, tagged(32).size)
        assertNull(tagged(32).scanResponseMac)
    }

    @Test fun replacesOnlyValidExistingFieldsAndDoesNotReviveEmptyData() {
        val relayed = BroadcastPayload.forAdvertising(manufacturer + field, "FF0000000001")!!
        assertEquals("FF:00:00:00:00:01", relayed.customMac)
        assertEquals(30, relayed.size)
        assertEquals(mac, BroadcastPayload.forAdvertising(field, null)!!.customMac)
        assertNull(BroadcastPayload.forAdvertising(manufacturer, "AA0000000001"))
        assertEquals(0, BroadcastPayload.forAdvertising("020106", mac)!!.size)
        val invalid = field.dropLast(12) + "c00000000000"
        assertNull(BroadcastPayload.parse(invalid)!!.customMac)
        assertNull(BroadcastPayload.forAdvertising(invalid, mac))
        assertNull(BroadcastPayload.parse(field.replaceFirst("17", "16").dropLast(2))!!.customMac)
    }
}
