package com.flexhiit.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.app.ActivityManager
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.doOnLayout
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Run screen: large countdown readout, phase label, set progress and motivational hint,
 * plus pause/resume/end controls. State is pushed by [TimerService] through broadcast intents.
 *
 * @author Nancy Deng
 */
class RunActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PLAN_ID = "plan_id"
    }

    private var planId: Long = -1L
    private var plan: Plan? = null

    private lateinit var tvPhase: TextView
    private lateinit var tvTimer: TextView
    private lateinit var tvSet: TextView
    private lateinit var tvHint: TextView
    private lateinit var tvDialHint: TextView
    private lateinit var timerDial: View
    private lateinit var endArc: EndHoldArcView
    private lateinit var ecgRing: EcgRingView
    private lateinit var gestureDetector: GestureDetector

    private var paused = false
    private var currentPhase = TimerService.PHASE_IDLE

    /** True while the long-press end confirmation arc is animating. */
    private var endArmed = false
    private var endAnimator: ValueAnimator? = null

    /** Long-press must hold for this long while the arc sweeps a full circle before ending. */
    private val endHoldDurationMs = 2000L

    /** True when the workout floating ball was auto-started by leaving this screen. */
    private var autoBallLaunched = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            intent ?: return
            when (intent.action) {
                TimerService.BC_TICK -> {
                    val remain = intent.getIntExtra(TimerService.EXTRA_REMAIN, 0)
                    val running = intent.getBooleanExtra(TimerService.EXTRA_RUNNING, true)
                    currentPhase = intent.getIntExtra(TimerService.EXTRA_PHASE, currentPhase)
                    if (remain < 0) {
                        // Head voice-announcement phase before each set starts
                        tvTimer.text = getString(R.string.run_prepare)
                        tvPhase.text = getString(R.string.run_phase_preparing)
                    } else {
                        tvTimer.text = formatSec(remain)
                    }
                    paused = !running
                    updateDialPauseUi()
                }
                TimerService.BC_PHASE -> {
                    val phase = intent.getIntExtra(TimerService.EXTRA_PHASE, TimerService.PHASE_IDLE)
                    currentPhase = phase
                    val setIdx = intent.getIntExtra(TimerService.EXTRA_SET_INDEX, 0)
                    val total = intent.getIntExtra(TimerService.EXTRA_SET_TOTAL, 0)
                    tvSet.text = getString(R.string.run_set_progress, setIdx + 1, total)
                    tvPhase.text = when (phase) {
                        TimerService.PHASE_SET -> getString(R.string.run_phase_training)
                        TimerService.PHASE_REST -> getString(R.string.run_phase_rest)
                        TimerService.PHASE_FINISHED -> getString(R.string.run_phase_finished)
                        else -> "…"
                    }
                    tvHint.text = when (phase) {
                        TimerService.PHASE_SET -> getString(R.string.run_hint_training)
                        TimerService.PHASE_REST -> getString(R.string.run_hint_rest)
                        TimerService.PHASE_FINISHED -> {
                            val userName = Store.getUserName(this@RunActivity)
                            if (userName.isNotBlank()) {
                                getString(R.string.run_hint_finished, userName)
                            } else {
                                getString(R.string.run_hint_finished_generic)
                            }
                        }
                        else -> ""
                    }
                    updateDialPauseUi()
                }
                TimerService.BC_DONE -> {
                    Toast.makeText(ctx, R.string.run_training_complete, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keep the screen on and visible over the lock screen
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        setContentView(R.layout.activity_run)

        tvPhase = findViewById(R.id.tvPhase)
        tvTimer = findViewById(R.id.tvTimer)
        tvSet = findViewById(R.id.tvSet)
        tvHint = findViewById(R.id.tvHint)
        tvDialHint = findViewById(R.id.tvDialHint)
        timerDial = findViewById(R.id.timerDial)
        endArc = findViewById(R.id.endHoldArc)
        ecgRing = findViewById(R.id.ecgRing)

        planId = intent.getLongExtra(EXTRA_PLAN_ID, -1L)
        plan = Store.loadPlans(this).firstOrNull { it.id == planId }

        // When cold-started from a launcher shortcut the plan may already be deleted: fall back to MainActivity instead of running empty
        if (plan == null) {
            Toast.makeText(this, R.string.run_plan_missing, Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            finish()
            return
        }

        findViewById<TextView>(R.id.tvPlanName).text = plan!!.name

        // Dial gestures: light tap = pause/resume; long press + hold = sweep arc then end.
        gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                togglePause()
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                armEndGesture()
            }
        })
        timerDial.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
            // Releasing the finger before the 2s sweep completes cancels the end action
            if (event.action == MotionEvent.ACTION_UP || event.action == MotionEvent.ACTION_CANCEL) {
                if (endArmed) cancelEndGesture()
            }
            true
        }

        beautifyTimerDigits()

        // Pressing Back returns to the main screen but hands the running workout to the
        // floating ball, exactly like Home/Recents (the timer service is never stopped).
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                maybeShowWorkoutBall()
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        })

        // Start the service
        val svc = Intent(this, TimerService::class.java)
            .setAction(TimerService.ACTION_START)
            .putExtra(TimerService.EXTRA_PLAN_ID, planId)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(svc)
        } else {
            startService(svc)
        }
    }

    override fun onStart() {
        super.onStart()
        val f = IntentFilter().apply {
            addAction(TimerService.BC_TICK)
            addAction(TimerService.BC_PHASE)
            addAction(TimerService.BC_DONE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, f, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(receiver, f)
        }
    }

    override fun onStop() {
        super.onStop()
        runCatching { unregisterReceiver(receiver) }
    }

    override fun onResume() {
        super.onResume()
        // Returning to the full-screen run page: withdraw the auto-shown floating ball so the
        // timer is not shown twice (the TimerService itself keeps running untouched).
        if (autoBallLaunched) {
            autoBallLaunched = false
            runCatching {
                startService(
                    Intent(this, FloatingBallService::class.java)
                        .setAction(FloatingBallService.ACTION_HIDE)
                )
            }
        }
    }

    /**
     * Home / Recents switches the app to background: hand the running workout over to the
     * floating-ball mode so timing and controls stay visible above other apps.
     */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        maybeShowWorkoutBall()
    }

    private fun maybeShowWorkoutBall() {
        val active = currentPhase == TimerService.PHASE_SET ||
                currentPhase == TimerService.PHASE_REST ||
                currentPhase == TimerService.PHASE_PREP
        if (!active) return
        if (isMyServiceRunning(FloatingBallService::class.java)) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            // No overlay permission yet: the trampoline asks for it and then shows the ball
            // WITHOUT restarting the already-running TimerService.
            startActivity(
                Intent(this, ShortcutDispatcherActivity::class.java)
                    .setAction(ShortcutDispatcherActivity.ACTION_SHOW_WORKOUT_BALL)
            )
            return
        }

        val ball = Intent(this, FloatingBallService::class.java)
            .setAction(FloatingBallService.ACTION_SHOW)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(ball)
        } else {
            startService(ball)
        }
        autoBallLaunched = true
    }

    @Suppress("DEPRECATION")
    private fun isMyServiceRunning(serviceClass: Class<*>): Boolean {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        return am.getRunningServices(Int.MAX_VALUE)
            ?.any { it.service.className == serviceClass.name } == true
    }

    /** Reflect the paused/running state on the dial itself (dimmed + hint swap). */
    private fun updateDialPauseUi() {
        if (!::timerDial.isInitialized) return
        if (endArmed) return // The long-press hint owns the label while the end arc is showing
        timerDial.animate().alpha(if (paused) 0.72f else 1f).setDuration(160).start()
        if (::ecgRing.isInitialized) ecgRing.setRunning(!paused)
        tvDialHint.text = if (paused) {
            getString(R.string.run_dial_paused)
        } else {
            getString(R.string.run_dial_tap_hint)
        }
    }

    /** Light tap on the dial: pause or resume the running workout. */
    private fun togglePause() {
        if (currentPhase == TimerService.PHASE_IDLE ||
            currentPhase == TimerService.PHASE_FINISHED ||
            endArmed
        ) {
            return
        }
        val action = if (paused) TimerService.ACTION_RESUME else TimerService.ACTION_PAUSE
        startService(Intent(this, TimerService::class.java).setAction(action))
    }

    /** Long-press detected: reveal the arc and start the 2-second clockwise sweep. */
    private fun armEndGesture() {
        if (currentPhase == TimerService.PHASE_IDLE ||
            currentPhase == TimerService.PHASE_FINISHED ||
            endArmed
        ) {
            return
        }
        endArmed = true
        timerDial.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        tvDialHint.text = getString(R.string.run_dial_ending)
        timerDial.animate().alpha(1f).setDuration(120).start()

        endArc.progress = 0f
        endArc.visibility = View.VISIBLE
        endArc.animate().alpha(1f).setDuration(160).start()

        endAnimator?.cancel()
        endAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = endHoldDurationMs
            addUpdateListener { anim -> endArc.progress = anim.animatedValue as Float }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    // A cancel() (finger released early) flips endArmed back to false first
                    if (endArmed && !isFinishing) completeEndGesture()
                }
            })
            start()
        }
    }

    /** Finger lifted before the sweep completed: hide the arc and keep the workout running. */
    private fun cancelEndGesture() {
        endArmed = false
        endAnimator?.cancel()
        endArc.animate().cancel()
        endArc.visibility = View.GONE
        endArc.progress = 0f
        updateDialPauseUi()
    }

    /** Full circle drawn: give confirmation feedback and stop the workout. */
    private fun completeEndGesture() {
        endArmed = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            timerDial.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        } else {
            timerDial.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
        endArc.animate().alpha(0f).setDuration(180).withEndAction {
            endArc.visibility = View.GONE
            endArc.progress = 0f
        }.start()
        startService(Intent(this, TimerService::class.java).setAction(TimerService.ACTION_STOP))
        finish()
    }

    override fun onDestroy() {
        endAnimator?.cancel()
        super.onDestroy()
    }

    /**
     * Give the big readout a subtle vertical white-to-warm gradient on top of the orange glow
     * defined in XML, making the digits look like a lit sport timer.
     */
    private fun beautifyTimerDigits() {
        tvTimer.doOnLayout { v ->
            val h = v.height.toFloat().coerceAtLeast(1f)
            tvTimer.paint.shader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(Color.WHITE, Color.parseColor("#FFE3C2")),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            tvTimer.invalidate()
        }
    }

    private fun formatSec(total: Int): String {
        val m = total / 60
        val s = total % 60
        return String.format(Locale.getDefault(), "%02d:%02d", m, s)
    }
}

