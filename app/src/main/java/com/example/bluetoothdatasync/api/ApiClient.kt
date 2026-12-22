package com.example.bluetoothdatasync.api

import android.os.Handler
import android.os.Looper
import com.example.bluetoothdatasync.manager.SyncConfig
import com.example.bluetoothdatasync.R
import com.example.bluetoothdatasync.manager.normalizePayload
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

sealed interface CloudResult {
    data class Latest(val data: String, val receivedUtc: String) : CloudResult
    data class Devices(val macs: List<String>) : CloudResult
    data class Error(val message: Int, val arg: String? = null) : CloudResult
}

object ApiClient {
    private val client = OkHttpClient.Builder()
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    fun request(config: SyncConfig, data: String): Request {
        require(!config.broadcast && config.valid && normalizePayload(data) == data)
        val json = """{"mac":"${config.mac}","data":"$data"}"""
        return Request.Builder()
            .url(config.url)
            .apply {
                if (config.appId.isNotEmpty()) header("X-LC-Id", config.appId)
                if (config.key.isNotEmpty()) header("X-LC-Key", config.key)
            }
            .post(json.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
    }

    // An empty MAC requests the dashboard device list. Never pass an upload key here.
    fun recordsRequest(config: SyncConfig): Request {
        require(config.broadcast && config.validUrl && config.validHeaders &&
            (config.mac.isEmpty() || config.validMac))
        val url = config.url.toHttpUrl().newBuilder().encodedPath("/api/records")
        if (config.mac.isNotEmpty()) {
            url.addQueryParameter("mac", config.mac)
            // Cursor pages skip both dashboard aggregates. Start at JS Number.MAX_SAFE_INTEGER
            // on every poll so newly inserted rows are included.
            url.addQueryParameter("before", "9007199254740991")
        }
        return Request.Builder().url(url.build()).header("Authorization", "Bearer ${config.key}").build()
    }

    fun parseRecords(json: String, config: SyncConfig): CloudResult {
        val invalid = CloudResult.Error(R.string.invalid_response)
        try {
            val root = JSONObject(json)
            if (config.mac.isEmpty()) {
                val devices = root.getJSONArray("devices")
                val macs = List(devices.length()) {
                    val mac = devices.getJSONObject(it).getString("mac").uppercase()
                    if (!config.copy(mac = mac).validMac) return invalid
                    mac
                }
                return CloudResult.Devices(macs)
            }
            // BLE-Receiver orders rows by descending id. Never fall back to another device.
            val rows = root.getJSONArray("rows")
            if (rows.length() == 0) return CloudResult.Error(R.string.no_records)
            val row = rows.getJSONObject(0)
            if (!config.mac.equals(row.getString("mac"), ignoreCase = true)) return invalid
            val data = row.get("data") as? String ?: return invalid
            if (normalizePayload(data) != data.lowercase()) return invalid
            val received = row.getString("received_at")
            if (!Regex("""\d{4}-\d\d-\d\d \d\d:\d\d:\d\d""").matches(received)) return invalid
            return CloudResult.Latest(data.lowercase(), received)
        } catch (_: JSONException) {
            return invalid
        }
    }

    fun fetch(config: SyncConfig, result: (CloudResult) -> Unit): Call {
        val call = client.newCall(recordsRequest(config))
        call.enqueue(object : Callback {
            private fun deliver(value: CloudResult) {
                main.post { if (!call.isCanceled()) result(value) }
            }

            override fun onFailure(call: Call, e: IOException) =
                deliver(CloudResult.Error(R.string.result_network_error))

            override fun onResponse(call: Call, response: Response) {
                try {
                    deliver(response.use {
                        when {
                            it.code == 401 -> CloudResult.Error(R.string.invalid_view_key)
                            it.code != 200 -> CloudResult.Error(R.string.result_server_error, it.code.toString())
                            it.body!!.source().request(1_048_577L) -> CloudResult.Error(R.string.invalid_response)
                            else -> parseRecords(it.body!!.string(), config)
                        }
                    })
                } catch (e: IOException) {
                    onFailure(call, e)
                }
            }
        })
        return call
    }

    fun send(config: SyncConfig, data: String, result: (Int?) -> Unit): Call {
        val call = client.newCall(request(config, data))
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                main.post { if (!call.isCanceled()) result(null) }
            }

            override fun onResponse(call: Call, response: Response) {
                val code = response.use { it.code }
                main.post { if (!call.isCanceled()) result(code) }
            }
        })
        return call
    }
}
