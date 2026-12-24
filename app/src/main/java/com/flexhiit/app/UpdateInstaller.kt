package com.flexhiit.app

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.security.MessageDigest

/**
 * In-app update flow for FlexHIIT: silently checks the manifest on launch, shows the update
 * dialog, downloads the APK with the system [DownloadManager] (with an in-dialog progress bar),
 * verifies its SHA-256 and hands it to the system package installer through a [FileProvider].
 *
 * The user never leaves the app for a web page; Android still requires its own install
 * confirmation screen (and the "install unknown apps" grant) by design.
 *
 * @author Nancy Deng
 */
object UpdateInstaller {

    /** Avoid duplicate auto-check dialogs when MainActivity is recreated in the same process. */
    @Volatile
    private var autoCheckStarted = false

    private val mainHandler = Handler(Looper.getMainLooper())

    /** Dedicated handler for download-progress polling so cancel cannot touch other callbacks. */
    private val pollHandler = Handler(Looper.getMainLooper())

    /**
     * Launch-time silent check. Network/parse failures and "already latest" are ignored; only a
     * genuinely newer version pops the dialog.
     */
    fun autoCheck(activity: AppCompatActivity) {
        if (autoCheckStarted) return
        autoCheckStarted = true
        Thread {
            val info = runCatching { UpdateChecker.fetchLatest() }.getOrNull() ?: return@Thread
            mainHandler.post {
                if (activity.isFinishing || activity.isDestroyed) return@post
                val current = UpdateChecker.currentVersionCode(activity)
                if (info.versionCode.toLong() > current) {
                    showUpdateDialog(activity, info)
                }
            }
        }.start()
    }