/**
 * Bright confirmation arc drawn clockwise from 12 o'clock while the user long-presses the
 * timer dial. [progress] goes 0..1 over the two-second hold; a faint full-circle track keeps
 * the gesture legible before the sweep starts.
 *
 * @author Nancy Deng
 */
class EndHoldArcView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density

    // Align the sweep with the orange ring stroke in bg_timer_ring (center ~11.5dp from edge)
    private val arcInset = 9f * density
    private val arcStroke = 5f * density

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = arcStroke
        color = Color.parseColor("#26FFFFFF")
    }

    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = arcStroke
        color = Color.parseColor("#FFFF9A3D")
        setShadowLayer(16f * density, 0f, 0f, Color.parseColor("#D9FF6A1A"))
    }

    /** Sweep fraction in 0..1. */
    var progress: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val rect = RectF(arcInset, arcInset, width - arcInset, height - arcInset)
        canvas.drawOval(rect, trackPaint)
        if (progress > 0f) {
            // Start at 12 o'clock (-90 degrees) and sweep clockwise
            canvas.drawArc(rect, -90f, 360f * progress, false, arcPaint)
        }
    }
}

/**
 * ECG-style ornament that travels along the timer ring.
 *
 * A short P-Q-R-S-T heartbeat trace is mapped onto an arc-length window of the circle and
 * glides clockwise once per revolution; the R spike carries a soft glowing pulse dot.
 * The view is decoration-only (it never consumes touch input), freezes while the workout
 * is paused, and renders a single static trace when system animations are disabled.
 *
 * @author Nancy Deng
 */
class EcgRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private fun dp(value: Float) = value * density

    // Center of the orange ring stroke in bg_timer_ring: 10dp item inset + 3dp stroke / 2.
    private val ringInset = dp(11.5f)

    // Radial height of the R spike; the whole waveform stays inside the 300dp dial.
    private val waveAmp = dp(9f)

    // Fraction of the circumference occupied by one heartbeat window.
    private val windowFraction = 0.22f

    // Seconds for the heartbeat window to travel one full turn.
    private val revolutionSec = 5.2f

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = dp(5.5f)
        color = Color.parseColor("#59FF6A1A")
    }

    private val tracePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = dp(2f)
        color = Color.parseColor("#FFF7EE")
        setShadowLayer(dp(7f), 0f, 0f, Color.parseColor("#B3FF7A1F"))
    }

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#33FF8A3D")
    }

    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
        setShadowLayer(dp(10f), 0f, 0f, Color.parseColor("#E6FF5A1F"))
    }

    private val tracePath = Path()

    /** Head/centre position of the travelling window, in 0..1 turns. */
    private var phase = 0.08f
    private var animator: ValueAnimator? = null
    private var running = true

    init {
        // shadowLayer blurred glow is most reliable with a software layer.
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        isClickable = false
        isFocusable = false
    }

    /** Freeze the ornament (workout paused) or resume its clockwise glide. */
    fun setRunning(value: Boolean) {
        if (running == value) return
        running = value
        if (isAttachedToWindow) {
            if (value) startAnimation() else stopAnimation()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (running) startAnimation()
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        super.onDetachedFromWindow()
    }

    private fun startAnimation() {
        if (animator?.isRunning == true) return
        val scale = Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        )
        if (scale == 0f) {
            // Accessibility: animations off -> show one static heartbeat trace.
            invalidate()
            return
        }
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = (revolutionSec * 1000f / scale).toLong()
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { animation ->
                phase = animation.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopAnimation() {
        animator?.cancel()
        animator = null
    }

    /** One P-Q-R-S-T cycle over x in 0..1; returns signed radial displacement (-1..1). */
    private fun ecg(x: Float): Float {
        if (x < 0f || x > 1f) return 0f
        var v = 0f
        v += gauss(x, 0.180f, 0.030f, 0.16f)  // P wave
        v += gauss(x, 0.375f, 0.010f, -0.16f) // Q dip
        v += gauss(x, 0.420f, 0.008f, 1.00f)  // R spike
        v += gauss(x, 0.462f, 0.012f, -0.30f) // S dip
        v += gauss(x, 0.700f, 0.052f, 0.26f)  // T wave
        return v
    }

    private fun gauss(x: Float, center: Float, width: Float, amplitude: Float): Float {
        val d = (x - center) / width
        return amplitude * exp(-0.5f * d * d)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w / 2f
        val cy = h / 2f
        val radius = minOf(w, h) / 2f - ringInset

        val twoPi = (2.0 * Math.PI).toFloat()
        val windowAngle = windowFraction * twoPi
        // Window centre travels clockwise with phase, starting near 12 o'clock.
        val centerAngle = (-Math.PI / 2.0).toFloat() + phase * twoPi
        val startAngle = centerAngle - windowAngle / 2f

        val samples = 160
        tracePath.reset()
        for (i in 0..samples) {
            val x = i.toFloat() / samples
            val angle = startAngle + x * windowAngle
            val r = radius + waveAmp * ecg(x)
            val px = cx + cos(angle) * r
            val py = cy + sin(angle) * r
            if (i == 0) tracePath.moveTo(px, py) else tracePath.lineTo(px, py)
        }

        // Soft wide orange glow underneath the crisp warm-white trace.
        canvas.drawPath(tracePath, glowPaint)
        canvas.drawPath(tracePath, tracePaint)

        // Glowing pulse dot riding the R spike (x = 0.42 in the ECG window).
        val rAngle = startAngle + 0.420f * windowAngle
        val rr = radius + waveAmp * ecg(0.420f)
        val dotX = cx + cos(rAngle) * rr
        val dotY = cy + sin(rAngle) * rr
        canvas.drawCircle(dotX, dotY, dp(7f), haloPaint)
        canvas.drawCircle(dotX, dotY, dp(2.6f), corePaint)
    }
}
