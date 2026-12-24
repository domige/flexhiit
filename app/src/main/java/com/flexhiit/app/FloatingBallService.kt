package com.flexhiit.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/**
 * Workout floating-ball foreground service: shows the current workout countdown and set
 * information and offers quick controls.
 *
 * It is independent from [CountdownBallService]; both balls can be shown at the same time.
 *
 * Interactions:
 *  - Drag: move the floating ball.
 *  - Single tap: toggle pause/resume (opens the app when the workout is idle).
 *  - Double tap: end the plan and close the ball.
 *  - When the whole workout finishes (BC_DONE), the ball closes automatically.
 *
 * It must run as a foreground service (persistent notification); otherwise the system kills the
 * process as soon as the app goes to background and the ball disappears.
 *
 * @author Nancy Deng
 */
class FloatingBallService : Service() {

    companion object {
        const val ACTION_SHOW = "com.flexhiit.app.FLOAT_SHOW"
        const val ACTION_HIDE = "com.flexhiit.app.FLOAT_HIDE"

        private const val CHANNEL_ID = "wt_float_channel"
        private const val NOTIF_ID = 2001

        /** Double-tap detection window in milliseconds. */
        private const val DOUBLE_TAP_MS = 300L
        /** Delay before auto-closing the ball after the plan ends (leaves time for the voice line). */
        private const val AUTO_CLOSE_DELAY_MS = 6000L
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

    // Currently displayed data
    private var remainSec: Int = -1
    private var phase: Int = TimerService.PHASE_IDLE
    private var setIndex: Int = 0
    private var setTotal: Int = 0
    private var running: Boolean = false

    private val broadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            intent ?: return
            when (intent.action) {
                TimerService.BC_TICK -> {
                    remainSec = intent.getIntExtra(TimerService.EXTRA_REMAIN, -1)
                    running = intent.getBooleanExtra(TimerService.EXTRA_RUNNING, true)
                    // BC_TICK also carries phase info, so a ball started after BC_PHASE still syncs within 250ms
                    phase = intent.getIntExtra(TimerService.EXTRA_PHASE, phase)
                    setIndex = intent.getIntExtra(TimerService.EXTRA_SET_INDEX, setIndex)
                    setTotal = intent.getIntExtra(TimerService.EXTRA_SET_TOTAL, setTotal)
                    updateDisplay()
                }
                TimerService.BC_PHASE -> {
                    phase = intent.getIntExtra(TimerService.EXTRA_PHASE, TimerService.PHASE_IDLE)
                    setIndex = intent.getIntExtra(TimerService.EXTRA_SET_INDEX, 0)
                    setTotal = intent.getIntExtra(TimerService.EXTRA_SET_TOTAL, 0)
                    running = intent.getBooleanExtra(TimerService.EXTRA_RUNNING, true)
                    updateDisplay()
                }
                TimerService.BC_DONE -> {
                    phase = TimerService.PHASE_FINISHED
                    running = false
                    updateDisplay()
                    handler.removeCallbacks(singleTapRunnable)
                    handler.postDelayed({ closeSelf() }, AUTO_CLOSE_DELAY_MS)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createChannel()

        val filter = IntentFilter().apply {
            addAction(TimerService.BC_TICK)
            addAction(TimerService.BC_PHASE)
            addAction(TimerService.BC_DONE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(broadcastReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(broadcastReceiver, filter)
        }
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
                CHANNEL_ID, getString(R.string.channel_workout_ball_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = getString(R.string.channel_workout_ball_desc) }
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
            .setContentTitle(getString(R.string.notif_workout_ball_running))
            .setContentText(getString(R.string.notif_open_app))
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun showBall() {
        if (ballView != null) return // Already showing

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
            y = 120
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

        runCatching { windowManager?.addView(view, params) }
            .onFailure {
                Toast.makeText(this, R.string.common_overlay_permission_off, Toast.LENGTH_SHORT).show()
                closeSelf()
            }
    }

    private fun removeBall() {
        ballView?.let {
            runCatching { windowManager?.removeView(it) }
        }
        ballView = null
        layoutParams = null
    }

    /** Full shutdown: remove the ball, cancel the foreground notification and stop the service. */
    private fun closeSelf() {
        handler.removeCallbacks(singleTapRunnable)
        removeBall()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun updateDisplay() {
        if (ballView == null) return

        // Head voice-announcement phase before each set starts (remain sentinel -1)
        if (phase == TimerService.PHASE_SET && remainSec < 0) {
            tvTimer.text = getString(R.string.run_prepare)
            tvSet.text = getString(R.string.ball_set_progress, setIndex + 1, setTotal)
            ballView?.alpha = 1.0f
            return
        }

        tvTimer.text = if (phase != TimerService.PHASE_IDLE && remainSec >= 0) {
            val m = remainSec / 60
            val s = remainSec % 60
            String.format(Locale.getDefault(), "%02d:%02d", m, s)
        } else {
            getString(R.string.ball_training)
        }

        tvSet.text = when (phase) {
            TimerService.PHASE_SET -> getString(R.string.ball_set_progress, setIndex + 1, setTotal)
            TimerService.PHASE_REST -> getString(R.string.ball_rest_progress, setIndex + 1, setTotal)
            TimerService.PHASE_FINISHED -> getString(R.string.ball_finished)
            else -> getString(R.string.ball_tap_hint)
        }

        ballView?.alpha = if (running || phase == TimerService.PHASE_FINISHED) 1.0f else 0.85f
    }

    /** Single tap: pause/resume during a workout; open the main screen when idle. */
    private fun onSingleTap() {
        if (phase == TimerService.PHASE_IDLE || phase == TimerService.PHASE_FINISHED) {
            val i = Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i)
            return
        }
        val action = if (running) TimerService.ACTION_PAUSE else TimerService.ACTION_RESUME
        runCatching {
            startService(Intent(this, TimerService::class.java).setAction(action))
        }
    }

    /** Double tap: end the plan and close the floating ball. */
    private fun onDoubleTap() {
        runCatching {
            startService(Intent(this, TimerService::class.java).setAction(TimerService.ACTION_STOP))
        }
        Toast.makeText(this, R.string.ball_workout_ended, Toast.LENGTH_SHORT).show()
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
                            // Double tap
                            handler.removeCallbacks(singleTapRunnable)
                            lastTapTime = 0L
                            onDoubleTap()
                        } else {
                            // First tap: delay to wait for a possible second tap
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
        handler.removeCallbacks(singleTapRunnable)
        removeBall()
        runCatching { unregisterReceiver(broadcastReceiver) }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
