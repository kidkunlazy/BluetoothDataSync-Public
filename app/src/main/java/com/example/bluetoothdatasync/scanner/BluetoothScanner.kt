package com.example.bluetoothdatasync.scanner

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.example.bluetoothdatasync.R

@SuppressLint("InlinedApi") // sdk is Build.VERSION.SDK_INT, passed in for unit tests.
fun scanPermissions(sdk: Int) = when {
    sdk >= 31 -> listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    sdk >= 23 -> listOf(Manifest.permission.ACCESS_FINE_LOCATION)
    else -> emptyList()
}

fun Context.hasPermission(permission: String) =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

data class Advertisement(
    val mac: String,
    val name: String?,
    val rssi: Int,
    val bytes: ByteArray,
    val deviceType: Int = BluetoothDevice.DEVICE_TYPE_UNKNOWN,
    val isLegacy: Boolean = true,
    val isTruncated: Boolean = false
)

@SuppressLint("MissingPermission")
class BluetoothScanner(private val context: Context) {
    companion object {
        const val DISCOVERY_MS = 15_000L
    }

    private val handler = Handler(Looper.getMainLooper())
    private var active: ScanCallback? = null
    private var scanner: BluetoothLeScanner? = null

    fun unavailableReason(): Int? {
        if (!scanPermissions(Build.VERSION.SDK_INT).all(context::hasPermission)) return R.string.permission_missing
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            ?: return R.string.ble_unavailable
        try {
            if (!adapter.isEnabled) return R.string.result_bluetooth_off
        } catch (_: SecurityException) {
            return R.string.permission_missing
        }
        if (Build.VERSION.SDK_INT in 23..30) {
            val location = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            if (!LocationManagerCompat.isLocationEnabled(location)) return R.string.location_off
        }
        return null
    }

    // A null target is an interactive scan. A targeted scan ends on its first usable record.
    fun start(target: String?, found: (Advertisement) -> Unit, ended: (Int, String?) -> Unit) {
        stop()
        unavailableReason()?.let { return ended(it, null) }
        val callback = object : ScanCallback() {
            // Device type requires a Bluetooth service call. Query once per device per scan.
            private val deviceTypes = mutableMapOf<String, Int>()

            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (active !== this) return
                val record = result.scanRecord
                val bytes = record?.bytes?.takeIf { it.size <= 1650 } ?: byteArrayOf()
                val mac = result.device.address ?: return
                if (target != null) {
                    if (bytes.isEmpty() || !target.equals(mac, ignoreCase = true)) return
                    stop()
                    found(Advertisement(mac, record?.deviceName, result.rssi, bytes))
                    return
                }
                val deviceType = deviceTypes.getOrPut(mac) {
                    try {
                        result.device.type
                    } catch (_: SecurityException) {
                        BluetoothDevice.DEVICE_TYPE_UNKNOWN
                    }
                }
                found(Advertisement(
                    mac, record?.deviceName, result.rssi, bytes, deviceType,
                    isLegacy = Build.VERSION.SDK_INT < 26 || result.isLegacy,
                    isTruncated = Build.VERSION.SDK_INT >= 26 && result.dataStatus == ScanResult.DATA_TRUNCATED
                ))
            }

            override fun onScanFailed(errorCode: Int) {
                if (active !== this) return
                stop()
                ended(R.string.result_scan_error, errorCode.toString())
            }
        }

        try {
            // Obtain a fresh scanner after the adapter has been toggled.
            val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager)
                .adapter ?: return ended(R.string.ble_unavailable, null)
            val ble = adapter.bluetoothLeScanner ?: return ended(R.string.ble_unavailable, null)
            val filters = target?.let { listOf(ScanFilter.Builder().setDeviceAddress(it).build()) }
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).apply {
                if (Build.VERSION.SDK_INT >= 26 && adapter.isLeExtendedAdvertisingSupported) setLegacy(false)
            }.build()
            active = callback
            scanner = ble
            ble.startScan(filters, settings, callback)
            handler.postDelayed({
                if (active === callback) {
                    stop()
                    ended(R.string.result_scan_timeout, null)
                }
            }, if (target == null) DISCOVERY_MS else 60000L)
        } catch (_: SecurityException) {
            stop()
            ended(R.string.permission_missing, null)
        } catch (_: IllegalStateException) {
            stop()
            ended(R.string.result_bluetooth_off, null)
        }
    }

    fun stop() {
        val callback = active ?: return
        active = null
        handler.removeCallbacksAndMessages(null)
        try {
            scanner?.stopScan(callback)
        } catch (_: SecurityException) {
            // Permission revoked during the scan.
        } catch (_: IllegalStateException) {
            // The adapter was turned off.
        }
        scanner = null
    }
}
