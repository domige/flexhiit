package com.flexhiit.app

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Online version checker for FlexHIIT.
 *
 * The official manifest lives in this repository at
 * `update/flexhiit-version.json` and is served raw from GitHub; the APK itself
 * is a GitHub Releases asset. Forks should point [MANIFEST_URL] at their own
 * manifest.
 * Manifest example:
 * {
 *   "versionCode": 8,
 *   "versionName": "1.7",
 *   "apkUrl": "https://github.com/domige/flexhiit/releases/download/v1.7/FlexHIIT-1.7.apk",
 *   "downloadPage": "https://github.com/domige/flexhiit/releases/latest",
 *   "sizeBytes": 7517429,
 *   "sha256": "...",
 *   "notes": "What is new in this release...",
 *   "publishedAt": "2026-12-27"
 * }
 *
 * @author Nancy Deng
 */
object UpdateChecker {

    /** Official GitHub-hosted version manifest (raw file on `main`). */
    const val MANIFEST_URL =
        "https://raw.githubusercontent.com/domige/flexhiit/main/update/flexhiit-version.json"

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
