package com.flexhitt.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Countdown floating-ball foreground service. It only displays the countdown to the global
 * default target time of day (default 19:00, repeats daily) and rings/vibrates/speaks when the
 * target is reached.
 *
 * It is independent from [FloatingBallService]; both balls can be shown at the same time.
 *
 * Interactions:
 *  - Drag: move the floating ball.
 *  - Single tap: open the app main screen.
 *  - Double tap: close the countdown floating ball.
 *
 * @author Nancy Deng
 */
class CountdownBallService : Service() {

    companion object {
        const val ACTION_SHOW = "com.flexhitt.app.COUNTDOWN_SHOW"
        const val ACTION_HIDE = "com.flexhitt.app.COUNTDOWN_HIDE"

        private const val CHANNEL_ID = "wt_countdown_float_channel"
        private const val NOTIF_ID = 2002
        private const val DOUBLE_TAP_MS = 300L

        /** During the final 5 seconds, switch to “seconds + one decimal” mode. */
        private const val FINAL_COUNTDOWN_MS = 5_000L
        /** Minimum time the ball stays visible after firing (so the ring/vibration can be perceived). */
        private const val MIN_FIRED_VISIBLE_MS = 3_500L
        /** Fallback: force-close the ball 10 seconds after firing regardless of TTS callbacks. */
        private const val FORCE_CLOSE_MS = 10_000L
    }

    private var windowManager: WindowManager? = null
    private var ballView: View? = null
    private lateinit var tvTimer: TextView
    private lateinit var tvSet: TextView
    private var layoutParams: WindowManager.LayoutParams? = null

    private val handler = Handler(Looper.getMainLooper())

    // Drag state
    private var initialX = 0
    private var initialY = 0
    private var touchStartX = 0f
    private var touchStartY = 0f
    private var moved = false

    // Single-tap / double-tap detection
    private var lastTapTime = 0L
    private val singleTapRunnable = Runnable { onSingleTap() }

    // Fire alarm state
    private var tts: TtsHelper? = null
    private var alarmRingtone: Ringtone? = null
    private var firedKeyInProcess: String? = null
    private var firedFlashUntil = 0L
    private var firedAtUptime = 0L

    // Auto-close after the voice announcement; the fallback timeout guarantees the ball always disappears
    private val autoCloseRunnable = Runnable { closeSelf() }

    private val tickRunnable = object : Runnable {
        override fun run() {
            checkCountdownFire()
            updateDisplay()
            // Use high-frequency 100ms refresh in the final 5 seconds to show one decimal; otherwise 1s is enough
            val interval = if (resolveTarget().remainMs in 1..FINAL_COUNTDOWN_MS) 100L else 1000L
            handler.postDelayed(this, interval)
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createChannel()
        tts = TtsHelper(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildNotification())
        when (intent?.action) {
            ACTION_HIDE -> {
                closeSelf()
                return START_NOT_STICKY
            }
            else -> showBall()
        }
        return START_STICKY
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID, localized().getString(R.string.channel_countdown_ball_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = localized().getString(R.string.channel_countdown_ball_desc) }
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val pi = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(localized().getString(R.string.notif_countdown_ball_running))
            .setContentText(localized().getString(R.string.notif_open_app))
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun showBall() {
        if (ballView != null) return

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 12
            y = 360
        }
        layoutParams = params

        val view = LayoutInflater.from(this).inflate(R.layout.floating_ball, null)
        tvTimer = view.findViewById(R.id.tvBallTimer)
        tvSet = view.findViewById(R.id.tvBallSet)
        ballView = view

        runCatching {
            val dot = view.findViewById<View>(R.id.ballDot)
            dot.startAnimation(
                android.view.animation.AnimationUtils.loadAnimation(this, R.anim.ball_dot_pulse)
            )
        }

        view.setOnTouchListener(TouchHandler())
        updateDisplay()
        handler.post(tickRunnable)

        runCatching { windowManager?.addView(view, params) }
            .onFailure {
                Toast.makeText(this, R.string.common_overlay_permission_off, Toast.LENGTH_SHORT).show()
                closeSelf()
            }
    }

    private fun removeBall() {
        handler.removeCallbacks(tickRunnable)
        ballView?.let { runCatching { windowManager?.removeView(it) } }
        ballView = null
        layoutParams = null
    }

    private fun closeSelf() {
        handler.removeCallbacks(singleTapRunnable)
        handler.removeCallbacks(autoCloseRunnable)
        removeBall()
        runCatching { alarmRingtone?.stop() }
        runCatching { tts?.shutdown() }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    // ------- Countdown and fire reminder -------

    private data class TargetInfo(
        val hour: Int,
        val minute: Int,
        val remainMs: Long,
        val isTomorrow: Boolean
    ) {
        val remainSec: Long get() = remainMs / 1000L
    }

    /** Nearest target instant: today's if it has not passed, otherwise the same time tomorrow. */
    private fun resolveTarget(): TargetInfo {
        val (h, m) = Store.getCountdownTarget(this)
        val now = Calendar.getInstance()
        val today = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, h)
            set(Calendar.MINUTE, m)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val diffTodayMs = today.timeInMillis - now.timeInMillis
        return if (diffTodayMs > 0L) {
            TargetInfo(h, m, diffTodayMs, false)
        } else {
            val tomorrow = (today.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, 1) }
            TargetInfo(h, m, tomorrow.timeInMillis - now.timeInMillis, true)
        }
    }

