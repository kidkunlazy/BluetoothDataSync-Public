package com.example.bluetoothdatasync.broadcast

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

// ScanRecord.bytes contains length-prefixed AD structures, including the scan response.
internal class BroadcastPayload private constructor() {
    val manufacturers = mutableMapOf<Int, ByteArray>()
    val services = mutableMapOf<UUID, ByteArray>()
    val uuids = mutableListOf<UUID>()
    var size = 0
        private set
    var wideServiceData = false
        private set
    var scanResponseMac: ByteArray? = null
        private set

    val customMac: String?
        get() {
            val data = services[MAC_SERVICE] ?: scanResponseMac ?: return null
            if (data.size != 6) return null
            return StaticRandomMac.parse(data.joinToString(":") { "%02X".format(it) })
        }

    companion object {
        val MAC_SERVICE: UUID = UUID.fromString("6d9699a8-acac-477f-9b5f-89c25bf5ce3a")
        private const val MAC_FIELD_SIZE = 2 + 16 + 6 // length, type, UUID and address

        fun forAdvertising(hex: String, customMac: String?): BroadcastPayload? {
            val payload = parse(hex) ?: return null
            if (customMac == null || payload.size == 0) return payload
            val mac = StaticRandomMac.parse(customMac) ?: return null
            val bytes = mac.split(':').map { it.toInt(16).toByte() }.toByteArray()
            // A relayed report may already contain our field. Replace only a recognized value.
            if (MAC_SERVICE in payload.services) {
                if (payload.customMac == null) return null
                payload.services.remove(MAC_SERVICE)
                payload.size -= MAC_FIELD_SIZE
            }
            payload.wideServiceData = true
            if (payload.size <= 31 && payload.size + MAC_FIELD_SIZE > 31) {
                payload.scanResponseMac = bytes
            } else {
                payload.services[MAC_SERVICE] = bytes
                payload.size += MAC_FIELD_SIZE
            }
            return payload
        }

        fun parse(hex: String): BroadcastPayload? {
            if (hex.length !in 2..3300 || hex.length % 2 != 0) return null
            val bytes = ByteArray(hex.length / 2)
            for (i in bytes.indices) {
                val high = hex[2 * i].digitToIntOrNull(16) ?: return null
                val low = hex[2 * i + 1].digitToIntOrNull(16) ?: return null
                bytes[i] = (high * 16 + low).toByte()
            }
            return parse(bytes)
        }

        fun parse(bytes: ByteArray): BroadcastPayload? {
            if (bytes.size !in 1..1650) return null
            val payload = BroadcastPayload()
            val input = ByteBuffer.wrap(bytes)
            while (input.hasRemaining()) {
                val length = input.get().toInt() and 0xff
                if (length == 0) continue // padding between or after reports
                if (length > input.remaining()) return null
                val type = input.get().toInt() and 0xff
                val field = input.slice().order(ByteOrder.LITTLE_ENDIAN)
                field.limit(length - 1)
                input.position(input.position() + length - 1)
                when (type) {
                    0xff -> {
                        if (field.remaining() < 2) return null
                        val id = field.short.toInt() and 0xffff
                        if (payload.manufacturers.put(id, field.rest()) != null) return null
                    }
                    0x16, 0x20, 0x21 -> {
                        val width = when (type) { 0x16 -> 2; 0x20 -> 4; else -> 16 }
                        if (field.remaining() < width) return null
                        val uuid = field.uuid(width)
                        if (payload.services.put(uuid, field.rest()) != null) return null
                        if (width > 2) payload.wideServiceData = true
                    }
                    in 0x02..0x07 -> {
                        val width = when (type) { 2, 3 -> 2; 4, 5 -> 4; else -> 16 }
                        if (!field.hasRemaining() || field.remaining() % width != 0) return null
                        while (field.hasRemaining()) payload.uuids.add(field.uuid(width))
                    }
                    else -> continue // Android manages flags, name and power independently.
                }
                payload.size += length + 1
            }
            return payload
        }

        private fun ByteBuffer.rest() = ByteArray(remaining()).also { get(it) }

        private fun ByteBuffer.uuid(width: Int): UUID {
            if (width == 16) {
                val least = long
                return UUID(long, least)
            }
            val id = if (width == 2) short.toLong() and 0xffff else int.toLong() and 0xffffffffL
            return UUID((id shl 32) or 0x1000L, 0x800000805f9b34fbUL.toLong())
        }
    }
}
