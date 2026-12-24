package com.flexhiit.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast

/**
 * Transparent trampoline Activity that receives launcher shortcuts and has no UI of its own.
 *
 * Two entry points:
 *  - [ACTION_OPEN_WORKOUT_FLOAT]: open the “workout floating ball”. When several workout plans
 *    exist, a plan picker is shown first; after selection the corresponding [TimerService] starts
 *    and the workout ball appears.
 *  - [ACTION_OPEN_COUNTDOWN_FLOAT]: directly open the “countdown floating ball”
 *    ([CountdownBallService]).
 *
 * Both require the SYSTEM_ALERT_WINDOW permission; when it is missing the user is sent to the
 * system permission page and the original action continues after returning.
 *
 * @author Nancy Deng
 */
class ShortcutDispatcherActivity : Activity() {

    companion object {
        const val ACTION_OPEN_FLOAT = "com.flexhiit.app.OPEN_FLOAT"
        const val ACTION_OPEN_WORKOUT_FLOAT = "com.flexhiit.app.OPEN_WORKOUT_FLOAT"
        const val ACTION_OPEN_COUNTDOWN_FLOAT = "com.flexhiit.app.OPEN_COUNTDOWN_FLOAT"

        /**
         * Attach the workout floating ball to an already-running [TimerService] (used when the
         * user minimizes the Run screen). Unlike [ACTION_OPEN_WORKOUT_FLOAT], this never starts a
         * new timer or asks to pick a plan.
         */
        const val ACTION_SHOW_WORKOUT_BALL = "com.flexhiit.app.SHOW_WORKOUT_BALL"
        private const val REQ_OVERLAY = 1001
    }

    /** Target action stored while waiting for the overlay permission. */
    private var pendingAction: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val action = intent?.action ?: run { finish(); return }
        when (action) {
            ACTION_OPEN_WORKOUT_FLOAT, ACTION_OPEN_FLOAT ->
                withOverlayPermission(ACTION_OPEN_WORKOUT_FLOAT) { choosePlanAndOpenWorkoutBall() }
            ACTION_OPEN_COUNTDOWN_FLOAT ->
                withOverlayPermission(ACTION_OPEN_COUNTDOWN_FLOAT) { openCountdownBall() }
            ACTION_SHOW_WORKOUT_BALL ->
                withOverlayPermission(ACTION_SHOW_WORKOUT_BALL) { showWorkoutBallOnly() }
            else -> finish()
        }
    }

    private fun hasOverlayPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(this)
        } else {
            true
        }

    private fun withOverlayPermission(action: String, onGranted: () -> Unit) {
        if (hasOverlayPermission()) {
            onGranted()
        } else {
            pendingAction = action
            Toast.makeText(this, R.string.common_overlay_permission, Toast.LENGTH_LONG).show()
            val i = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivityForResult(i, REQ_OVERLAY)
        }
    }

    /** Workout ball: zero plans prompts creation; one plan starts directly; multiple show a picker. */
    private fun choosePlanAndOpenWorkoutBall() {
        val plans = Store.loadPlans(this)
        when {
            plans.isEmpty() -> {
                Toast.makeText(this, R.string.shortcut_no_plans, Toast.LENGTH_LONG).show()
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                finish()
            }
            plans.size == 1 -> startWorkoutBall(plans.first().id)
            else -> showPlanPicker(plans)
        }
    }

    private fun showPlanPicker(plans: List<Plan>) {
        val names = plans.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.shortcut_pick_plan_title)
            .setItems(names) { _, which ->
                startWorkoutBall(plans[which].id)
            }
            .setOnCancelListener { finish() }
            .show()
    }

    /** Start the timer foreground service for the chosen plan and show the workout floating ball. */
    private fun startWorkoutBall(planId: Long) {
        val timer = Intent(this, TimerService::class.java)
            .setAction(TimerService.ACTION_START)
            .putExtra(TimerService.EXTRA_PLAN_ID, planId)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(timer)
        } else {
            startService(timer)
        }

        val ball = Intent(this, FloatingBallService::class.java)
            .setAction(FloatingBallService.ACTION_SHOW)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(ball)
        } else {
            startService(ball)
        }
        finish()
    }

    private fun openCountdownBall() {
        val i = Intent(this, CountdownBallService::class.java)
            .setAction(CountdownBallService.ACTION_SHOW)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(i)
        } else {
            startService(i)
        }
        finish()
    }

    /** Show the workout ball for the TimerService that is already running; never starts a timer. */
    private fun showWorkoutBallOnly() {
        val ball = Intent(this, FloatingBallService::class.java)
            .setAction(FloatingBallService.ACTION_SHOW)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(ball)
        } else {
            startService(ball)
        }
        finish()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_OVERLAY) return

        if (!hasOverlayPermission()) {
            Toast.makeText(this, R.string.shortcut_overlay_denied, Toast.LENGTH_SHORT).show()
            pendingAction = null
            finish()
            return
        }

        when (pendingAction) {
            ACTION_OPEN_COUNTDOWN_FLOAT -> openCountdownBall()
            ACTION_SHOW_WORKOUT_BALL -> showWorkoutBallOnly()
            ACTION_OPEN_WORKOUT_FLOAT, ACTION_OPEN_FLOAT -> choosePlanAndOpenWorkoutBall()
            else -> finish()
        }
        pendingAction = null
    }
}
