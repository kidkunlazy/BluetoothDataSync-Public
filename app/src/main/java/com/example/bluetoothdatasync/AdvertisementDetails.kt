package com.example.bluetoothdatasync

import android.bluetooth.BluetoothDevice
import android.content.Context
import android.text.SpannableStringBuilder
import android.text.style.TypefaceSpan
import androidx.core.text.bold
import androidx.core.text.inSpans
import com.example.bluetoothdatasync.broadcast.BroadcastPayload
import com.example.bluetoothdatasync.scanner.AdField
import com.example.bluetoothdatasync.scanner.Advertisement
import com.example.bluetoothdatasync.scanner.companyName
import com.example.bluetoothdatasync.scanner.parseAdvertisingData

internal fun flagDescriptions(bits: Int) = buildList {
    if (bits and 0x01 != 0) add(R.string.flag_limited)
    if (bits and 0x02 != 0) add(R.string.flag_general)
    if (bits and 0x04 != 0) add(R.string.flag_no_classic)
    if (bits and 0x08 != 0) add(R.string.flag_controller)
    if (bits and 0x10 != 0) add(R.string.flag_host)
}

internal fun Context.advertisementDetails(record: Advertisement) = SpannableStringBuilder().apply {
    fun label(text: String) {
        if (isNotEmpty()) append("\n\n")
        bold { append(text) }
        append("\n")
    }

    fun code(text: String) {
        inSpans(TypefaceSpan("monospace")) { append(text.ifEmpty { "—" }) }
    }

    fun payload(data: ByteArray) {
        if (data.isNotEmpty()) {
            append("\n")
            code(data.displayHex())
        }
    }

    label(getString(R.string.advertiser_address))
    code(record.mac)
    append("  ·  ").append(getString(R.string.signal_dbm, record.rssi))
    BroadcastPayload.parse(record.bytes)?.customMac?.let {
        label(getString(R.string.custom_mac_label))
        code(it)
    }

    label(getString(R.string.device_type))
    append(getString(when (record.deviceType) {
        BluetoothDevice.DEVICE_TYPE_LE -> R.string.type_le
        BluetoothDevice.DEVICE_TYPE_CLASSIC -> R.string.type_classic
        BluetoothDevice.DEVICE_TYPE_DUAL -> R.string.type_dual
        else -> R.string.type_unknown
    }))
    label(getString(R.string.advertising_type))
    append(getString(if (record.isLegacy) R.string.adv_legacy else R.string.adv_extended))

    val packet = parseAdvertisingData(record.bytes)
    for (field in packet.fields) {
        when (field) {
            is AdField.Flags -> {
                label(getString(R.string.adv_flags))
                val bits = field.bytes.firstOrNull()?.toInt() ?: 0
                code("0x" + field.bytes.displayHex().ifEmpty { "00" })
                for (description in flagDescriptions(bits)) append("\n").append(getString(description))
            }
            is AdField.LocalName -> {
                label(getString(if (field.complete) R.string.complete_local_name else R.string.short_local_name))
                append(field.name.ifBlank { "—" })
            }
            is AdField.Manufacturer -> {
                label(getString(R.string.manufacturer_data))
                companyName(field.companyId)?.let { append(it).append("  ") }
                code("0x%04X".format(field.companyId))
                payload(field.data)
            }
            is AdField.ServiceList -> {
                val title = if (field.complete) R.string.complete_uuids else R.string.incomplete_uuids
                label(getString(title, field.bits))
                code(field.uuids.joinToString())
            }
            is AdField.ServiceData -> {
                label(getString(R.string.service_data))
                code(field.uuid)
                payload(field.data)
            }
            is AdField.TxPower -> {
                label(getString(R.string.tx_power))
                append(getString(R.string.signal_dbm, field.dbm))
            }
            is AdField.Other -> {
                label(getString(R.string.other_ad_field, "0x%02X".format(field.type)))
                code(field.data.displayHex())
            }
        }
    }

    if (record.isTruncated || packet.truncated) {
        append("\n\n").append(getString(R.string.truncated_packet))
    }
    if (record.bytes.isEmpty()) {
        append("\n\n").append(getString(R.string.no_advertisement))
    } else {
        label(getString(R.string.raw_packet, record.bytes.size))
        code(record.bytes.displayHex())
    }
}
