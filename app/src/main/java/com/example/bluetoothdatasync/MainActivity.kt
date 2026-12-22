package com.example.bluetoothdatasync

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.Menu
import android.view.MenuItem
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.example.bluetoothdatasync.api.ApiClient
import com.example.bluetoothdatasync.api.CloudResult
import com.example.bluetoothdatasync.broadcast.BleBroadcaster
import com.example.bluetoothdatasync.broadcast.syncPermissions
import com.example.bluetoothdatasync.databinding.ActivityMainBinding
import com.example.bluetoothdatasync.manager.ConfigurationManager
import com.example.bluetoothdatasync.manager.ServiceStateManager
import com.example.bluetoothdatasync.manager.SyncConfig
import com.example.bluetoothdatasync.manager.SyncState
import com.example.bluetoothdatasync.manager.normalizeMac
import com.example.bluetoothdatasync.manager.normalizePayload
import com.example.bluetoothdatasync.manager.resultFor
import com.example.bluetoothdatasync.manager.resultText
import com.example.bluetoothdatasync.manager.toHexString
import com.example.bluetoothdatasync.scanner.BluetoothScanner
import com.example.bluetoothdatasync.scanner.hasPermission
import okhttp3.Call
import java.text.DateFormat
import java.util.Date

class MainActivity : AppCompatActivity() {
    private lateinit var ui: ActivityMainBinding
    private val configs by lazy { ConfigurationManager(this) }
    private val scanner by lazy { BluetoothScanner(this) }
    private var broadcast = false
    private var picker: android.app.Dialog? = null
    private var sending: Call? = null
    private var picking = false
    private var previewMac: String? = null
    private var previewData: String? = null

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (syncPermissions(Build.VERSION.SDK_INT, broadcast).all(::hasPermission)) {
            proceed()
        } else {
            showProblem(permissionError(), appSettings())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showScreen { parent ->
            ui = ActivityMainBinding.inflate(layoutInflater, parent, false)
            ui.root
        }
        title = getString(R.string.app_name)
        picking = savedInstanceState?.getBoolean("picking") ?: false
        displayConfig(configs.load())
        with(ui) {
            scanButton.setOnClickListener {
                if (broadcast) readConfig(devicesOnly = true)?.let(::chooseSource)
                else requestAccess(true)
            }
            startButton.setOnClickListener {
                if (ServiceStateManager.state.value?.running == true) {
                    stopService(Intent(this@MainActivity, BluetoothSyncService::class.java))
                } else if (readConfig() != null) {
                    requestAccess(false)
                }
            }
            manualButton.setOnClickListener { readConfig()?.let(::manualSend) }
            batteryButton.setOnClickListener { showProblem(R.string.battery_help, appSettings()) }
        }
        ServiceStateManager.state.observe(this) { if (sending == null) render(it) }
    }

    private fun displayConfig(config: SyncConfig) = with(ui) {
        broadcast = config.broadcast
        // The cloud picker needs the receiver URL and VIEW_KEY first.
        form.removeView(deviceSection)
        form.addView(deviceSection, if (broadcast) form.indexOfChild(startButton) else 0)
        targetLabel.setText(if (broadcast) R.string.source_device else R.string.target_device)
        scanButton.setText(if (broadcast) R.string.cloud_devices else R.string.scan_nearby)
        endpointLabel.setText(if (broadcast) R.string.broadcast_mode else R.string.endpoint)
        urlLayout.hint = getString(if (broadcast) R.string.receiver_url else R.string.api_url_hint)
        keyLayout.hint = getString(if (broadcast) R.string.view_key else R.string.app_key_hint)
        appIdLayout.isVisible = !broadcast
        manualButton.isVisible = !broadcast
        apiHelp.setText(if (broadcast) R.string.cloud_help else R.string.api_help)
        rawLabel.setText(if (broadcast) R.string.cloud_raw else R.string.last_raw_data_label)
        macAddressInput.setText(config.mac)
        apiUrlInput.setText(config.url)
        appIdInput.setText(config.appId)
        appKeyInput.transformationMethod = PasswordTransformationMethod.getInstance()
        appKeyInput.setText(config.key)
        listOf(macAddressInput, apiUrlInput, appKeyInput, appIdInput).forEach { it.error = null }
    }

