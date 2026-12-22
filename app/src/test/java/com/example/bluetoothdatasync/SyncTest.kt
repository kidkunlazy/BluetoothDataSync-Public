package com.example.bluetoothdatasync

import android.Manifest
import com.example.bluetoothdatasync.api.ApiClient
import com.example.bluetoothdatasync.manager.ForwardInterval
import com.example.bluetoothdatasync.manager.SyncConfig
import com.example.bluetoothdatasync.manager.normalizeMac
import com.example.bluetoothdatasync.manager.normalizePayload
import com.example.bluetoothdatasync.manager.toHexString
import com.example.bluetoothdatasync.scanner.Advertisement
import com.example.bluetoothdatasync.scanner.scanPermissions
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class SyncTest {
    private val config = SyncConfig("AA:BB:CC:DD:EE:FF", "https://example.org/ingest", "", "")

    @Test fun previewDoesNotChangeRawBytes() {
        val data = byteArrayOf(0, 2, -128, -1)
        assertEquals("00 02 80 FF", data.displayHex())
        assertEquals("00 02 …", data.displayHex(2))
        assertEquals("000280ff", data.toHexString())
        assertEquals("", byteArrayOf().displayHex())
    }

    @Test fun latestPreviewKeepsNameAndIgnoresEmptyReports() {
        val first = Advertisement(config.mac, "Sensor", -60, byteArrayOf(1))
        val latest = Advertisement(config.mac, null, -55, byteArrayOf(2)).mergeWith(first)
        val empty = Advertisement(config.mac, null, -70, byteArrayOf()).mergeWith(latest)
        assertEquals("Sensor", empty.name)
        assertEquals(-70, empty.rssi)
        assertEquals("02", empty.bytes.displayHex())
        assertEquals("01", first.bytes.displayHex())
    }

    @Test fun intervalIsInWholeSeconds() {
        assertEquals(180, ForwardInterval.DEFAULT_SECONDS)
        for (value in listOf("10", "180", "86400")) {
            assertEquals(value.toInt(), ForwardInterval.parse(value))
        }
        for (value in listOf("", "-1", "0", "9", "86401", "30.5", "999999999999")) {
            assertNull(ForwardInterval.parse(value))
        }
    }

    @Test fun changingIntervalRetainsElapsedTime() {
        assertEquals(180000L, ForwardInterval.remainingMillis(180, 0))
        assertEquals(0L, ForwardInterval.remainingMillis(10, 20000))
        assertEquals(40000L, ForwardInterval.remainingMillis(60, 20000))
    }

    @Test fun macFormats() {
        for (input in listOf(" aa:bb:cc:dd:ee:ff ", "AAbbCCddEEff", "aa-bb-cc-dd-ee-ff")) {
            assertEquals(config.mac, normalizeMac(input))
        }
        for (input in listOf("gg:11:22:33:44:55", "001122", "A::BCDEF001122")) {
            assertFalse(config.copy(mac = normalizeMac(input)).valid)
        }
    }

    @Test fun supportedApiPermissions() {
        assertTrue(scanPermissions(21).isEmpty())
        assertEquals(listOf(Manifest.permission.ACCESS_FINE_LOCATION), scanPermissions(23))
        assertEquals(scanPermissions(23), scanPermissions(30))
        assertEquals(listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT), scanPermissions(31))
        assertEquals(scanPermissions(31), scanPermissions(37))
    }

    @Test fun strictHex() {
        assertEquals("00ff80", byteArrayOf(0, -1, -128).toHexString())
        assertEquals("00ff80", normalizePayload("00 FF 80"))
        assertNotNull(normalizePayload("ff".repeat(1650)))
        for (input in listOf("", "123", "0xff", "ff".repeat(1651))) assertNull(normalizePayload(input))
    }

    @Test fun secureDestinationAndHeaders() {
        for (url in listOf("bad", "http://example.org", "https://user:pwd@example.org", "https://example.org/#x")) {
            assertFalse(config.copy(url = url).valid)
        }
        assertFalse(config.copy(key = "bad\nheader").valid)
    }

    @Test fun optionalHeadersAndOriginalPayload() {
        val request = ApiClient.request(config, "020106")
        assertEquals("POST", request.method)
        assertNull(request.header("X-LC-Id"))
        assertNull(request.header("X-LC-Key"))
        val body = Buffer()
        request.body!!.writeTo(body)
        assertEquals("""{"mac":"AA:BB:CC:DD:EE:FF","data":"020106"}""", body.readUtf8())
        val withKey = ApiClient.request(config.copy(appId = "id", key = "secret"), "aa")
        assertEquals("id", withKey.header("X-LC-Id"))
        assertEquals("secret", withKey.header("X-LC-Key"))
    }
}
