package com.example.bluetoothdatasync

import android.Manifest
import com.example.bluetoothdatasync.api.ApiClient
import com.example.bluetoothdatasync.api.CloudResult
import com.example.bluetoothdatasync.broadcast.BroadcastPayload
import com.example.bluetoothdatasync.broadcast.syncPermissions
import com.example.bluetoothdatasync.manager.SyncConfig
import com.example.bluetoothdatasync.manager.ForwardInterval
import com.example.bluetoothdatasync.manager.toHexString
import com.example.bluetoothdatasync.scanner.scanPermissions
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class BroadcastTest {
    private val source = SyncConfig("AA:BB:CC:DD:EE:FF", "https://example.org", "", "v".repeat(32), true)

    @Test fun downloadRefreshIsIndependentOfSavedUploadInterval() {
        assertEquals("FORWARD_INTERVAL_SECONDS", ForwardInterval.key(false))
        assertNotEquals(ForwardInterval.key(false), ForwardInterval.key(true))
        assertEquals(180, ForwardInterval.defaultSeconds(false))
        assertEquals(10, ForwardInterval.defaultSeconds(true))
        assertEquals(7_000L, ForwardInterval.remainingMillis(ForwardInterval.defaultSeconds(true), 3_000L))
    }

    @Test fun separatePermissions() {
        for (sdk in listOf(21, 23, 30, 31, 37)) {
            assertEquals(scanPermissions(sdk), syncPermissions(sdk, false))
            val expected = if (sdk < 31) emptyList() else
                listOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
            assertEquals(expected, syncPermissions(sdk, true))
        }
    }

    @Test fun readUsesOnlyViewerCredentials() {
        for (path in listOf("", "/", "/ingest", "/api/records")) {
            val request = ApiClient.recordsRequest(source.copy(url = source.url + path))
            assertEquals("GET", request.method)
            assertEquals("/api/records", request.url.encodedPath)
            assertEquals(source.mac, request.url.queryParameter("mac"))
            assertEquals("9007199254740991", request.url.queryParameter("before"))
            assertEquals("Bearer ${source.key}", request.header("Authorization"))
            assertNull(request.header("X-LC-Key"))
            assertNull(request.header("X-LC-Id"))
            assertFalse(request.url.toString().contains(source.key))
        }
        assertThrows(IllegalArgumentException::class.java) { ApiClient.request(source, "020106") }
        assertThrows(IllegalArgumentException::class.java) { ApiClient.recordsRequest(source.copy(broadcast = false)) }
        for (url in listOf("http://test.org", "https://user@test.org", "https://test.org/other",
            "https://test.org/?mac=other", "https://test.org/#key")) assertFalse(source.copy(url = url).valid)
        for (key in listOf("", "v".repeat(31), "v".repeat(129), "a b".repeat(16))) {
            assertFalse(source.copy(key = key).valid)
        }
    }

    @Test fun selectsCloudDevicesWithoutLocalScan() {
        val config = source.copy(mac = "")
        assertNull(ApiClient.recordsRequest(config).url.query)
        val json = """{"rows":[],"devices":[{"mac":"${source.mac}","total":2}]}"""
        assertEquals(CloudResult.Devices(listOf(source.mac)), ApiClient.parseRecords(json, config))
        assertEquals(CloudResult.Error(R.string.no_records), ApiClient.parseRecords(json, source))
    }

    @Test fun onlyLatestMatchingRecordIsUsed() {
        val utc = "2026-12-20 15:19:22"
        val first = """{"id":2,"mac":"${source.mac}","data":"05FF3412ABCD","received_at":"$utc"}"""
        val json = """{"rows":[$first,{"id":1,"data":"020106"}],"next":null}"""
        assertEquals(CloudResult.Latest("05ff3412abcd", utc), ApiClient.parseRecords(json, source))
        for (invalid in listOf("{}", "broken", json.replace(source.mac, "01:02:03:04:05:06"),
            json.replace(utc, "invalid"), json.replace("05FF", "a"), json.replace("05FF", "FFZZ"))) {
            assertEquals(CloudResult.Error(R.string.invalid_response), ApiClient.parseRecords(invalid, source))
        }
    }

    @Test fun manufacturerAndServiceFieldsSurvivePaddingAndMetadata() {
        val parsed = BroadcastPayload.parse("02010605ff3412abcd00000309414203160f1803030f1800")!!
        assertEquals("abcd", parsed.manufacturers.getValue(0x1234).toHexString())
        val battery = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
        assertEquals(listOf(battery), parsed.uuids)
        assertEquals("", parsed.services.getValue(battery).toHexString())
        assertEquals(14, parsed.size)
    }

    @Test fun littleEndianServiceUuids() {
        val packet = "062078563412ff" + "1121ffeeddccbbaa99887766554433221100"
        val parsed = BroadcastPayload.parse(packet)!!
        assertTrue(parsed.wideServiceData)
        assertEquals("ff", parsed.services.getValue(UUID.fromString("12345678-0000-1000-8000-00805f9b34fb")).toHexString())
        assertTrue(parsed.services.containsKey(UUID.fromString("00112233-4455-6677-8899-aabbccddeeff")))
        assertEquals(32, BroadcastPayload.parse("1fff3412" + "00".repeat(28))!!.size)
    }

    @Test fun malformedOrAmbiguousPacketsAreNotReplayed() {
        for (hex in listOf("", "a", "00xx", "05ff1234", "02ff01", "02030f", "03200102",
            "03ff010203ff0102", "03160f1803160f18")) assertNull(hex, BroadcastPayload.parse(hex))
        assertEquals(0, BroadcastPayload.parse("02010603094142")!!.size)
    }
}