    override fun onResume() {
        super.onResume()
        if (broadcast != configs.broadcast) {
            displayConfig(configs.load())
            render(ServiceStateManager.state.value ?: SyncState())
        }
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        // The OS can restore text from the old mode after returning from Settings.
        if (savedInstanceState.getBoolean("broadcast") != broadcast) {
            displayConfig(configs.load())
            render(ServiceStateManager.state.value ?: SyncState())
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("picking", picking)
        outState.putBoolean("broadcast", broadcast)
        super.onSaveInstanceState(outState)
    }

    private fun requestAccess(forPicker: Boolean) {
        picking = forPicker
        val needed = syncPermissions(Build.VERSION.SDK_INT, broadcast).toMutableList()
        if (!picking && Build.VERSION.SDK_INT >= 33) needed.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = needed.filterNot(::hasPermission)
        if (missing.isEmpty()) proceed() else permissions.launch(missing.toTypedArray())
    }

    private fun permissionError() = if (broadcast) R.string.advertise_permission else R.string.permission_missing

    private fun proceed() {
        val problem = if (broadcast) BleBroadcaster(this).unavailableReason() else scanner.unavailableReason()
        if (problem != null) {
            val settings = when (problem) {
                R.string.location_off -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                R.string.result_bluetooth_off -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                else -> appSettings()
            }
            showProblem(problem, settings)
        } else if (picking) {
            picker = showDevicePicker(scanner) { record ->
                ui.macAddressInput.setText(record.mac)
                previewMac = record.mac
                previewData = record.bytes.takeIf { it.isNotEmpty() }?.toHexString()
                ui.rawDataTextView.text = previewData ?: getString(R.string.no_advertisement)
            }
        } else {
            val config = readConfig() ?: return
            configs.save(config)
            try {
                ContextCompat.startForegroundService(this, Intent(this, BluetoothSyncService::class.java))
            } catch (_: IllegalStateException) {
                toast(getString(R.string.start_failed))
            } catch (_: SecurityException) {
                showProblem(permissionError(), appSettings())
            }
        }
    }

    private fun readConfig(devicesOnly: Boolean = false): SyncConfig? = with(ui) {
        val mac = if (devicesOnly) "" else normalizeMac(macAddressInput.text.toString())
        val config = SyncConfig(mac, apiUrlInput.text.toString().trim(),
            appIdInput.text.toString().trim(), appKeyInput.text.toString().trim(), broadcast)
        when {
            !devicesOnly && !config.validMac -> macAddressInput.error = getString(R.string.invalid_mac)
            !config.validUrl -> apiUrlInput.error = getString(if (broadcast) R.string.invalid_receiver else R.string.invalid_url)
            broadcast && !config.validHeaders -> appKeyInput.error = getString(R.string.bad_view_key)
            !config.validHeaders -> toast(getString(R.string.invalid_headers))
            else -> {
                if (!devicesOnly) macAddressInput.setText(config.mac)
                return config
            }
        }
        null
    }

    private fun chooseSource(config: SyncConfig) {
        sending = ApiClient.fetch(config) { response ->
            sending = null
            render(ServiceStateManager.state.value ?: SyncState())
            when (response) {
                is CloudResult.Devices -> {
                    if (response.macs.isEmpty()) toast(getString(R.string.no_records))
                    else picker = AlertDialog.Builder(this).setTitle(R.string.cloud_devices)
                        .setItems(response.macs.toTypedArray()) { _, index ->
                            ui.macAddressInput.setText(response.macs[index])
                        }.setNegativeButton(R.string.cancel, null).show()
                }
                is CloudResult.Error -> toast(resultText(response.message, response.arg))
                is CloudResult.Latest -> toast(getString(R.string.invalid_response))
            }
        }
        render(SyncState(status = R.string.status_fetching, broadcast = true))
    }

    private fun manualSend(config: SyncConfig) {
        val input = EditText(this).apply {
            hint = getString(R.string.hex_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            maxLines = 6
            if (config.mac == previewMac) setText(previewData)
        }
        val dialog = AlertDialog.Builder(this).setTitle(R.string.manual_send)
            .setMessage(config.mac).setView(input)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.send_once, null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val data = normalizePayload(input.text.toString())
            if (data == null) {
                input.error = getString(R.string.hex_hint)
                return@setOnClickListener
            }
            dialog.dismiss()
            configs.save(config)
            render(SyncState(status = R.string.status_sending, data = data))
            ui.startButton.isEnabled = false
            sending = ApiClient.send(config, data) { code ->
                sending = null
                ServiceStateManager.state.value = SyncState(result = resultFor(code), arg = code?.toString(), data = data)
            }
        }
    }

    private fun render(current: SyncState) = with(ui) {
        val state = if (current.broadcast == broadcast) current else SyncState(broadcast = broadcast)
        val editable = !state.running && sending == null
        listOf(macAddressInput, appIdInput, appKeyInput, apiUrlInput, scanButton, manualButton)
            .forEach { it.isEnabled = editable }
        startButton.isEnabled = sending == null
        if (broadcast) scanButton.setText(if (sending == null) R.string.cloud_devices else R.string.status_fetching)
        startButton.setText(when {
            broadcast && state.running -> R.string.stop_broadcast
            broadcast -> R.string.start_broadcast
            state.running -> R.string.stop_service
            else -> R.string.start_service
        })
        statusTextView.setText(if (broadcast && !state.running) R.string.broadcast_stopped else state.status)
        lastResultTextView.text = getString(R.string.last_result_label, resultText(state.result, state.arg))
        val time = if (state.nextScan == 0L) getString(R.string.next_scan_none)
            else DateFormat.getTimeInstance().format(Date(state.nextScan))
        nextScanTextView.text = getString(if (broadcast) R.string.next_download else R.string.next_scan_time_label, time)
        rawDataTextView.text = state.data ?: getString(R.string.raw_data_none)
    }

    private fun appSettings() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))

    private fun showProblem(message: Int, settings: Intent) {
        AlertDialog.Builder(this).setMessage(message).setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.go_to_settings) { _, _ ->
                try {
                    startActivity(settings)
                } catch (_: ActivityNotFoundException) {
                    startActivity(appSettings())
                }
            }.show()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    override fun onStop() {
        if (broadcast && sending != null) {
            sending?.cancel()
            sending = null
            render(ServiceStateManager.state.value ?: SyncState())
        }
        picker?.dismiss()
        picker = null
        scanner.stop()
        super.onStop()
    }

    override fun onDestroy() {
        sending?.cancel()
        super.onDestroy()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId != R.id.action_settings) return super.onOptionsItemSelected(item)
        if (sending != null) {
            toast(getString(R.string.mode_locked))
            return true
        }
        startActivity(Intent(this, SettingsActivity::class.java))
        return true
    }
}
