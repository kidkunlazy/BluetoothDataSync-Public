package com.example.bluetoothdatasync

import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.example.bluetoothdatasync.broadcast.StaticRandomMac
import com.example.bluetoothdatasync.databinding.ActivitySettingsBinding
import com.example.bluetoothdatasync.language.LanguageManager
import com.example.bluetoothdatasync.manager.ConfigurationManager
import com.example.bluetoothdatasync.manager.ForwardInterval
import com.example.bluetoothdatasync.manager.ServiceStateManager

class SettingsActivity : AppCompatActivity() {
    private var selectedLanguage = "default"
    private val versionTaps = VersionTaps()

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && versionTaps.inProgress) {
            val bounds = Rect()
            val version = findViewById<View>(R.id.versionText)
            if (!version.getGlobalVisibleRect(bounds) || !bounds.contains(event.x.toInt(), event.y.toInt())) {
                versionTaps.reset()
            }
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onPause() {
        versionTaps.reset()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("selectedLanguage", selectedLanguage)
        super.onSaveInstanceState(outState)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lateinit var ui: ActivitySettingsBinding
        showScreen { parent ->
            ui = ActivitySettingsBinding.inflate(layoutInflater, parent, false)
            ui.root
        }
        title = getString(R.string.title_activity_settings)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        ui.versionText.text = getString(R.string.settings_version,
            BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)

        val config = ConfigurationManager(this)
        setupBroadcastMac(ui, config)
        ui.modeGroup.setOnCheckedChangeListener { _, id ->
            val broadcast = id == R.id.broadcastMode
            ui.macSection.isVisible = broadcast && config.macUnlocked
            ui.intervalLayout.hint = getString(if (broadcast) R.string.broadcast_interval
                else R.string.forward_interval)
            ui.intervalSeconds.setText(config.intervalSeconds(broadcast).toString())
            ui.intervalHint.text = getString(R.string.interval_hint, ForwardInterval.defaultSeconds(broadcast),
                ForwardInterval.MIN_SECONDS, ForwardInterval.MAX_SECONDS)
        }
        ui.modeGroup.check(if (config.broadcast) R.id.broadcastMode else R.id.uploadMode)
        ServiceStateManager.state.observe(this) { state ->
            ui.uploadMode.isEnabled = !state.running
            ui.broadcastMode.isEnabled = !state.running
            ui.modeLocked.isVisible = state.running
        }
        ui.intervalSeconds.doAfterTextChanged { ui.intervalLayout.error = null }

        val language = LanguageManager.getCurrentLanguage(this)
        val languages = linkedMapOf(
            "default" to getString(R.string.language_system_default),
            "zh" to getString(R.string.language_chinese),
            "zh-TW" to getString(R.string.language_traditional_chinese),
            "en" to getString(R.string.language_english)
        )
        selectedLanguage = savedInstanceState?.getString("selectedLanguage") ?: language
        ui.languageMenu.setSimpleItems(languages.values.toTypedArray())
        ui.languageMenu.setText(languages[selectedLanguage] ?: languages.getValue("default"), false)
        ui.languageMenu.setOnItemClickListener { _, _, position, _ ->
            selectedLanguage = languages.keys.elementAt(position)
        }

        ui.faqTextView.setOnClickListener { startActivity(Intent(this, FaqActivity::class.java)) }
        ui.updateTextView.setOnClickListener {
            val url = "https://github.com/kidkunlazy/BluetoothDataSync-Public/releases"
            startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        }
        ui.saveButton.setOnClickListener {
            val seconds = ForwardInterval.parse(ui.intervalSeconds.text.toString())
            if (seconds == null) {
                ui.intervalLayout.error = getString(R.string.interval_error,
                    ForwardInterval.MIN_SECONDS, ForwardInterval.MAX_SECONDS)
                ui.intervalSeconds.requestFocus()
                return@setOnClickListener
            }
            val broadcast = ui.broadcastMode.isChecked
            if (config.broadcast != broadcast && ServiceStateManager.state.value?.running == true) {
                Toast.makeText(this, R.string.mode_locked, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val customMac = if (broadcast && ui.macSwitch.isChecked) {
                StaticRandomMac.parse(ui.customMac.text.toString()) ?: run {
                    ui.customMacLayout.error = getString(R.string.custom_mac_error)
                    ui.customMac.requestFocus()
                    return@setOnClickListener
                }
            } else null
            config.saveSettings(broadcast, seconds, customMac)
            if (selectedLanguage != language) {
                LanguageManager.saveLanguagePreference(this, selectedLanguage)
                LanguageManager.applyLanguageChangeAndRestart(this, selectedLanguage)
            } else {
                Toast.makeText(this, getString(R.string.interval_saved, seconds), Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }

    private fun setupBroadcastMac(ui: ActivitySettingsBinding, config: ConfigurationManager) {
        if (!config.macUnlocked) {
            ui.versionText.setOnClickListener {
                if (versionTaps.tap(SystemClock.elapsedRealtime())) {
                    config.unlockBroadcastMac()
                    ui.macSection.isVisible = ui.broadcastMode.isChecked
                    ui.versionText.setOnClickListener(null)
                    ui.versionText.isClickable = false
                    Toast.makeText(this, R.string.custom_mac_unlocked, Toast.LENGTH_SHORT).show()
                }
            }
        }
        if (Build.VERSION.SDK_INT < 26) {
            ui.macSwitch.isEnabled = false
            ui.macHint.setText(R.string.custom_mac_unsupported)
            return
        }
        ui.customMac.setText(config.savedBroadcastMac)
        ui.macSwitch.setOnCheckedChangeListener { _, enabled ->
            ui.macEditor.isVisible = enabled
            ui.customMacLayout.error = null
            if (enabled && ui.customMac.text.isNullOrBlank()) ui.customMac.setText(StaticRandomMac.generate())
        }
        ui.macSwitch.isChecked = config.activeBroadcastMac != null
        ui.generateMac.setOnClickListener {
            ui.customMac.setText(StaticRandomMac.generate())
            ui.customMac.selectAll()
        }
        ui.customMac.doAfterTextChanged { ui.customMacLayout.error = null }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}

internal class VersionTaps {
    private var lastTap = 0L
    private var count = 0
    val inProgress get() = count in 1..6

    fun reset() {
        count = 0
    }

    fun tap(now: Long): Boolean {
        if (now - lastTap > 1_200L) reset()
        lastTap = now
        return ++count == 7
    }
}
