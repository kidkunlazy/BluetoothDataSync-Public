package com.example.bluetoothdatasync.broadcast

import com.example.bluetoothdatasync.manager.normalizeMac
import java.security.SecureRandom

/** BLE Core, Vol 6, Part B, §1.3.2.1. Addresses are displayed most significant byte first. */
internal object StaticRandomMac {
    private val random = SecureRandom()
    private val format = Regex("[C-F][0-9A-F](:[0-9A-F]{2}){5}")

    fun parse(input: String): String? {
        if (input.any { it.code > 127 } || (':' in input && '-' in input)) return null
        return normalizeMac(input).takeIf {
            format.matches(it) && it != "C0:00:00:00:00:00" && it != "FF:FF:FF:FF:FF:FF"
        }
    }

    fun generate(): String {
        val bytes = ByteArray(6)
        while (true) {
            random.nextBytes(bytes)
            bytes[0] = (bytes[0].toInt() or 0xC0).toByte()
            parse(bytes.joinToString(":") { "%02X".format(it) })?.let { return it }
        }
    }
}
