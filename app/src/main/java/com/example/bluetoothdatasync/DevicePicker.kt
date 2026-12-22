package com.example.bluetoothdatasync

import android.app.Dialog
import android.graphics.Rect
import android.os.CountDownTimer
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.example.bluetoothdatasync.databinding.DevicePickerBinding
import com.example.bluetoothdatasync.databinding.DeviceRowBinding
import com.example.bluetoothdatasync.manager.resultText
import com.example.bluetoothdatasync.scanner.Advertisement
import com.example.bluetoothdatasync.scanner.BluetoothScanner
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal fun ByteArray.displayHex(limit: Int = size) = joinToString(
    separator = " ", limit = limit, truncated = "…"
) { "%02X".format(it) }

private fun Advertisement.displayName(fallback: String) =
    name?.replace('\n', ' ')?.replace('\r', ' ')?.trim()?.takeIf { it.isNotEmpty() } ?: fallback

// Preserve the latest usable packet and device name when a subsequent report omits them.
internal fun Advertisement.mergeWith(previous: Advertisement?): Advertisement {
    if (previous == null) return this
    val latest = if (bytes.isEmpty()) previous.copy(rssi = rssi) else this
    return latest.copy(name = name?.takeIf { it.isNotBlank() } ?: previous.name)
}

private class DeviceAdapter(
    val select: (Advertisement) -> Unit,
    val showPacket: (Advertisement) -> Unit
) : RecyclerView.Adapter<DeviceAdapter.Row>() {
    class Row(val ui: DeviceRowBinding) : RecyclerView.ViewHolder(ui.root)

    private val rows = mutableListOf<Advertisement>()
    private val positions = mutableMapOf<String, Int>()

    fun clear() {
        val count = rows.size
        rows.clear()
        positions.clear()
        notifyItemRangeRemoved(0, count)
    }

    // Keep the order stable while signals change. Only rebind rows with new reports.
    fun update(record: Advertisement) {
        val index = positions[record.mac]
        if (index == null) {
            positions[record.mac] = rows.size
            rows.add(record)
            notifyItemInserted(rows.lastIndex)
        } else {
            rows[index] = record.mergeWith(rows[index])
            notifyItemChanged(index)
        }
    }

    override fun getItemCount() = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Row(DeviceRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Row, position: Int) = with(holder.ui) {
        val context = root.context
        val record = rows[position]
        name.text = record.displayName(context.getString(R.string.unnamed))
        mac.text = record.mac
        signal.text = context.getString(R.string.signal_dbm, record.rssi)
        val level = when {
            record.rssi >= -55 -> 4
            record.rssi >= -70 -> 3
            record.rssi >= -85 -> 2
            else -> 1
        }
        bars.doOnLayout { it.clipBounds = Rect(0, 0, it.width * level / 4, it.height) }
        val hasData = record.bytes.isNotEmpty()
        length.text = if (hasData) context.getString(R.string.packet_size, record.bytes.size)
            else context.getString(R.string.no_advertisement)
        hex.isVisible = hasData
        hex.text = record.bytes.displayHex(16)
        root.setOnClickListener { select(record) }
        preview.setOnClickListener { showPacket(record) }
    }
}

fun AppCompatActivity.showDevicePicker(
    scanner: BluetoothScanner,
    select: (Advertisement) -> Unit
): Dialog {
    val dialog = BottomSheetDialog(this)
    val ui = DevicePickerBinding.inflate(LayoutInflater.from(dialog.context))
    dialog.setContentView(ui.root)
    val height = window.decorView.height
    if (height > 0) ui.root.layoutParams.height = (height * 0.86f).toInt()
    dialog.behavior.apply {
        maxWidth = (620 * resources.displayMetrics.density).toInt()
        skipCollapsed = true
        state = BottomSheetBehavior.STATE_EXPANDED
    }

    var details: Dialog? = null
    fun choose(record: Advertisement) {
        scanner.stop()
        select(record)
        dialog.dismiss()
    }

    // Freeze the tapped packet so it can be read and copied while discovery continues.
    fun showDetails(record: Advertisement) {
        details = MaterialAlertDialogBuilder(this)
            .setTitle(record.displayName(getString(R.string.unnamed)))
            .setMessage(advertisementDetails(record))
            .setNegativeButton(R.string.back_to_list, null)
            .setPositiveButton(R.string.select_device) { _, _ -> choose(record) }
            .show().also { it.findViewById<TextView>(android.R.id.message)?.setTextIsSelectable(true) }
    }

    val adapter = DeviceAdapter(::choose, ::showDetails)
    ui.list.adapter = adapter
    ui.list.itemAnimator = null
    // Batch frequent advertisements to avoid rebuilding the UI for every radio callback.
    val incoming = linkedMapOf<String, Advertisement>()
    fun flush() {
        incoming.values.forEach(adapter::update)
        incoming.clear()
        ui.empty.isVisible = adapter.itemCount == 0
        ui.title.text = getString(R.string.nearby_devices, adapter.itemCount)
    }
    val duration = BluetoothScanner.DISCOVERY_MS
    val timer = object : CountDownTimer(duration, 350) {
        override fun onTick(left: Long) {
            flush()
            ui.status.text = getString(R.string.scan_remaining, (left + 999) / 1000)
            ui.progress.setProgressCompat((duration - left).toInt(), true)
        }
        override fun onFinish() = flush()
    }
    fun discover() {
        adapter.clear()
        incoming.clear()
        ui.empty.setText(R.string.discovering)
        ui.retry.isEnabled = false
        ui.progress.max = duration.toInt()
        ui.progress.progress = 0
        timer.onTick(duration)
        timer.start()
        scanner.start(null, { record ->
            incoming[record.mac] = record.mergeWith(incoming[record.mac])
        }) { reason, arg ->
            timer.cancel()
            flush()
            ui.retry.isEnabled = true
            ui.progress.setProgressCompat(duration.toInt(), true)
            ui.status.text = if (reason == R.string.result_scan_timeout) getString(R.string.scan_complete)
                else resultText(reason, arg)
            ui.empty.setText(R.string.none_found)
        }
    }
    ui.retry.setOnClickListener { discover() }
    ui.close.setOnClickListener { dialog.dismiss() }
    dialog.setOnDismissListener {
        timer.cancel()
        scanner.stop()
        details?.dismiss()
    }
    dialog.show()
    discover()
    return dialog
}
