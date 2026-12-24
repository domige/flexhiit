package com.flexhiit.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.widget.Toast
import java.util.Locale

/**
 * Timer-engine foreground service.
 *
 * State machine: SET (training) -> REST (between sets) -> next SET -> ... -> FINISHED.
 * (The “next set get ready” voice is triggered during the last prepSec seconds of the REST
 * phase and does not consume extra time.)
 *
 * Voice milestones:
 *  - At each set start: speak the “<plan> training, group X” head line first; after it finishes
 *    (or a length-estimated fallback timeout), run the 3-2-1 countdown. Numbers are spoken every
 *    second in sync with the on-screen stopwatch; at zero speak “Start” and begin training time.
 *  - Near each set end: at 6 seconds remaining speak “Group X ending soon”; during the final
 *    3 seconds speak 3, 2, 1 in sync; at zero speak “End”.
 *  - On entering rest: “<plan> training, group X ended, rest <duration>”.
 *  - prepSec seconds before rest ends: “Group X+1 plan, get ready to start”.
 *  - When everything finishes: “<plan> training fully complete, great work”.
 *
 * Pushes state to [RunActivity] via broadcast intents.
 *
 * @author Nancy Deng
 */
class TimerService : Service() {

    companion object {
        const val CHANNEL_ID = "wt_timer_channel"
        const val NOTIF_ID = 1001

        const val ACTION_START = "com.flexhiit.app.START"
        const val ACTION_PAUSE = "com.flexhiit.app.PAUSE"
        const val ACTION_RESUME = "com.flexhiit.app.RESUME"
        const val ACTION_STOP = "com.flexhiit.app.STOP"

        const val EXTRA_PLAN_ID = "plan_id"

        // Broadcast actions and extras
        const val BC_TICK = "com.flexhiit.app.BC_TICK"
        const val BC_PHASE = "com.flexhiit.app.BC_PHASE"
        const val BC_DONE = "com.flexhiit.app.BC_DONE"
        /** Emitted from onDestroy when the timer service is manually stopped (no completion). */
        const val BC_STOPPED = "com.flexhiit.app.BC_STOPPED"
        const val EXTRA_REMAIN = "remain"
        const val EXTRA_PHASE = "phase"
        const val EXTRA_SET_INDEX = "set_index"
        const val EXTRA_SET_TOTAL = "set_total"
        const val EXTRA_RUNNING = "running"

        /**
         * Process-wide fact: a workout is currently active (including a paused one).
         * MainActivity uses it to disable plan “Start” buttons until completion/manual stop.
         * Set on a successful [startPlan], cleared on [finishPlan] and [onDestroy].
         */
        @JvmStatic
        @Volatile
        var workoutActive: Boolean = false
            internal set

        const val PHASE_IDLE = 0
        const val PHASE_PREP = 1
        const val PHASE_SET = 2
        const val PHASE_REST = 3
        const val PHASE_FINISHED = 4

        /** Seconds counted down before a set starts (3, 2, 1, then timing begins). */
        const val SET_COUNTDOWN_SEC = 3
        /** How many seconds before set end to speak the “ending soon” warning line. */
        const val END_WARN_SEC = 6
        /** During the final seconds, speak 3, 2, 1 one per second (in sync with the stopwatch). */
        const val END_COUNTDOWN_SEC = 3
    }

    private val binder = LocalBinder()
    inner class LocalBinder : Binder() {
        fun getService(): TimerService = this@TimerService
    }

    private lateinit var tts: TtsHelper
    private lateinit var handler: Handler
    private var wakeLock: PowerManager.WakeLock? = null

    private var plan: Plan? = null
    private var prepSec: Int = 20

    // Current state
    private var phase = PHASE_IDLE
    private var setIndex = 0          // Current zero-based group index
    private var phaseRemainMs = 0L    // Milliseconds remaining in the current phase
    private var running = false       // Whether timing is active (not paused)
    private var lastTickElapsed = 0L  // SystemClock.elapsedRealtime() of the last tick
    private var activeElapsedMs = 0L  // Accumulated active timer time (pauses excluded)
    private var prepVoiced = false    // Whether the “get ready” line already played in this rest
    private var endWarnVoiced = false // Whether the “ending soon” line already played in this set
    private var lastEndCountSecond = -1  // Last spoken end-countdown second (3/2/1), avoids repeats

    // —— Per-set start flow: “head announcement -> 3-2-1 -> start” state machine ——
    // 0 = not in the start flow; 1 = speaking the “<plan> training group X” head; 2 = running the 3-2-1 countdown
    private var startStage = 0
    private var headFallbackMs = 0L   // Fallback wait for the head line (prevents a lost TTS callback from stalling)
    private var countdownDelayMs = 0L  // Milliseconds remaining in the 3-2-1 countdown
    private var lastStartCountSecond = -1  // Last spoken start-countdown second (3/2/1)

