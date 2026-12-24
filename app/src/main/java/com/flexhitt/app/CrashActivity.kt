package com.flexhitt.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

/**
 * Application launch entry point (LAUNCHER).
 *
 * Builds an adb-free crash evidence chain:
 * - If [App]'s global exception handler wrote crash_log.txt during the previous crash, this
 *   screen shows the full stack trace with one-tap copy. The user proceeds to MainActivity only
 *   after tapping “clear log and enter”.
 * - If no crash log exists, it transparently redirects to MainActivity with no visible UI.
 *
 * It intentionally extends the framework [Activity] and uses the system theme with code-only
 * widgets, bypassing AppCompat/Material inflation and theme resolution so the diagnostic screen
 * cannot crash itself.
 *
 * @author Nancy Deng
 */
class CrashActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val log = runCatching {
            File(filesDir, App.CRASH_FILE).takeIf { it.exists() }?.readText()
        }.getOrNull()

        if (log.isNullOrBlank()) {
            goMain()
            return
        }

        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#14161A"))
            setPadding(dp(16), dp(20), dp(16), dp(16))
        }

        val title = TextView(this).apply {
            text = getString(R.string.crash_dialog_title)
            setTextColor(Color.parseColor("#FF7A3D"))
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
        }
        root.addView(title)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            ).apply { topMargin = dp(12); bottomMargin = dp(12) }
            isFillViewport = true
        }
        val body = TextView(this).apply {
            text = log
            setTextColor(Color.parseColor("#E8EAED"))
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        scroll.addView(body)
        root.addView(scroll)

        val btnCopy = Button(this).apply {
            text = getString(R.string.crash_copy_log)
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("FlexHITT crash log", log))
                    Toast.makeText(this@CrashActivity, R.string.crash_copied, Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this@CrashActivity, R.string.crash_clipboard_unavailable, Toast.LENGTH_SHORT).show()
                }
            }
        }
        root.addView(btnCopy)

        val btnEnter = Button(this).apply {
            text = getString(R.string.crash_clear_enter)
            setOnClickListener {
                runCatching { File(filesDir, App.CRASH_FILE).delete() }
                goMain()
            }
        }
        root.addView(btnEnter)

        setContentView(root)
    }

    private fun goMain() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
