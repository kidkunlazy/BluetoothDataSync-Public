package com.example.bluetoothdatasync.manager

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.example.bluetoothdatasync.broadcast.StaticRandomMac
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val address = Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}")
private val hex = Regex("[0-9a-fA-F]+")

object ForwardInterval {
    const val DEFAULT_SECONDS = 180
    const val MIN_SECONDS = 10
    const val MAX_SECONDS = 86400
    fun key(broadcast: Boolean) = if (broadcast) "DOWNLOAD_INTERVAL_SECONDS" else "FORWARD_INTERVAL_SECONDS"
    fun defaultSeconds(broadcast: Boolean) = if (broadcast) 10 else DEFAULT_SECONDS

    fun parse(value: String) = value.trim().toIntOrNull()?.takeIf { it in MIN_SECONDS..MAX_SECONDS }

    fun remainingMillis(seconds: Int, elapsedMillis: Long): Long =
        (seconds * 1000L - elapsedMillis).coerceAtLeast(0L)
}

fun normalizeMac(input: String): String {
    val mac = input.trim().uppercase().replace('-', ':')
    return if (mac.length == 12 && hex.matches(mac)) mac.chunked(2).joinToString(":") else mac
}

fun normalizePayload(input: String): String? {
    val data = input.filterNot { it.isWhitespace() }
    return data.takeIf { it.length in 2..3300 && it.length % 2 == 0 && hex.matches(it) }?.lowercase()
}

fun ByteArray.toHexString() = joinToString("") { "%02x".format(it) }

data class SyncConfig(
    val mac: String, val url: String, val appId: String, val key: String,
    val broadcast: Boolean = false
) {
    val validMac get() = address.matches(mac)
    val validUrl get() = url.toHttpUrlOrNull()?.run {
        isHttps && username.isEmpty() && password.isEmpty() && fragment == null &&
            (!broadcast || (query == null && encodedPath in listOf("/", "/ingest", "/api/records")))
    } == true
    val validHeaders get() = if (broadcast) {
        appId.isEmpty() && key.length in 32..128 && key.all { it in '!'..'~' }
    } else (appId + key).all { it in ' '..'~' }
    val valid get() = validMac && validUrl && validHeaders
}

class ConfigurationManager(context: Context) {
    private val prefs = context.getSharedPreferences("BluetoothSyncPrefs", Context.MODE_PRIVATE)

    val broadcast: Boolean
        get() = prefs.getBoolean("BROADCAST_MODE", false)

    fun intervalSeconds(broadcast: Boolean): Int {
        val fallback = ForwardInterval.defaultSeconds(broadcast)
        return prefs.getInt(ForwardInterval.key(broadcast), fallback)
            .takeIf { it in ForwardInterval.MIN_SECONDS..ForwardInterval.MAX_SECONDS }
            ?: fallback
    }

    val macUnlocked get() = prefs.getBoolean("BROADCAST_MAC_UNLOCKED", false)
    val savedBroadcastMac get() = StaticRandomMac.parse(prefs.getString("BROADCAST_MAC", "").orEmpty())
    val activeBroadcastMac get() = if (macUnlocked && prefs.getBoolean("BROADCAST_MAC_ENABLED", false))
        savedBroadcastMac else null

    fun unlockBroadcastMac() {
        prefs.edit { putBoolean("BROADCAST_MAC_UNLOCKED", true) }
    }

    fun saveSettings(broadcast: Boolean, seconds: Int, customMac: String?) {
        require(seconds in ForwardInterval.MIN_SECONDS..ForwardInterval.MAX_SECONDS)
        require(customMac == null || (macUnlocked && StaticRandomMac.parse(customMac) == customMac))
        prefs.edit {
            putBoolean("BROADCAST_MODE", broadcast)
            putInt(ForwardInterval.key(broadcast), seconds)
            if (broadcast) {
                putBoolean("BROADCAST_MAC_ENABLED", customMac != null)
                if (customMac != null) putString("BROADCAST_MAC", customMac)
            }
        }
    }

    fun observeInterval(onChange: () -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == ForwardInterval.key(broadcast)) onChange()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        return { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun load(): SyncConfig {
        val upload = loadUpload()
        if (!broadcast) return upload
        val endpoint = upload.url.toHttpUrlOrNull()?.takeIf { it.encodedPath == "/ingest" }
            ?.newBuilder()?.encodedPath("/")?.query(null)?.fragment(null)?.build()
            ?.takeIf { it.username.isEmpty() && it.password.isEmpty() && it.isHttps }
        return SyncConfig(
            normalizeMac(prefs.getString("SOURCE_MAC", upload.mac).orEmpty()),
            prefs.getString("RECEIVER_URL", endpoint?.toString()).orEmpty(),
            "", prefs.getString("VIEW_KEY", "").orEmpty(), broadcast = true
        )
    }

    private fun loadUpload() = SyncConfig(
        normalizeMac(prefs.getString("MAC_ADDRESS", "").orEmpty()),
        prefs.getString("API_URL", "").orEmpty().trim(),
        prefs.getString("APP_ID", "").orEmpty().trim(),
        prefs.getString("APP_KEY", "").orEmpty().trim()
    )

    fun save(config: SyncConfig) {
        prefs.edit {
            if (config.broadcast) {
                putString("SOURCE_MAC", config.mac)
                putString("RECEIVER_URL", config.url)
                putString("VIEW_KEY", config.key)
                return@edit
            }
            putString("MAC_ADDRESS", config.mac)
            putString("API_URL", config.url)
            putString("APP_ID", config.appId)
            putString("APP_KEY", config.key)
        }
    }
}