    override fun onCreate() {
        super.onCreate()
        tts = TtsHelper(this)
        handler = Handler(Looper.getMainLooper())
        createChannel()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wt:timer")
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(
            NOTIF_ID,
            buildNotification(localized().getString(R.string.notif_preparing), timerNotificationName())
        )
        when (intent?.action) {
            ACTION_START -> {
                val planId = intent.getLongExtra(EXTRA_PLAN_ID, -1L)
                startPlan(planId)
            }
            ACTION_PAUSE -> pause()
            ACTION_RESUME -> resume()
            ACTION_STOP -> stopSelf()
        }
        return START_NOT_STICKY
    }

    fun startPlan(planId: Long) {
        val plans = Store.loadPlans(this)
        val p = plans.firstOrNull { it.id == planId }
        if (p == null || p.sets.isEmpty()) {
            Toast.makeText(this, R.string.timer_plan_invalid, Toast.LENGTH_SHORT).show()
            stopSelf()
            return
        }
        plan = p
        prepSec = Store.getPrepSec(this)
        setIndex = 0
        running = true
        activeElapsedMs = 0L
        workoutActive = true

        // First phase: enter the first training set directly
        enterSetPhase(first = true)
        acquireWake()
    }

    /**
     * Enter the “training set” phase. The start flow has two steps so the voice line finishes
     * and the numbers stay in sync with the stopwatch:
     *  1) startStage=1: speak only “<plan> training, group X”, wait for completion (TTS callback) or fallback timeout;
     *  2) startStage=2: run the 3-2-1 countdown, speaking one number per second in sync with the screen;
     *     at zero speak “Start” and officially begin timing the training duration.
     */
    private fun enterSetPhase(first: Boolean) {
        val p = plan ?: return
        val s = p.sets[setIndex]
        phase = PHASE_SET
        phaseRemainMs = s.durationSec * 1000L
        endWarnVoiced = false
        lastEndCountSecond = -1

        // Enter the head-announcement stage
        startStage = 1
        countdownDelayMs = 0L
        lastStartCountSecond = -1
        val speechHead = localized().getString(R.string.tts_group_start, setIndex + 1, p.sets.size, p.name)
        // Fallback duration: estimated from character count (~0.26s/char + 1.2s start/stop pause), clamped to 2.2~7s
        headFallbackMs = (1200L + speechHead.length * 260L).coerceIn(2200L, 7000L)

        // Start the 3-2-1 countdown after the head finishes; the callback runs on the main thread and beginStartCountdown is idempotent
        tts.speak(speechHead, "set_head_$setIndex") {
            beginStartCountdown()
        }

        broadcastPhase()
        updateNotification(
            localized().getString(R.string.notif_group_preparing, setIndex + 1, p.sets.size),
            speechHead
        )
        lastTickElapsed = SystemClock.elapsedRealtime()
        handler.removeCallbacks(tickRunnable)
        handler.post(tickRunnable)
    }

    /** Called when the head announcement ends (or the fallback timeout fires): enter the 3-2-1 countdown stage. Idempotent. */
    private fun beginStartCountdown() {
        if (phase != PHASE_SET || startStage != 1) return
        startStage = 2
        countdownDelayMs = SET_COUNTDOWN_SEC * 1000L
        lastStartCountSecond = -1
        lastTickElapsed = SystemClock.elapsedRealtime()
        broadcastTick()
    }

