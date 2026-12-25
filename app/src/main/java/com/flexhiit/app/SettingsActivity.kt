package com.flexhiit.app

import android.app.TimePickerDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.MotionEvent
import android.widget.EditText
import android.widget.NumberPicker
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Global settings screen:
 *  - in-app language switcher (UI and text-to-speech),
 *  - seconds for the next-set prep reminder,
 *  - global default target time for the countdown floating ball (default 19:00),
 *  - quick open of the countdown floating ball,
 *  - online version check and update download prompt.
 *
 * @author Nancy Deng
 */
class SettingsActivity : AppCompatActivity() {

    private var target: Pair<Int, Int> =
        Store.DEFAULT_TARGET_HOUR to Store.DEFAULT_TARGET_MINUTE

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        val toolbar = findViewById<MaterialToolbar>(R.id.settingsToolbar)
        toolbar.setNavigationOnClickListener { finish() }

        // —— Custom user name ——
        val userNameInput = findViewById<TextInputEditText>(R.id.inputUserName)
        userNameInput.setText(Store.getUserName(this))
        findViewById<MaterialButton>(R.id.btnSaveUserName).setOnClickListener {
            val name = userNameInput.text?.toString()?.trim().orEmpty()
            Store.setUserName(this, name)
            val msg = if (name.isBlank()) {
                getString(R.string.settings_user_name_cleared)
            } else {
                getString(R.string.settings_user_name_saved, name)
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

        // —— In-app language switcher —— ("" = follow the system)
        val tvLanguageValue = findViewById<TextView>(R.id.tvLanguageValue)
        fun renderLanguageValue() {
            val tag = Store.getLanguage(this)
            val label = when (tag) {
                "" -> getString(R.string.language_name_system)
                "en" -> getString(R.string.language_name_en)
                "ja" -> getString(R.string.language_name_ja)
                else -> getString(R.string.language_name_zh)
            }
            tvLanguageValue.text = getString(R.string.settings_language_current, label)
        }
        renderLanguageValue()

        findViewById<MaterialButton>(R.id.btnChangeLanguage).setOnClickListener {
            val tags = arrayOf("", "zh", "en", "ja")
            val labels = arrayOf(
                getString(R.string.language_name_system),
                getString(R.string.language_name_zh),
                getString(R.string.language_name_en),
                getString(R.string.language_name_ja)
            )
            val current = tags.indexOf(Store.getLanguage(this)).coerceAtLeast(0)
            var selected = current
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.settings_language_title)
                .setSingleChoiceItems(labels, current) { _, which -> selected = which }
                .setPositiveButton(R.string.common_confirm) { _, _ ->
                    val tag = tags[selected]
                    Store.setLanguage(this, tag)
                    // Empty = follow the system again: reset the per-app locale to "not set".
                    AppCompatDelegate.setApplicationLocales(
                        if (tag.isEmpty()) LocaleListCompat.getEmptyLocaleList()
                        else LocaleListCompat.forLanguageTags(tag)
                    )
                    recreate()
                }
                .setNegativeButton(R.string.common_cancel, null)
                .show()
        }

        // —— Next-set prep reminder seconds (wheel number dial, 0..300) ——
        val prepPicker = findViewById<NumberPicker>(R.id.pickerPrepSecSettings)
        prepPicker.minValue = 0
        prepPicker.maxValue = 300
        prepPicker.value = Store.getPrepSec(this).coerceIn(0, 300)
        prepPicker.wrapSelectorWheel = false
        prepPicker.descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS
        styleWheelText(prepPicker)
        // The picker lives inside a ScrollView: keep vertical drags on the wheel.
        prepPicker.setOnTouchListener { v, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                v.parent?.requestDisallowInterceptTouchEvent(true)
            }
            false
        }
        findViewById<MaterialButton>(R.id.btnSavePrepSettings).setOnClickListener {
            val v = prepPicker.value
            if (v < 0 || v > 300) {
                Toast.makeText(this, R.string.settings_prep_invalid, Toast.LENGTH_SHORT).show()
            } else {
                Store.setPrepSec(this, v)
                val message = if (v == 0) {
                    getString(R.string.settings_prep_saved_off)
                } else {
                    getString(R.string.settings_prep_saved_on, v)
                }
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            }
        }