    /** The update explanation dialog; the positive action starts the in-app download. */
    fun showUpdateDialog(activity: AppCompatActivity, info: UpdateChecker.UpdateInfo) {
        if (activity.isFinishing || activity.isDestroyed) return

        val sizeText = if (info.sizeBytes > 0L) {
            activity.getString(R.string.settings_update_size, info.sizeBytes / 1_048_576.0)
        } else ""
        val dateText = if (info.publishedAt.isNotBlank()) {
            activity.getString(R.string.settings_update_published, info.publishedAt)
        } else ""
        val header = activity.getString(
            R.string.settings_update_found_header, info.versionName, info.versionCode
        )
        val notes = info.notes.ifBlank { activity.getString(R.string.settings_update_notes_fallback) }
        val hint = activity.getString(R.string.settings_update_download_hint)
        val message = buildString {
            append(header).append(sizeText).append(dateText).append("\n\n")
            append(notes).append("\n\n")
            append(hint)
        }

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.settings_update_title)
            .setMessage(message)
            .setPositiveButton(R.string.settings_go_download) { _, _ -> startDownload(activity, info) }
            .setNegativeButton(R.string.common_later, null)
            .show()
    }

    /** Download [info]'s APK inside the app and launch the package installer when ready. */
    fun startDownload(activity: AppCompatActivity, info: UpdateChecker.UpdateInfo) {
        // Android 8+ requires a per-app grant before the package installer accepts our APK
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.update_need_permission_title)
                .setMessage(R.string.update_need_permission_message)
                .setPositiveButton(R.string.common_confirm) { _, _ ->
                    runCatching {
                        activity.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:${activity.packageName}")
                            )
                        )
                    }
                }
                .setNegativeButton(R.string.common_cancel, null)
                .show()
            return
        }

        // Prefer the APK file name from the manifest URL so downloaded artifacts always match
        // the published file; fall back to the branded default when the URL has no file segment.
        val urlFileName = runCatching { Uri.parse(info.apkUrl).lastPathSegment }
            .getOrNull()?.substringBefore('?')
        val apkName = urlFileName?.takeIf { it.endsWith(".apk", ignoreCase = true) }
            ?: "FlexHIIT-${info.versionName}.apk"
        val updatesDir = File(activity.getExternalFilesDir(null), "updates").apply { mkdirs() }
        val apkFile = File(updatesDir, apkName)
        if (apkFile.exists()) apkFile.delete()

        val request = DownloadManager.Request(Uri.parse(info.apkUrl)).apply {
            setTitle(apkName)
            setDescription(activity.getString(R.string.settings_update_title))
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            setAllowedOverMetered(true)
            setAllowedOverRoaming(true)
            setDestinationInExternalFilesDir(activity, null, "updates/$apkName")
        }
        val dm = activity.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
        if (dm == null) {
            Toast.makeText(activity, R.string.update_download_failed_generic, Toast.LENGTH_LONG).show()
            return
        }
        val downloadId = runCatching { dm.enqueue(request) }.getOrElse {
            Toast.makeText(activity, R.string.update_download_failed_generic, Toast.LENGTH_LONG).show()
            return
        }

        // Progress dialog: title + horizontal bar + status line, with a cancel action
        val pad = (20f * activity.resources.displayMetrics.density).toInt()
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = false
            max = 100
            progress = 0
        }
        val status = TextView(activity).apply {
            text = activity.getString(R.string.update_download_pending)
            textSize = 13f
            setPadding(0, pad / 2, 0, 0)
        }
        container.addView(bar)
        container.addView(status)

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.update_downloading_title)
            .setView(container)
            .setCancelable(false)
            .setNegativeButton(R.string.update_cancel_download) { _, _ ->
                dm.remove(downloadId)
                pollHandler.removeCallbacksAndMessages(null)
            }
            .show()

        pollProgress(activity, dm, downloadId, apkFile, info, dialog, bar, status)
    }

    private fun pollProgress(
        activity: AppCompatActivity,
        dm: DownloadManager,
        downloadId: Long,
        apkFile: File,
        info: UpdateChecker.UpdateInfo,
        dialog: androidx.appcompat.app.AlertDialog,
        bar: ProgressBar,
        status: TextView
    ) {
        val query = DownloadManager.Query().setFilterById(downloadId)
        var scheduleNext = true
        dm.query(query)?.use { cursor ->
            if (cursor.moveToFirst()) {
                when (cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))) {
                    DownloadManager.STATUS_RUNNING,
                    DownloadManager.STATUS_PENDING,
                    DownloadManager.STATUS_PAUSED -> {
                        val downloaded = cursor.getLong(
                            cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                        )
                        val total = cursor.getLong(
                            cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                        )
                        if (total > 0L) {
                            bar.isIndeterminate = false
                            val pct = (downloaded * 100 / total).toInt().coerceIn(0, 100)
                            bar.progress = pct
                            status.text = activity.getString(R.string.update_download_percent, pct)
                        } else {
                            bar.isIndeterminate = true
                            status.text = activity.getString(R.string.update_download_pending)
                        }
                    }
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        scheduleNext = false
                        onDownloadFinished(activity, apkFile, info, dialog, bar, status)
                    }
                    DownloadManager.STATUS_FAILED -> {
                        scheduleNext = false
                        val reason = cursor.getInt(
                            cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)
                        )
                        dialog.dismiss()
                        MaterialAlertDialogBuilder(activity)
                            .setTitle(R.string.update_download_failed_title)
                            .setMessage(activity.getString(R.string.update_download_failed, reason))
                            .setPositiveButton(R.string.common_confirm, null)
                            .show()
                    }
                }
            }
        }
        if (scheduleNext && !activity.isFinishing) {
            pollHandler.postDelayed({
                if (dialog.isShowing) pollProgress(activity, dm, downloadId, apkFile, info, dialog, bar, status)
            }, 400L)
        }
    }

    /** Verify SHA-256 off the main thread, then launch the system package installer. */
    private fun onDownloadFinished(
        activity: AppCompatActivity,
        apkFile: File,
        info: UpdateChecker.UpdateInfo,
        dialog: androidx.appcompat.app.AlertDialog,
        bar: ProgressBar,
        status: TextView
    ) {
        bar.isIndeterminate = true
        status.text = activity.getString(R.string.update_verifying)
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE)?.isEnabled = false

        Thread {
            val expected = info.sha256.trim().lowercase()
            val actual = if (expected.isNotBlank() && apkFile.exists()) sha256Of(apkFile) else ""
            mainHandler.post {
                if (activity.isFinishing || activity.isDestroyed) return@post
                if (expected.isNotBlank() && actual != expected) {
                    apkFile.delete()
                    dialog.dismiss()
                    MaterialAlertDialogBuilder(activity)
                        .setTitle(R.string.update_download_failed_title)
                        .setMessage(R.string.update_sha_mismatch)
                        .setPositiveButton(R.string.common_confirm, null)
                        .show()
                    return@post
                }
                status.text = activity.getString(R.string.update_installing)
                mainHandler.postDelayed({
                    dialog.dismiss()
                    installApk(activity, apkFile)
                }, 500L)
            }
        }.start()
    }

    private fun installApk(activity: AppCompatActivity, apkFile: File) {
        val uri = FileProvider.getUriForFile(
            activity,
            "${activity.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { activity.startActivity(intent) }
            .onFailure {
                Toast.makeText(activity, R.string.update_install_launch_failed, Toast.LENGTH_LONG).show()
            }
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n <= 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