    /** Enter the “between-set rest” phase. */
    private fun enterRestPhase() {
        val p = plan ?: return
        val s = p.sets[setIndex]
        phase = PHASE_REST
        phaseRemainMs = s.restSec * 1000L
        prepVoiced = false

        val speech = getString(
            R.string.tts_group_finished_rest,
            p.name,
            setIndex + 1,
            formatSpokenDuration(s.restSec)
        )
        tts.speak(speech, "set_end_$setIndex")

        broadcastPhase()
        updateNotification(localized().getString(R.string.notif_group_resting, setIndex + 1), speech)
        lastTickElapsed = SystemClock.elapsedRealtime()
        handler.post(tickRunnable)
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            val now = SystemClock.elapsedRealtime()
            val delta = now - lastTickElapsed
            lastTickElapsed = now
            // The runnable is removed while paused, so every accumulated delta is active time
            // (it still includes the voice prep stages and between-set rests).
            activeElapsedMs += delta

            // Start stage 1: wait for the “<plan> training group X” head voice to finish; only run the fallback timer here, training time is not consumed
            if (phase == PHASE_SET && startStage == 1) {
                headFallbackMs -= delta
                broadcastTick()
                if (headFallbackMs <= 0L) {
                    // Fallback when the TTS callback never arrives: force entry into 3-2-1
                    beginStartCountdown()
                }
                handler.postDelayed(this, 250)
                return
            }

            // Start stage 2: 3-2-1 countdown, speaking each number in sync with the screen stopwatch
            if (phase == PHASE_SET && startStage == 2) {
                countdownDelayMs -= delta
                val cs = kotlin.math.ceil(countdownDelayMs / 1000.0).toInt()
                if (cs in 1..SET_COUNTDOWN_SEC && cs != lastStartCountSecond) {
                    lastStartCountSecond = cs
                    tts.speak("$cs", "set_cd_${setIndex}_$cs")
                }
                broadcastTick()
                if (countdownDelayMs <= 0L) {
                    countdownDelayMs = 0L
                    startStage = 0
                    // The instant 3, 2, 1 completes, speak “Start” and officially begin training timing
                    tts.speak(localized().getString(R.string.tts_start), "set_go_$setIndex")
                    lastTickElapsed = SystemClock.elapsedRealtime()
                    broadcastPhase()
                    val p = plan
                    updateNotification(
                        if (p != null) {
                            localized().getString(R.string.notif_group_training, setIndex + 1, p.sets.size)
                        } else {
                            localized().getString(R.string.notif_training)
                        },
                        localized().getString(R.string.tts_start)
                    )
                }
                handler.postDelayed(this, 250)
                return
            }

            phaseRemainMs -= delta

            // Before the training set ends: at <= END_WARN_SEC seconds speak the “group X ending soon” line early (leave enough time to finish)
            if (phase == PHASE_SET && !endWarnVoiced) {
                val remainSec = (phaseRemainMs / 1000).toInt()
                if (remainSec <= END_WARN_SEC) {
                    endWarnVoiced = true
                    tts.speak(localized().getString(R.string.tts_group_ending_soon, setIndex + 1), "end_warn_$setIndex")
                    updateNotification(
                        localized().getString(R.string.notif_group_ending, setIndex + 1),
                        localized().getString(R.string.notif_ending_soon)
                    )
                }
            }

            // Final 3 seconds: speak 3, 2, 1 one per second in sync with the stopwatch
            if (phase == PHASE_SET && endWarnVoiced) {
                val remainSec = (phaseRemainMs / 1000).toInt().coerceAtLeast(0)
                if (remainSec in 1..END_COUNTDOWN_SEC && remainSec != lastEndCountSecond) {
                    lastEndCountSecond = remainSec
                    tts.speak("$remainSec", "end_cd_${setIndex}_$remainSec")
                }
            }

            // Rest phase: at prepSec seconds remaining, speak the “next set get ready” line (once only)
            if (phase == PHASE_REST && !prepVoiced) {
                val remainSec = (phaseRemainMs / 1000).toInt()
                if (remainSec <= prepSec && setIndex < (plan?.sets?.size ?: 1) - 1) {
                    prepVoiced = true
                    val speech = localized().getString(R.string.tts_next_group_prepare, setIndex + 2)
                    tts.speak(speech, "prep_$setIndex")
                    updateNotification(localized().getString(R.string.notif_prepare_group, setIndex + 2), speech)
                }
            }

            // Broadcast the current remainder
            broadcastTick()

            if (phaseRemainMs <= 0) {
                onPhaseEnd()
            } else {
                handler.postDelayed(this, 250)
            }
        }
    }

    private fun onPhaseEnd() {
        val p = plan ?: return
        handler.removeCallbacks(tickRunnable)
        when (phase) {
            PHASE_SET -> {
                // Countdown reached zero: speak “End”
                tts.speak(localized().getString(R.string.tts_end), "end_go_$setIndex")
                // This training set has ended
                if (setIndex >= p.sets.size - 1) {
                    // Last set ended -> finished
                    finishPlan()
                } else {
                    // Enter the between-set rest
                    enterRestPhase()
                }
            }
            PHASE_REST -> {
                // Rest ended -> next training set
                setIndex++
                enterSetPhase(first = false)
            }
        }
    }

    private fun finishPlan() {
        val p = plan ?: return
        phase = PHASE_FINISHED
        running = false
        // The workout fact ends at completion even though the service lingers ~8s for the closing voice
        workoutActive = false

        // Persist one completed-session record for this plan (shown by right-swiping its card)
        val record = HistoryRecord(
            id = Store.nextHistoryId(this),
            planId = p.id,
            planName = p.name,
            finishedAt = System.currentTimeMillis(),
            durationSec = (activeElapsedMs / 1000L).toInt().coerceAtLeast(0),
            setsCount = p.sets.size
        )
        Store.addHistory(this, record)

        val userName = Store.getUserName(this)
        val speech = if (userName.isNotBlank()) {
            localized().getString(R.string.tts_all_done_named, p.name, userName)
        } else {
            localized().getString(R.string.tts_all_done, p.name)
        }
        tts.speak(speech, "all_done")
        broadcastPhase()
        updateNotification(localized().getString(R.string.notif_training_complete), speech)
        broadcastDone()
        releaseWake()
        // Stop the service automatically after 8 seconds (the notification stays available for viewing)
        handler.postDelayed({ stopSelf() }, 8000)
    }

    fun pause() {
        if (!running) return
        running = false
        handler.removeCallbacks(tickRunnable)
        broadcastTick()
        broadcastPhase()
        updateNotification(localized().getString(R.string.notif_paused), timerNotificationName())
        releaseWake()
    }

    fun resume() {
        if (running || phase == PHASE_IDLE || phase == PHASE_FINISHED) return
        running = true
        acquireWake()
        lastTickElapsed = SystemClock.elapsedRealtime()
        broadcastPhase()
        handler.post(tickRunnable)
    }

    fun isRunning() = running
    fun currentPhase() = phase

    /** Notification subtitle: the custom user name when set, otherwise the branded generic name. */
    private fun timerNotificationName(): String {
        val name = Store.getUserName(this)
        return if (name.isNotBlank()) {
            localized().getString(R.string.timer_notification_name, name)
        } else {
            localized().getString(R.string.timer_notification_name_generic)
        }
    }

    /** Format seconds as a localized spoken duration using the duration string templates (minutes and seconds). */
    private fun formatSpokenDuration(totalSec: Int): String {
        val m = totalSec / 60
        val s = totalSec % 60
        return when {
            m > 0 && s > 0 -> localized().getString(R.string.tts_duration_min_sec, m, s)
            m > 0 -> localized().getString(R.string.tts_duration_min, m)
            else -> localized().getString(R.string.tts_duration_sec, s)
        }
    }

    fun currentRemainSec(): Int {
        if (phase == PHASE_SET) {
            when (startStage) {
                // Head voice is playing: use -1 as the “preparing” sentinel so the UI shows “Ready”
                1 -> return -1
                // 3-2-1 stage: round up so each number (especially 3) stays visible for about 1 second
                2 -> return kotlin.math.ceil(countdownDelayMs / 1000.0).toInt()
                    .coerceIn(1, SET_COUNTDOWN_SEC)
            }
        }
        return (phaseRemainMs / 1000).toInt().coerceAtLeast(0)
    }
    fun currentSetIndex() = setIndex

    // ------- Notifications -------
    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID, localized().getString(R.string.channel_timer_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = localized().getString(R.string.channel_timer_desc) }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(title: String, text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0,
            Intent(this, RunActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(title: String, text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(title, text))
    }

    // ------- Broadcasts -------
    private fun broadcastTick() {
        val i = Intent(BC_TICK)
        i.putExtra(EXTRA_REMAIN, currentRemainSec())
        i.putExtra(EXTRA_RUNNING, running)
        // Carry phase/set info as well, so the workout ball can synchronize within 250ms from TICK alone
        i.putExtra(EXTRA_PHASE, phase)
        i.putExtra(EXTRA_SET_INDEX, setIndex)
        i.putExtra(EXTRA_SET_TOTAL, plan?.sets?.size ?: 0)
        sendBroadcast(i)
    }

    private fun broadcastPhase() {
        val p = plan ?: return
        val i = Intent(BC_PHASE)
        i.putExtra(EXTRA_PHASE, phase)
        i.putExtra(EXTRA_SET_INDEX, setIndex)
        i.putExtra(EXTRA_SET_TOTAL, p.sets.size)
        i.putExtra(EXTRA_RUNNING, running)
        sendBroadcast(i)
    }

    private fun broadcastDone() {
        sendBroadcast(Intent(BC_DONE))
    }

    private fun acquireWake() {
        runCatching {
            if (wakeLock?.isHeld != true) wakeLock?.acquire(30 * 60 * 1000L)
        }
    }
    private fun releaseWake() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        releaseWake()
        tts.shutdown()
        // Manual stop (ACTION_STOP) tears the service down here without a BC_DONE; notify the UI
        workoutActive = false
        sendBroadcast(Intent(BC_STOPPED))
        super.onDestroy()
    }
}
