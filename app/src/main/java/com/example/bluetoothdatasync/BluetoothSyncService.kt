package com.example.bluetoothdatasync

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.example.bluetoothdatasync.api.ApiClient
import com.example.bluetoothdatasync.api.CloudResult
import com.example.bluetoothdatasync.broadcast.BleBroadcaster
import com.example.bluetoothdatasync.broadcast.syncPermissions
import com.example.bluetoothdatasync.manager.ConfigurationManager
import com.example.bluetoothdatasync.manager.ForwardInterval
import com.example.bluetoothdatasync.manager.ServiceStateManager
import com.example.bluetoothdatasync.manager.SyncConfig
import com.example.bluetoothdatasync.manager.SyncState
import com.example.bluetoothdatasync.manager.resultFor
import com.example.bluetoothdatasync.manager.toHexString
import com.example.bluetoothdatasync.notification.NotificationHandler
import com.example.bluetoothdatasync.scanner.BluetoothScanner
import com.example.bluetoothdatasync.scanner.hasPermission
import okhttp3.Call

class BluetoothSyncService : Service() {
    companion object {
        const val STOP = "com.example.bluetoothdatasync.STOP"
        private const val WAKE = "com.example.bluetoothdatasync.WAKE"
    }

    private val scanner by lazy { BluetoothScanner(this) }
    private val broadcaster by lazy { BleBroadcaster(this) }
    private val settings by lazy { ConfigurationManager(this) }
    private lateinit var stopObserving: () -> Unit
    private var waitingSince = 0L
    private val notifications by lazy { NotificationHandler(this) }
    private val alarms by lazy { getSystemService(ALARM_SERVICE) as AlarmManager }
    private val wakeLock by lazy {
        (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BluetoothSync:scan")
    }
    private val wakeIntent by lazy {
        PendingIntent.getBroadcast(this, 1, Intent(WAKE).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
    private val handler = Handler(Looper.getMainLooper())
    private val timer = Runnable { if (state.nextScan != 0L) runRound() }
    private val bluetoothState = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!state.running || !state.broadcast) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    cancelWork()
                    schedule(R.string.result_bluetooth_off, null)
                }
                BluetoothAdapter.STATE_ON -> if (state.result == R.string.result_bluetooth_off &&
                    state.nextScan != 0L) runRound()
            }
        }
    }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == WAKE && SystemClock.elapsedRealtime() >= due) timer.run()
        }
    }
    private var due = 0L
    private var call: Call? = null
    private lateinit var config: SyncConfig
    private var state = SyncState()

    override fun onCreate() {
        super.onCreate()
        ContextCompat.registerReceiver(this, receiver, IntentFilter(WAKE), ContextCompat.RECEIVER_NOT_EXPORTED)
        // The protected adapter state broadcast can originate in the Bluetooth system app.
        ContextCompat.registerReceiver(this, bluetoothState, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED)
        notifications.createNotificationChannel()
        stopObserving = settings.observeInterval {
            if (state.nextScan != 0L) scheduleFromLastRound(state)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) return finishService()
        // A sticky restart has a null Intent. Restore the last user-started configuration.
        config = settings.load()
        cancelWork()
        state = SyncState(status = R.string.status_enabled, broadcast = config.broadcast)
        if (!config.valid) return finishService(R.string.start_failed)
        val permissionError = if (config.broadcast) R.string.advertise_permission else R.string.permission_missing
        if (!syncPermissions(Build.VERSION.SDK_INT, config.broadcast).all(::hasPermission)) {
            return finishService(permissionError)
        }
        val notification = notifications.buildNotification(state)
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                // Android 10 and 11 treat BLE scans as foreground location access.
                val type = if (!config.broadcast && Build.VERSION.SDK_INT <= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                    else ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                startForeground(NotificationHandler.NOTIFICATION_ID, notification, type)
            } else {
                startForeground(NotificationHandler.NOTIFICATION_ID, notification)
            }
        } catch (_: SecurityException) {
            return finishService(permissionError)
        } catch (_: IllegalStateException) {
            return finishService(R.string.start_failed)
        }
        runRound()
        return START_STICKY
    }

    private fun runRound() {
        handler.removeCallbacks(timer)
        alarms.cancel(wakeIntent)
        wakeLock.acquire(100_000L)
        if (config.broadcast) {
            publish(state.copy(status = R.string.status_fetching, nextScan = 0))
            broadcaster.unavailableReason()?.let { return schedule(it, null) }
            call = ApiClient.fetch(config) { response ->
                call = null
                when (response) {
                    is CloudResult.Latest -> {
                        publish(state.copy(status = R.string.status_starting_advertise, data = response.data))
                        broadcaster.start(response.data, settings.activeBroadcastMac) { result, arg ->
                            schedule(result, if (result == R.string.broadcast_success) response.receivedUtc else arg)
                        }
                    }
                    is CloudResult.Error -> schedule(response.message, response.arg)
                    is CloudResult.Devices -> schedule(R.string.invalid_response, null)
                }
            }
            return
        }
        publish(state.copy(status = R.string.status_scanning, nextScan = 0))
        scanner.start(config.mac, { record ->
            val data = record.bytes.toHexString()
            publish(state.copy(status = R.string.status_sending, data = data))
            call = ApiClient.send(config, data) { code ->
                call = null
                schedule(resultFor(code), code?.toString())
            }
        }, ::schedule)
    }

    private fun schedule(result: Int, arg: String?) {
        if (wakeLock.isHeld) wakeLock.release()
        if (result == R.string.permission_missing || result == R.string.advertise_permission) {
            finishService(result)
            return
        }
        waitingSince = SystemClock.elapsedRealtime()
        val status = when {
            !config.broadcast -> R.string.status_waiting
            result == R.string.broadcast_success -> R.string.status_advertising
            else -> {
                broadcaster.stop()
                R.string.status_retry
            }
        }
        scheduleFromLastRound(state.copy(status = status, result = result, arg = arg))
    }

    private fun scheduleFromLastRound(waiting: SyncState) {
        handler.removeCallbacks(timer)
        alarms.cancel(wakeIntent)
        val now = SystemClock.elapsedRealtime()
        val delay = ForwardInterval.remainingMillis(settings.intervalSeconds(config.broadcast), now - waitingSince)
        due = now + delay
        publish(waiting.copy(nextScan = System.currentTimeMillis() + delay))
        // The handler keeps cadence while awake. An inexact wakeup covers device sleep.
        handler.postDelayed(timer, delay)
        if (delay == 0L) return
        if (Build.VERSION.SDK_INT >= 23) {
            alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, due, wakeIntent)
        } else {
            alarms.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, due, wakeIntent)
        }
    }

    private fun publish(value: SyncState) {
        state = value
        ServiceStateManager.state.value = value
        if (value.running) notifications.updateNotification(notifications.buildNotification(value))
    }

    private fun cancelWork() {
        handler.removeCallbacks(timer)
        alarms.cancel(wakeIntent)
        scanner.stop()
        broadcaster.stop()
        call?.cancel()
        call = null
        if (wakeLock.isHeld) wakeLock.release()
    }

    private fun finishService(result: Int = state.result): Int {
        cancelWork()
        publish(state.copy(status = R.string.status_stopped, result = result, nextScan = 0,
            arg = if (result == state.result) state.arg else null))
        stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopObserving()
        cancelWork()
        unregisterReceiver(receiver)
        unregisterReceiver(bluetoothState)
        publish(state.copy(status = R.string.status_stopped, nextScan = 0))
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
