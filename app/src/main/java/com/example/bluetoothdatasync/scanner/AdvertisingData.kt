package com.example.bluetoothdatasync.scanner

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

internal sealed interface AdField {
    data class Flags(val bytes: ByteArray) : AdField
    data class LocalName(val name: String, val complete: Boolean) : AdField
    data class Manufacturer(val companyId: Int, val data: ByteArray) : AdField
    data class ServiceList(val bits: Int, val complete: Boolean, val uuids: List<String>) : AdField
    data class ServiceData(val uuid: String, val data: ByteArray) : AdField
    data class TxPower(val dbm: Int) : AdField
    data class Other(val type: Int, val data: ByteArray) : AdField
}

// ScanRecord can include both the advertisement and scan response. Maps lose repeated
// fields (even two different payloads from the same company), so read them in wire order.
internal class AdvertisingData(val fields: List<AdField>, val truncated: Boolean)

internal fun parseAdvertisingData(bytes: ByteArray): AdvertisingData {
    val input = ByteBuffer.wrap(bytes)
    val fields = mutableListOf<AdField>()
    while (input.hasRemaining()) {
        val length = input.get().toInt() and 0xff
        if (length == 0) continue // padding between reports
        if (length > input.remaining()) return AdvertisingData(fields, truncated = true)
        val type = input.get().toInt() and 0xff
        val value = input.slice().order(ByteOrder.LITTLE_ENDIAN)
        value.limit(length - 1)
        fields.add(decodeField(type, value))
        input.position(input.position() + length - 1)
    }
    return AdvertisingData(fields, truncated = false)
}

private fun decodeField(type: Int, value: ByteBuffer): AdField {
    val size = value.remaining()
    when (type) {
        0x01 -> return AdField.Flags(value.rest())
        in 0x02..0x07 -> {
            val width = when (type) { 2, 3 -> 2; 4, 5 -> 4; else -> 16 }
            if (size % width == 0) {
                return AdField.ServiceList(width * 8, type % 2 == 1, List(size / width) { value.uuid(width) })
            }
        }
        0x08, 0x09 -> {
            val name = value.rest().toString(Charsets.UTF_8).trimEnd('\u0000')
                .replace('\n', ' ').replace('\r', ' ')
            return AdField.LocalName(name, complete = type == 0x09)
        }
        0x0a -> if (size == 1) return AdField.TxPower(value.get().toInt())
        0x16, 0x20, 0x21 -> {
            val width = when (type) { 0x16 -> 2; 0x20 -> 4; else -> 16 }
            if (size >= width) return AdField.ServiceData(value.uuid(width), value.rest())
        }
        0xff -> if (size >= 2) {
            return AdField.Manufacturer(value.short.toInt() and 0xffff, value.rest())
        }
    }
    // Unknown or malformed fields still have a known boundary. Keep parsing the next one.
    return AdField.Other(type, value.rest())
}

private fun ByteBuffer.rest() = ByteArray(remaining()).also { get(it) }

private fun ByteBuffer.uuid(width: Int): String = when (width) {
    2 -> "0x%04X".format(short)
    4 -> "0x%08X".format(int)
    else -> {
        val least = long
        UUID(long, least).toString()
    }
}

// Common Bluetooth SIG company identifiers. Always show the numeric ID as well.
internal fun companyName(id: Int): String? = when (id) {
    0x0000 -> "Ericsson AB"
    0x0002 -> "Intel Corp."
    0x0006 -> "Microsoft"
    0x000d -> "Texas Instruments Inc."
    0x000f -> "Broadcom Corporation"
    0x004c -> "Apple, Inc."
    0x0059 -> "Nordic Semiconductor ASA"
    0x0075 -> "Samsung Electronics Co. Ltd."
    0x0087 -> "Garmin International, Inc."
    0x00c4 -> "LG Electronics"
    0x00d7 -> "Qualcomm Technologies, Inc."
    0x00e0 -> "Google"
    0x012d -> "Sony Corporation"
    0x0171 -> "Amazon.com Services LLC"
    0x018e -> "Fitbit, Inc."
    0x027d -> "HUAWEI Technologies Co., Ltd."
    0x038f -> "Xiaomi Inc."
    0x06a8 -> "GD Midea Air-Conditioning Equipment Co., Ltd."
    else -> null
}
