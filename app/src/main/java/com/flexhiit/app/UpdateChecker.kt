package com.flexhiit.app

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Online version checker for FlexHIIT.
 *
 * Self-host your release manifest and set [MANIFEST_URL] to it before shipping.
 * Manifest example:
 * {
 *   "versionCode": 6,
 *   "versionName": "1.5",
 *   "apkUrl": "https://<your-host>/FlexHIIT-1.5.apk",
 *   "downloadPage": "https://<your-host>/download.html",
 *   "sizeBytes": 7517429,
 *   "sha256": "...",
 *   "notes": "What is new in this release...",
 *   "publishedAt": "2026-12-24"
 * }
 *
 * @author Nancy Deng
 */
object UpdateChecker {

    /** TODO: replace with your own hosted version-manifest URL. */
    const val MANIFEST_URL =
        "https://example.com/flexhiit-version.json"

    data class UpdateInfo(
        val versionCode: Int,
        val versionName: String,
        val apkUrl: String,
        val downloadPage: String,
        val sizeBytes: Long,
        val sha256: String,
        val notes: String,
        val publishedAt: String
    )

    /** Currently installed version code (versionCode); returns 0 on failure. */
    fun currentVersionCode(context: Context): Long = runCatching {
        val pi = context.packageManager.getPackageInfo(context.packageName, 0)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            pi.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            pi.versionCode.toLong()
        }
    }.getOrDefault(0L)

    /** Currently installed version name (versionName); falls back to "1.0" on failure. */
    fun currentVersionName(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: "1.0"

    /**
     * Synchronously fetch and parse the manifest (callers must run it on a background thread).
     * Any network/parse error is thrown for the UI layer to report uniformly.
     */
    fun fetchLatest(): UpdateInfo {
        val conn = (URL(MANIFEST_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 10_000
            instanceFollowRedirects = true
            setRequestProperty("Cache-Control", "no-cache")
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream
            else conn.errorStream ?: throw IllegalStateException("HTTP $code")
            val body = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(body)
            return UpdateInfo(
                versionCode = json.getInt("versionCode"),
                versionName = json.getString("versionName"),
                apkUrl = json.optString("apkUrl"),
                downloadPage = json.optString("downloadPage"),
                sizeBytes = json.optLong("sizeBytes", 0L),
                sha256 = json.optString("sha256"),
                notes = json.optString("notes", ""),
                publishedAt = json.optString("publishedAt", "")
            )
        } finally {
            conn.disconnect()
        }
    }
}
