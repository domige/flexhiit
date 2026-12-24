package com.flexhiit.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Resolve the effective language tag ("zh"/"en"/"ja"). An empty stored preference means
 * "follow the system": the device locale is inspected and mapped to zh/en/ja, with
 * Simplified Chinese as the fallback for every unsupported system language.
 *
 * @author Nancy Deng
 */
fun resolveLanguageTag(ctx: android.content.Context): String {
    val stored = Store.getLanguage(ctx)
    if (stored == "zh" || stored == "en" || stored == "ja") return stored
    val sys = Locale.getDefault().language
    return when (sys) {
        "en" -> "en"
        "ja" -> "ja"
        else -> "zh"
    }
}

/** Map a resolved tag ("zh"/"en"/"ja") to its [Locale]. */
fun localeForTag(tag: String): Locale = when (tag) {
    "en" -> Locale.US
    "ja" -> Locale.JAPANESE
    else -> Locale.SIMPLIFIED_CHINESE
}

/**
 * Return a [Context] whose configuration locale follows the effective language preference.
 * Services are not recreated by AppCompatDelegate.setApplicationLocales, so their plain
 * getString() would keep resolving voice/notification resources in the old language after an
 * in-app switch. Resolving strings through this wrapper makes the very next announcement use
 * the new language without restarting the service.
 */
fun Context.localized(): Context {
    val locale = localeForTag(resolveLanguageTag(this))
    val config = android.content.res.Configuration(resources.configuration)
    config.setLocale(locale)
    return createConfigurationContext(config)
}

/**
 * Wrapper around the on-device system [TextToSpeech] engine used for voice coaching.
 * - Initialization is asynchronous: calls to [speak] before init completes are queued and then
 *   flushed in enqueue order once ready, so the first announcement right after service creation
 *   is never dropped.
 * - On init failure or when the selected language is unavailable, completion callbacks are still
 *   released so the caller's state machine cannot deadlock.
 * - Uses the SYSTEM_ALARM audio stream so the voice is not muted by media volume.
 * - Supports registering a per-utterance completion callback (always dispatched on the main thread).
 *
 * The spoken language follows the in-app preference stored in [Store] ("zh"/"en"/"ja").
 *
 * @author Nancy Deng
 */
class TtsHelper(ctx: Context) {

    private data class PendingUtterance(
        val text: String,
        val id: String,
        val onDone: (() -> Unit)?
    )

    private val appContext: Context = ctx.applicationContext

    private var tts: TextToSpeech? = null
    private var ready = false
    private var initFailed = false
    private var languageAvailable = false
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Language tag currently applied to the engine ("zh"/"en"/"ja"); null until first apply. */
    private var appliedTag: String? = null

    /** Queue of utterances waiting for TTS readiness. */
    private val pending = mutableListOf<PendingUtterance>()

    /** utteranceId -> completion/error callback; removed immediately after dispatch. */
    private val doneCallbacks = mutableMapOf<String, () -> Unit>()

    init {
        tts = TextToSpeech(appContext) { status ->
            val t = tts
            if (status == TextToSpeech.SUCCESS && t != null) {
                applyLanguage(t)
                t.setSpeechRate(1.05f)
                t.setPitch(1.0f)
                // Route through the alarm/notification stream
                runCatching {
                    val am = appContext.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                    am.setStreamVolume(android.media.AudioManager.STREAM_ALARM,
                        am.getStreamMaxVolume(android.media.AudioManager.STREAM_ALARM), 0)
                }
                t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}

                    override fun onDone(utteranceId: String?) {
                        dispatchDone(utteranceId)
                    }

                    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
                    override fun onError(utteranceId: String?) {
                        // Release the callback even on error so callers never wait forever
                        dispatchDone(utteranceId)
                    }
                })
                ready = true
                flushPending()
            } else {
                // Initialization failed: stop trying to speak and release every waiting callback
                initFailed = true
                failAllPending()
            }
        }
    }

    /**
     * Apply the in-app preferred language to the engine. Called once on init and again before
     * each utterance when the user switched language while a workout/countdown service is alive,
     * so the new language takes effect on the very next announcement without restarting the service.
     */
    private fun applyLanguage(t: TextToSpeech) {
        val tag = resolveLanguageTag(appContext)
        val locale = localeForTag(tag)
        val res = t.setLanguage(locale)
        languageAvailable = res != TextToSpeech.LANG_MISSING_DATA &&
                res != TextToSpeech.LANG_NOT_SUPPORTED
        appliedTag = tag
    }

    /** Re-apply the engine language if the stored preference changed since the last utterance. */
    private fun refreshLanguageIfNeeded(t: TextToSpeech) {
        val tag = Store.getLanguage(appContext)
        if (tag != appliedTag) applyLanguage(t)
    }

    private fun flushPending() {
        val items = synchronized(pending) {
            val copy = pending.toList()
            pending.clear()
            copy
        }
        items.forEach { req ->
            speakNow(req.text, req.id, req.onDone)
        }
    }

    private fun failAllPending() {
        val items = synchronized(pending) {
            val copy = pending.toList()
            pending.clear()
            copy
        }
        items.forEach { req ->
            if (req.onDone != null) mainHandler.post(req.onDone)
        }
    }

    private fun dispatchDone(utteranceId: String?) {
        if (utteranceId == null) return
        val cb = synchronized(doneCallbacks) { doneCallbacks.remove(utteranceId) }
        if (cb != null) mainHandler.post(cb)
    }

    fun isLanguageAvailable() = languageAvailable

    fun speak(text: String, utteranceId: String, onDone: (() -> Unit)? = null) {
        when {
            ready -> speakNow(text, utteranceId, onDone)
            initFailed -> {
                // TTS unavailable: release immediately so the workout flow does not get stuck
                if (onDone != null) mainHandler.post(onDone)
            }
            else -> synchronized(pending) {
                // Initializing: queue and flush once ready
                pending.add(PendingUtterance(text, utteranceId, onDone))
            }
        }
    }

    private fun speakNow(text: String, utteranceId: String, onDone: (() -> Unit)?) {
        val t = tts
        if (t == null) {
            if (onDone != null) mainHandler.post(onDone)
            return
        }
        // Pick up a language switch made in Settings while this service stays alive
        refreshLanguageIfNeeded(t)
        if (onDone != null) {
            synchronized(doneCallbacks) { doneCallbacks[utteranceId] = onDone }
        }
        val ok = runCatching {
            t.speak(text, TextToSpeech.QUEUE_ADD, null, utteranceId)
        }.getOrDefault(TextToSpeech.ERROR)
        if (ok == TextToSpeech.ERROR) {
            synchronized(doneCallbacks) { doneCallbacks.remove(utteranceId) }
            if (onDone != null) mainHandler.post(onDone)
        }
    }

    fun stop() {
        runCatching { tts?.stop() }
    }

    fun shutdown() {
        synchronized(pending) { pending.clear() }
        synchronized(doneCallbacks) { doneCallbacks.clear() }
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        ready = false
        initFailed = true
    }
}
