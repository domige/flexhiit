package com.flexhiit.app

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Custom [Application] for FlexHIIT.
 *
 * Its only responsibility is to install a global uncaught-exception handler that appends the
 * crash stack trace to the private crash_log.txt file. It performs no other initialization so
 * that the Application phase itself cannot crash. On the next launch, MainActivity or
 * CrashActivity shows the stored log. It also applies the user-selected in-app locale.
 *
 * @author Nancy Deng
 */
class App : Application() {

    companion object {
        const val CRASH_FILE = "crash_log.txt"
    }

    override fun onCreate() {
        super.onCreate()
        runCatching {
            // An empty stored preference means "follow the system": leave the app locale unset
            // so AppCompatDelegate falls back to the device language (resources default to
            // values/zh when the system language is not zh/en/ja).
            val tag = Store.getLanguage(this)
            if (tag.isNotBlank()) {
                AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
            }
        }
        installCrashHandler()
    }

    private fun installCrashHandler() {
        val default = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
                val content = getString(R.string.crash_log_header, time) + "\n${sw}\n\n"
                val file = File(filesDir, CRASH_FILE)
                file.appendText(content)
            }
            default?.uncaughtException(thread, throwable)
        }
    }

    /** Read and clear the crash log. */
    fun readAndClearCrashLog(): String? {
        val file = File(filesDir, CRASH_FILE)
        if (!file.exists() || file.length() == 0L) return null
        val text = file.readText()
        file.delete()
        return text.takeIf { it.isNotBlank() }
    }
}