        // —— Countdown default target time ——
        target = Store.getCountdownTarget(this)
        refreshTargetLabel()

        findViewById<MaterialButton>(R.id.btnPickTimeSetting).setOnClickListener {
            val (h, m) = target
            TimePickerDialog(
                this,
                { _, pickedH, pickedM ->
                    target = pickedH to pickedM
                    Store.setCountdownTarget(this, pickedH, pickedM)
                    refreshTargetLabel()
                    Toast.makeText(
                        this,
                        getString(R.string.settings_target_set, pickedH, pickedM),
                        Toast.LENGTH_SHORT
                    ).show()
                },
                h, m, true
            ).show()
        }

        findViewById<MaterialButton>(R.id.btnOpenBallSetting).setOnClickListener {
            openCountdownBall()
        }

        // —— Check for a new version ——
        findViewById<TextView>(R.id.tvVersionSetting).text =
            getString(
                R.string.settings_version_value,
                UpdateChecker.currentVersionName(this),
                UpdateChecker.currentVersionCode(this)
            )

        val btnCheck = findViewById<MaterialButton>(R.id.btnCheckUpdate)
        btnCheck.setOnClickListener {
            btnCheck.isEnabled = false
            btnCheck.text = getString(R.string.settings_checking)
            thread {
                val result = runCatching { UpdateChecker.fetchLatest() }
                runOnUiThread {
                    btnCheck.isEnabled = true
                    btnCheck.text = getString(R.string.settings_check_update)
                    result.onSuccess { info -> showUpdateDialogIfNeeded(info) }
                        .onFailure {
                            Toast.makeText(
                                this,
                                R.string.settings_check_failed,
                                Toast.LENGTH_LONG
                            ).show()
                        }
                }
            }
        }
    }

    /** Show the update dialog when a newer version exists; otherwise toast “up to date”. */
    private fun showUpdateDialogIfNeeded(info: UpdateChecker.UpdateInfo) {
        val currentCode = UpdateChecker.currentVersionCode(this)
        if (info.versionCode.toLong() <= currentCode) {
            Toast.makeText(
                this,
                getString(R.string.settings_up_to_date, UpdateChecker.currentVersionName(this)),
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        // In-app download + install flow (no browser redirect)
        UpdateInstaller.showUpdateDialog(this, info)
    }

    /**
     * Keep the wheel's editable center value readable on the translucent dark card.
     * The canvas-drawn wheel numbers inherit the XML [android.textColor] attribute;
     * the internal [EditText] is pinned here as well for API levels where it does not.
     */
    private fun styleWheelText(picker: NumberPicker) {
        val textColor = ContextCompat.getColor(this, R.color.brand_text)
        for (i in 0 until picker.childCount) {
            (picker.getChildAt(i) as? EditText)?.setTextColor(textColor)
        }
    }

    private fun refreshTargetLabel() {
        val tv = findViewById<TextView>(R.id.tvTargetSetting)
        val (h, m) = target
        tv.text = getString(R.string.settings_target_label, h, m)
    }

    private fun openCountdownBall() {
        val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(this)
        } else {
            true
        }
        if (!ok) {
            Toast.makeText(this, R.string.common_overlay_permission, Toast.LENGTH_LONG).show()
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
            return
        }
        val i = Intent(this, CountdownBallService::class.java)
            .setAction(CountdownBallService.ACTION_SHOW)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(i)
        } else {
            startService(i)
        }
        Toast.makeText(this, R.string.settings_countdown_opened, Toast.LENGTH_SHORT).show()
    }
}