    private fun updateDisplay() {
        if (ballView == null) return

        if (SystemClock.uptimeMillis() < firedFlashUntil) {
            tvTimer.text = "00:00"
            tvTimer.setTextColor(android.graphics.Color.parseColor("#FF7A1F"))
            tvSet.text = localized().getString(R.string.countdown_time_up)
            ballView?.alpha = 1.0f
            return
        }

        val t = resolveTarget()
        if (t.remainMs in 1..FINAL_COUNTDOWN_MS) {
            // Final 5 seconds: switch to “seconds + one decimal” (5.0 -> 0.1), emphasized in orange
            tvTimer.text = String.format(Locale.US, "%.1f", t.remainMs / 1000.0)
            tvTimer.setTextColor(android.graphics.Color.parseColor("#FF7A1F"))
        } else {
            tvTimer.text = formatCountdown(t.remainSec)
            tvTimer.setTextColor(android.graphics.Color.WHITE)
        }
        tvSet.text = if (t.isTomorrow) {
            localized().getString(R.string.countdown_target_tomorrow, t.hour, t.minute)
        } else {
            localized().getString(R.string.countdown_target_today, t.hour, t.minute)
        }
        ballView?.alpha = 1.0f
    }

    private fun formatCountdown(sec: Long): String {
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return if (h > 0) {
            String.format(Locale.getDefault(), "%02d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.getDefault(), "%02d:%02d", m, s)
        }
    }

    private fun checkCountdownFire() {
        val (h, m) = Store.getCountdownTarget(this)
        val now = Calendar.getInstance()
        val todayTarget = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, h)
            set(Calendar.MINUTE, m)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val diffMs = now.timeInMillis - todayTarget.timeInMillis
        if (diffMs < 0 || diffMs > 30_000L) return

        val key = SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Date()) +
                String.format(Locale.getDefault(), "%02d%02d", h, m)
        if (key == firedKeyInProcess) return
        if (Store.getCountdownLastFired(this) == key) return

        firedKeyInProcess = key
        Store.setCountdownLastFired(this, key)
        fireAlarm(h, m)
    }

    private fun fireAlarm(h: Int, m: Int) {
        val now = SystemClock.uptimeMillis()
        firedAtUptime = now
        firedFlashUntil = now + 8000L

        runCatching {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            alarmRingtone?.stop()
            alarmRingtone = RingtoneManager.getRingtone(this, uri)?.apply {
                audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                play()
            }
        }

        runCatching {
            val vib = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            if (vib != null && vib.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vib.vibrate(
                        VibrationEffect.createWaveform(longArrayOf(0, 700, 400, 700, 400, 700), -1)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    vib.vibrate(longArrayOf(0, 700, 400, 700, 400, 700), -1)
                }
            }
        }

        val spoken = if (m == 0) {
            localized().getString(R.string.countdown_fire_message_sharp, h)
        } else {
            localized().getString(R.string.countdown_fire_message, h, m)
        }
        tts?.speak(spoken, "countdown_fire") {
            // Voice announcement completed: ensure the fired screen/ring has shown for at least MIN_FIRED_VISIBLE_MS before auto-closing
            val elapsed = SystemClock.uptimeMillis() - firedAtUptime
            val delay = (MIN_FIRED_VISIBLE_MS - elapsed).coerceAtLeast(0L)
            handler.removeCallbacks(autoCloseRunnable)
            handler.postDelayed(autoCloseRunnable, delay)
        }

        // Fallback: close the ball within at most 10 seconds even if the TTS callback never arrives
        handler.removeCallbacks(autoCloseRunnable)
        handler.postDelayed(autoCloseRunnable, FORCE_CLOSE_MS)

        handler.postDelayed({ runCatching { alarmRingtone?.stop() } }, 8000L)
        updateDisplay()
    }

    private fun onSingleTap() {
        val i = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(i)
    }

    private fun onDoubleTap() {
        Toast.makeText(this, R.string.countdown_ball_closed, Toast.LENGTH_SHORT).show()
        closeSelf()
    }

    /** Drag handling plus single/double-tap detection. */
    private inner class TouchHandler : View.OnTouchListener {
        override fun onTouch(v: View?, event: MotionEvent?): Boolean {
            event ?: return false
            val params = layoutParams ?: return false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchStartX).toInt()
                    val dy = (event.rawY - touchStartY).toInt()
                    if (kotlin.math.abs(dx) > 10 || kotlin.math.abs(dy) > 10) moved = true
                    params.x = initialX + dx
                    params.y = initialY + dy
                    runCatching { windowManager?.updateViewLayout(ballView, params) }
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        val now = SystemClock.uptimeMillis()
                        if (now - lastTapTime < DOUBLE_TAP_MS) {
                            handler.removeCallbacks(singleTapRunnable)
                            lastTapTime = 0L
                            onDoubleTap()
                        } else {
                            lastTapTime = now
                            handler.postDelayed(singleTapRunnable, DOUBLE_TAP_MS)
                        }
                    }
                }
            }
            return true
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        closeSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
