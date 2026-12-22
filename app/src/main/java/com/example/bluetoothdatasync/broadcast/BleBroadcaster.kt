package com.example.bluetoothdatasync.broadcast

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import androidx.annotation.RequiresApi
import com.example.bluetoothdatasync.R
import com.example.bluetoothdatasync.scanner.hasPermission
import com.example.bluetoothdatasync.scanner.scanPermissions

@SuppressLint("InlinedApi")
fun syncPermissions(sdk: Int, broadcast: Boolean) = when {
    !broadcast -> scanPermissions(sdk)
    sdk >= 31 -> listOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
    else -> emptyList()
}

@SuppressLint("MissingPermission")
class BleBroadcaster(private val context: Context) {
    private val adapter get() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    private val handler = Handler(Looper.getMainLooper())
    private var cancel: (() -> Unit)? = null
    private var generation = 0
    private var activeData: Pair<String, String?>? = null

    fun unavailableReason(): Int? {
        if (!syncPermissions(Build.VERSION.SDK_INT, true).all(context::hasPermission)) return R.string.advertise_permission
        val bluetooth = adapter ?: return R.string.advertise_unavailable
        return try {
            when {
                !bluetooth.isEnabled -> R.string.result_bluetooth_off
                bluetooth.bluetoothLeAdvertiser == null -> R.string.advertise_unavailable
                else -> null
            }
        } catch (_: SecurityException) {
            R.string.advertise_permission
        }
    }

    fun start(hex: String, customMac: String?, result: (Int, String?) -> Unit) {
        unavailableReason()?.let {
            stop()
            return result(it, null)
        }
        val request = hex to customMac
        if (request == activeData) return result(R.string.broadcast_success, null)
        stop()
        val payload = BroadcastPayload.forAdvertising(hex, customMac)
            ?: return result(R.string.advertise_invalid, null)
        if (payload.size == 0) return result(R.string.advertise_empty, null)
        if (payload.wideServiceData && Build.VERSION.SDK_INT < 26) {
            return result(R.string.advertise_unavailable, null)
        }

        val attempt = generation
        fun complete(status: Int, arg: String? = null) {
            if (generation != attempt || activeData != null) return
            handler.removeCallbacksAndMessages(null)
            if (status == R.string.broadcast_success) activeData = request else stop()
            result(status, arg)
        }

        try {
            val bluetooth = adapter ?: return result(R.string.advertise_unavailable, null)
            val advertiser = bluetooth.bluetoothLeAdvertiser ?: return result(R.string.advertise_unavailable, null)
            val data = AdvertiseData.Builder().apply {
                payload.manufacturers.forEach { (id, bytes) -> addManufacturerData(id, bytes) }
                payload.services.forEach { (uuid, bytes) -> addServiceData(ParcelUuid(uuid), bytes) }
                payload.uuids.forEach { addServiceUuid(ParcelUuid(it)) }
            }.build()
            handler.postDelayed({ complete(R.string.advertise_timeout) }, 10_000L)
            if (payload.size <= 31) {
                val callback = object : AdvertiseCallback() {
                    override fun onStartSuccess(settingsInEffect: AdvertiseSettings) =
                        complete(R.string.broadcast_success)

                    override fun onStartFailure(errorCode: Int) =
                        complete(R.string.advertise_error, errorCode.toString())
                }
                cancel = { advertiser.stopAdvertising(callback) }
                val settings = AdvertiseSettings.Builder().setConnectable(false)
                    .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED).build()
                val response = payload.scanResponseMac?.let {
                    AdvertiseData.Builder().addServiceData(ParcelUuid(BroadcastPayload.MAC_SERVICE), it).build()
                }
                advertiser.startAdvertising(settings, data, response, callback)
            } else if (Build.VERSION.SDK_INT >= 26 && bluetooth.isLeExtendedAdvertisingSupported &&
                payload.size <= bluetooth.leMaximumAdvertisingDataLength) {
                startExtended(advertiser, data, ::complete)
            } else {
                complete(R.string.advertise_size)
            }
        } catch (_: SecurityException) {
            complete(R.string.advertise_permission)
        } catch (_: IllegalStateException) {
            complete(R.string.result_bluetooth_off)
        } catch (_: IllegalArgumentException) {
            complete(R.string.advertise_invalid)
        }
    }

    @RequiresApi(26)
    private fun startExtended(advertiser: BluetoothLeAdvertiser, data: AdvertiseData, result: (Int, String?) -> Unit) {
        val callback = object : AdvertisingSetCallback() {
            override fun onAdvertisingSetStarted(set: AdvertisingSet?, txPower: Int, status: Int) {
                if (status == ADVERTISE_SUCCESS) result(R.string.broadcast_success, null)
                else result(R.string.advertise_error, status.toString())
            }
        }
        cancel = { advertiser.stopAdvertisingSet(callback) }
        val params = AdvertisingSetParameters.Builder().setLegacyMode(false)
            .setConnectable(false).setScannable(false).build()
        advertiser.startAdvertisingSet(params, data, null, null, null, callback)
    }

    fun stop() {
        generation++
        handler.removeCallbacksAndMessages(null)
        activeData = null
        val stop = cancel
        cancel = null
        try {
            stop?.invoke()
        } catch (_: SecurityException) {
            // Nearby devices permission was revoked.
        } catch (_: IllegalStateException) {
            // Bluetooth was switched off.
        }
    }
}
