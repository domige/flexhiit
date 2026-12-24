package com.flexhiit.app

/**
 * Domain model and lightweight persistence layer for FlexHIIT. This file defines
 * [SetItem] and [Plan], which serialize to JSON, and the [Store] object that keeps the
 * plan list plus all user preferences (prep seconds, countdown target and language) in
 * a single SharedPreferences file.
 *
 * @author Nancy Deng
 */

import org.json.JSONArray
import org.json.JSONObject

/** One workout set: training duration in seconds plus the rest interval after it in seconds. */
data class SetItem(
    var durationSec: Int,
    var restSec: Int
)

/** A workout plan with a daily start time and an ordered list of sets. */
data class Plan(
    var id: Long,
    var name: String,
    var startTime: String,      // "HH:mm"
    var sets: MutableList<SetItem>
) {
    fun totalSec(): Long {
        var t = 0L
        for (s in sets) t += s.durationSec + s.restSec
        return t
    }

    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("id", id)
        o.put("name", name)
        o.put("startTime", startTime)
        val arr = JSONArray()
        for (s in sets) {
            val so = JSONObject()
            so.put("d", s.durationSec)
            so.put("r", s.restSec)
            arr.put(so)
        }
        o.put("sets", arr)
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): Plan {
            val sets = mutableListOf<SetItem>()
            val arr = o.getJSONArray("sets")
            for (i in 0 until arr.length()) {
                val so = arr.getJSONObject(i)
                sets.add(SetItem(so.getInt("d"), so.getInt("r")))
            }
            return Plan(
                o.getLong("id"),
                o.getString("name"),
                o.getString("startTime"),
                sets
            )
        }
    }
}

/**
 * One completed workout session of a [Plan]. Records live in a global history list and are
 * queried per plan, so right-swiping a plan card on the home screen can show that plan's
 * past sessions. The plan name is snapshotted so old records stay readable after a rename.
 */
data class HistoryRecord(
    var id: Long,
    var planId: Long,
    var planName: String,      // Plan name captured at completion time
    var finishedAt: Long,      // Epoch millis when the full plan finished
    var durationSec: Int,      // Active timer seconds (pauses excluded; work/rest/prep included)
    var setsCount: Int         // Number of sets completed
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("id", id)
        o.put("planId", planId)
        o.put("planName", planName)
        o.put("finishedAt", finishedAt)
        o.put("durationSec", durationSec)
        o.put("setsCount", setsCount)
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): HistoryRecord = HistoryRecord(
            o.getLong("id"),
            o.getLong("planId"),
            o.getString("planName"),
            o.getLong("finishedAt"),
            o.getInt("durationSec"),
            o.getInt("setsCount")
        )
    }
}

/** Lightweight persistence: stores the plan list and settings as JSON in SharedPreferences. */
object Store {
    private const val PREF = "wt_pref"
    private const val KEY_PLANS = "plans"
    private const val KEY_HISTORY = "workout_history"
    private const val KEY_PREP_SEC = "prep_sec"
    private const val KEY_LAST_PLAN = "last_plan_id"
    private const val KEY_LANGUAGE = "app_language"
    private const val KEY_USER_NAME = "user_name"
    private const val KEY_COUNTDOWN_HOUR = "countdown_hour"
    private const val KEY_COUNTDOWN_MIN = "countdown_min"
    private const val KEY_COUNTDOWN_ON = "countdown_on"
    private const val KEY_COUNTDOWN_LAST_FIRED = "countdown_last_fired"

    /** Upper bound of kept history records; oldest records are pruned after each insert. */
    private const val MAX_HISTORY_RECORDS = 500

    private fun pref(ctx: android.content.Context) =
        ctx.getSharedPreferences(PREF, android.content.Context.MODE_PRIVATE)

    fun loadPlans(ctx: android.content.Context): MutableList<Plan> {
        val raw = pref(ctx).getString(KEY_PLANS, "[]") ?: "[]"
        val arr = JSONArray(raw)
        val list = mutableListOf<Plan>()
        for (i in 0 until arr.length()) {
            list.add(Plan.fromJson(arr.getJSONObject(i)))
        }
        return list
    }

    fun savePlans(ctx: android.content.Context, plans: List<Plan>) {
        val arr = JSONArray()
        for (p in plans) arr.put(p.toJson())
        pref(ctx).edit().putString(KEY_PLANS, arr.toString()).apply()
    }

    fun nextId(ctx: android.content.Context): Long {
        var max = 0L
        for (p in loadPlans(ctx)) if (p.id > max) max = p.id
        return max + 1
    }

    // ------- Workout history (completed sessions, global list queried per plan) -------

    fun loadHistory(ctx: android.content.Context): MutableList<HistoryRecord> {
        val raw = pref(ctx).getString(KEY_HISTORY, "[]") ?: "[]"
        val arr = JSONArray(raw)
        val list = mutableListOf<HistoryRecord>()
        for (i in 0 until arr.length()) {
            list.add(HistoryRecord.fromJson(arr.getJSONObject(i)))
        }
        return list
    }

