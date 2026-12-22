package com.example.bluetoothdatasync.manager

import android.content.Context
import androidx.lifecycle.MutableLiveData
import com.example.bluetoothdatasync.R

data class SyncState(
    val status: Int = R.string.status_stopped,
    val result: Int = R.string.result_none,
    val arg: String? = null,
    val nextScan: Long = 0L,
    val data: String? = null,
    val broadcast: Boolean = false
) {
    val running get() = status != R.string.status_stopped
}

// Service and Activity share the main process. No broadcast exposes the payload.
object ServiceStateManager {
    val state = MutableLiveData(SyncState())
}

fun resultFor(code: Int?) = when (code) {
    null -> R.string.result_network_error
    in 200..299 -> R.string.result_success
    else -> R.string.result_server_error
}

fun Context.resultText(id: Int, arg: String?): String = when (id) {
    R.string.result_success -> getString(R.string.result_success, arg)
    R.string.result_server_error -> getString(R.string.result_server_error, arg)
    R.string.result_scan_error -> getString(R.string.result_scan_error, arg)
    R.string.advertise_error -> getString(R.string.advertise_error, arg)
    R.string.broadcast_success -> getString(R.string.broadcast_success, arg)
    else -> getString(id)
}