    fun saveHistory(ctx: android.content.Context, records: List<HistoryRecord>) {
        val arr = JSONArray()
        for (r in records) arr.put(r.toJson())
        pref(ctx).edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    /** Append a finished session and prune the oldest records beyond [MAX_HISTORY_RECORDS]. */
    fun addHistory(ctx: android.content.Context, record: HistoryRecord) {
        val list = loadHistory(ctx)
        list.add(record)
        val trimmed = if (list.size > MAX_HISTORY_RECORDS) {
            list.sortedByDescending { it.finishedAt }
                .take(MAX_HISTORY_RECORDS)
                .sortedBy { it.finishedAt }
                .toMutableList()
        } else {
            list
        }
        saveHistory(ctx, trimmed)
    }

    /** All completed sessions of one plan, newest first. */
    fun getHistoryForPlan(ctx: android.content.Context, planId: Long): List<HistoryRecord> =
        loadHistory(ctx).filter { it.planId == planId }.sortedByDescending { it.finishedAt }

    /** Delete all history records of one plan (used by the clear-history action). */
    fun clearHistoryForPlan(ctx: android.content.Context, planId: Long) {
        saveHistory(ctx, loadHistory(ctx).filter { it.planId != planId })
    }

    fun nextHistoryId(ctx: android.content.Context): Long {
        var max = 0L
        for (r in loadHistory(ctx)) if (r.id > max) max = r.id
        return max + 1
    }

    /** Pre-start prep announcement window in seconds; default 20. */
    fun getPrepSec(ctx: android.content.Context): Int =
        pref(ctx).getInt(KEY_PREP_SEC, 20)

    fun setPrepSec(ctx: android.content.Context, v: Int) {
        pref(ctx).edit().putInt(KEY_PREP_SEC, v).apply()
    }

    /**
     * Preferred app/TTS language tag: "" (follow the system, default), "zh", "en" or "ja".
     * An empty value means "no explicit choice yet" — the UI layer resolves the device locale
     * itself (see [CrashHandler] / SettingsActivity) and maps it to zh/en/ja, falling back to
     * Simplified Chinese when the system language is none of the three.
     */
    fun getLanguage(ctx: android.content.Context): String =
        pref(ctx).getString(KEY_LANGUAGE, "") ?: ""

    fun setLanguage(ctx: android.content.Context, tag: String) {
        pref(ctx).edit().putString(KEY_LANGUAGE, tag).apply()
    }

    /** Custom user/display name used on the run screen, notifications and voice greetings. */
    fun getUserName(ctx: android.content.Context): String =
        pref(ctx).getString(KEY_USER_NAME, "")?.trim().orEmpty()

    fun setUserName(ctx: android.content.Context, name: String) {
        pref(ctx).edit().putString(KEY_USER_NAME, name.trim()).apply()
    }

    // ------- Countdown-ball target: global default time of day, repeats daily (default 19:00) -------

    /** Default target time of day in 24h format, fixed at 19:00. */
    const val DEFAULT_TARGET_HOUR = 19
    const val DEFAULT_TARGET_MINUTE = 0

    /**
     * Global target time of day (HH:mm), always non-null: falls back to the default 19:00
     * when the user has not set one or the stored values are invalid. The ball always counts
     * down to the nearest occurrence of this time (today if it has not passed, tomorrow otherwise).
     */
    fun getCountdownTarget(ctx: android.content.Context): Pair<Int, Int> {
        val h = pref(ctx).getInt(KEY_COUNTDOWN_HOUR, DEFAULT_TARGET_HOUR)
        val m = pref(ctx).getInt(KEY_COUNTDOWN_MIN, DEFAULT_TARGET_MINUTE)
        if (h < 0 || h > 23 || m < 0 || m > 59) {
            return DEFAULT_TARGET_HOUR to DEFAULT_TARGET_MINUTE
        }
        return h to m
    }

    /** Set the global target time of day. */
    fun setCountdownTarget(ctx: android.content.Context, h: Int, m: Int) {
        pref(ctx).edit()
            .putBoolean(KEY_COUNTDOWN_ON, true)
            .putInt(KEY_COUNTDOWN_HOUR, h)
            .putInt(KEY_COUNTDOWN_MIN, m)
            .apply()
    }

    /** Last target instant that already fired (key format yyyyMMddHHmm), used for de-duplication. */
    fun getCountdownLastFired(ctx: android.content.Context): String? =
        pref(ctx).getString(KEY_COUNTDOWN_LAST_FIRED, null)

    fun setCountdownLastFired(ctx: android.content.Context, key: String) {
        pref(ctx).edit().putString(KEY_COUNTDOWN_LAST_FIRED, key).apply()
    }
}
