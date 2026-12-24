package com.flexhitt.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.button.MaterialButton
import com.google.android.material.snackbar.Snackbar
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale

/**
 * Main screen: the workout plan list with long-press drag reordering, left-swipe delete
 * (with Undo) and right-swipe history (completed sessions of that plan), plus the global
 * settings entry in the top app bar. It also publishes the fixed launcher shortcuts and
 * shows any crash log left by the previous run.
 *
 * @author Nancy Deng
 */
class MainActivity : AppCompatActivity() {

    private lateinit var rv: RecyclerView
    private lateinit var adapter: PlanAdapter
    private val plans = mutableListOf<Plan>()

    /**
     * True while a workout timer service is active (running or paused). While true every
     * plan card’s Start button is disabled until the workout completes or is manually ended.
     */
    private var workoutActive = false

    /** Keeps [workoutActive] in sync with the timer service while the main screen is visible. */
    private val timerStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                TimerService.BC_DONE, TimerService.BC_STOPPED -> setWorkoutActive(false)
                TimerService.BC_PHASE -> {
                    val phase = intent.getIntExtra(TimerService.EXTRA_PHASE, TimerService.PHASE_IDLE)
                    setWorkoutActive(phase != TimerService.PHASE_FINISHED && phase != TimerService.PHASE_IDLE)
                }
                TimerService.BC_TICK -> setWorkoutActive(true)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Edge-to-edge: the artwork draws behind the status bar; status-bar icons stay light (dark artwork)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        WindowCompat.getInsetsController(window, window.decorView)
            .isAppearanceLightStatusBars = false

        setContentView(R.layout.activity_main)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        // The brand title lives in the Hero area, so the toolbar keeps only the gear icon
        supportActionBar?.setDisplayShowTitleEnabled(false)

        // Push the content down below the status bar; lift the FAB above the navigation bar
        val contentRoot = findViewById<View>(R.id.contentRoot)
        ViewCompat.setOnApplyWindowInsetsListener(contentRoot) { v, insets ->
            val top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            v.updatePadding(top = top)
            insets
        }
        val fab = findViewById<FloatingActionButton>(R.id.fabAdd)
        ViewCompat.setOnApplyWindowInsetsListener(fab) { v, insets ->
            val bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val base = (20f * resources.displayMetrics.density).toInt()
            v.updateLayoutParams<ViewGroup.MarginLayoutParams> { bottomMargin = base + bottom }
            insets
        }

        rv = findViewById(R.id.recycler)
        rv.layoutManager = LinearLayoutManager(this)
        adapter = PlanAdapter()
        rv.adapter = adapter
        attachDragAndSwipe()

        findViewById<FloatingActionButton>(R.id.fabAdd).setOnClickListener {
            startActivity(Intent(this, PlanEditActivity::class.java))
        }

        // On launch, show a dialog if a previous crash left a log
        val hadCrashLog = showCrashLogIfAny()

        // Silently check for a new version and prompt an in-app download when one exists.
        // Skip when the crash-log dialog is up so two modals never stack on first launch.
        if (!hadCrashLog) {
            window.decorView.postDelayed({ UpdateInstaller.autoCheck(this) }, 700L)
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_settings -> {
                startActivity(Intent(this, SettingsActivity::class.java))
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    /** @return true when a pending crash log was found and its dialog is being shown. */
    private fun showCrashLogIfAny(): Boolean {
        val log = (application as? App)?.readAndClearCrashLog() ?: return false
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.main_crash_log_title)
            .setMessage(log)
            .setPositiveButton(R.string.common_got_it, null)
            .show()
        return true
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter().apply {
            addAction(TimerService.BC_TICK)
            addAction(TimerService.BC_PHASE)
            addAction(TimerService.BC_DONE)
            addAction(TimerService.BC_STOPPED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(timerStateReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(timerStateReceiver, filter)
        }
    }

    override fun onStop() {
        super.onStop()
        runCatching { unregisterReceiver(timerStateReceiver) }
    }

    override fun onResume() {
        super.onResume()
        reloadPlans()
        refreshDynamicShortcuts()
        // Re-align with a timer that kept running while this screen was away (e.g. floating ball)
        setWorkoutActive(TimerService.workoutActive)
    }

    /** Flip the Start buttons’ enabled state only when the active-workout fact actually changes. */
    private fun setWorkoutActive(active: Boolean) {
        if (workoutActive == active) return
        workoutActive = active
        if (::adapter.isInitialized) adapter.notifyDataSetChanged()
    }

    private fun reloadPlans() {
        plans.clear()
        plans.addAll(Store.loadPlans(this))
        adapter.notifyDataSetChanged()
    }

    /**
     * Long-press a card to drag-reorder it; swipe a card left to delete it (with an Undo
     * Snackbar); swipe it right to open that plan's completed-session history. Both delete
     * and reorder results are persisted and the launcher shortcuts are refreshed.
     */
    private fun attachDragAndSwipe() {
        val density = resources.displayMetrics.density
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E5484D") }
        val historyBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#2F6FED")
        }
        val deleteTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 13f * resources.displayMetrics.scaledDensity
            textAlign = Paint.Align.RIGHT
        }
        val historyTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 13f * resources.displayMetrics.scaledDensity
            textAlign = Paint.Align.LEFT
        }
        val deleteIcon = ContextCompat.getDrawable(this, R.drawable.ic_delete_white)
        val historyIcon = ContextCompat.getDrawable(this, R.drawable.ic_history_white)
        val corner = 18f * density
        val iconSize = (24f * density).toInt()
        val iconEnd = 26f * density
        val iconStart = 26f * density
        val iconTextGap = 10f * density

        val callback = object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
        ) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                Collections.swap(plans, from, to)
                adapter.notifyItemMoved(from, to)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val pos = viewHolder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return
                if (direction == ItemTouchHelper.RIGHT) {
                    // Right swipe only reveals history: snap the card back instead of removing it
                    val plan = plans[pos]
                    adapter.notifyItemChanged(pos)
                    showHistoryDialog(plan)
                    return
                }

                val deleted = plans[pos]
                plans.removeAt(pos)
                Store.savePlans(this@MainActivity, plans)
                adapter.notifyItemRemoved(pos)
                refreshDynamicShortcuts()

                Snackbar.make(rv, getString(R.string.main_deleted_snackbar, deleted.name), Snackbar.LENGTH_LONG)
                    .setDuration(4000) // Keep the Undo action visible for 4 seconds
                    .setAction(R.string.common_undo) {
                        val insertAt = pos.coerceAtMost(plans.size)
                        plans.add(insertAt, deleted)
                        Store.savePlans(this@MainActivity, plans)
                        adapter.notifyItemInserted(insertAt)
                        refreshDynamicShortcuts()
                    }
                    .show()
            }

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                // Persist when a drag-reorder ends (swipe deletion is persisted inside onSwiped)
                Store.savePlans(this@MainActivity, plans)
                refreshDynamicShortcuts()
            }

            override fun onChildDraw(
                c: Canvas,
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                dX: Float,
                dY: Float,
                actionState: Int,
                isCurrentlyActive: Boolean
            ) {
                if (actionState == ItemTouchHelper.ACTION_STATE_SWIPE) {
                    val item = viewHolder.itemView
                    val rect = RectF(
                        item.left.toFloat(), item.top.toFloat(),
                        item.right.toFloat(), item.bottom.toFloat()
                    )
                    val iconTop = item.top + (item.height - iconSize) / 2
                    val textY = item.top + item.height / 2f + deleteTextPaint.textSize / 3f

                    if (dX > 0f) {
                        // Right swipe: blue history background with icon + label pinned to the left
                        c.drawRoundRect(rect, corner, corner, historyBgPaint)
                        historyIcon?.setBounds(
                            iconStart.toInt(), iconTop,
                            (iconStart + iconSize).toInt(), iconTop + iconSize
                        )
                        historyIcon?.draw(c)
                        c.drawText(
                            getString(R.string.main_swipe_history),
                            iconStart + iconSize + iconTextGap,
                            textY,
                            historyTextPaint
                        )
                    } else if (dX < 0f) {
                        // Left swipe: red delete background with icon + label pinned to the right
                        c.drawRoundRect(rect, corner, corner, bgPaint)
                        val iconRight = item.right - iconEnd
                        deleteIcon?.setBounds(
                            (iconRight - iconSize).toInt(), iconTop,
                            iconRight.toInt(), iconTop + iconSize
                        )
                        deleteIcon?.draw(c)

                        val textX = iconRight - iconSize - iconTextGap
                        c.drawText(getString(R.string.main_swipe_delete), textX, textY, deleteTextPaint)
                    }
                }
                super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
            }
        }
        ItemTouchHelper(callback).attachToRecyclerView(rv)
    }

    /**
     * Show all completed sessions of [plan] in a dark Material dialog. Rows are built as
     * lightweight styled views (no extra layout resource); the neutral button clears this
     * plan's history after a confirmation dialog.
     */
    private fun showHistoryDialog(plan: Plan) {
        val records = Store.getHistoryForPlan(this, plan.id)
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(2), dp(20), 0)
        }

        val summary = TextView(this).apply {
            text = getString(R.string.history_summary, records.size)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.brand_text_sub))
            textSize = 12.5f
            setPadding(0, 0, 0, dp(10))
        }
        container.addView(summary)

        if (records.isEmpty()) {
            val empty = TextView(this).apply {
                text = getString(R.string.history_empty)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.brand_text_sub))
                textSize = 13.5f
                setLineSpacing(dp(2).toFloat(), 1f)
                setBackgroundResource(R.drawable.bg_glass_row)
                setPadding(dp(16), dp(18), dp(16), dp(18))
            }
            container.addView(empty)
        } else {
            val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            records.forEach { record ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundResource(R.drawable.bg_glass_row)
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                }

                val whenView = TextView(this).apply {
                    text = dateFormat.format(Date(record.finishedAt))
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.brand_text))
                    textSize = 14.5f
                    typeface = Typeface.DEFAULT_BOLD
                }
                val subView = TextView(this).apply {
                    text = getString(
                        R.string.history_record_sub,
                        record.setsCount,
                        formatHistoryDuration(record.durationSec)
                    )
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.brand_text_sub))
                    textSize = 12f
                    setPadding(0, dp(4), 0, 0)
                }
                row.addView(whenView)
                row.addView(subView)
                container.addView(row)
            }
        }

        // Cap the list at ~60% of the screen height so a long history scrolls inside the dialog
        val scrollView = object : ScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maxHeight = (resources.displayMetrics.heightPixels * 0.6f).toInt()
                super.onMeasure(
                    widthMeasureSpec,
                    MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST)
                )
            }
        }
        scrollView.addView(container)

        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.history_title, plan.name))
            .setView(scrollView)
            .setPositiveButton(R.string.common_got_it, null)
        if (records.isNotEmpty()) {
            builder.setNeutralButton(R.string.history_clear) { _, _ -> confirmClearHistory(plan) }
        }
        builder.show()
    }

    /** Confirmation step before deleting all history records of [plan]. */
    private fun confirmClearHistory(plan: Plan) {
        val count = Store.getHistoryForPlan(this, plan.id).size
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.history_clear_confirm_title)
            .setMessage(getString(R.string.history_clear_confirm_message, plan.name, count))
            .setNegativeButton(R.string.common_cancel, null)
            .setPositiveButton(R.string.common_confirm) { _, _ ->
                Store.clearHistoryForPlan(this, plan.id)
                Toast.makeText(
                    this,
                    getString(R.string.history_cleared, plan.name),
                    Toast.LENGTH_SHORT
                ).show()
            }
            .show()
    }

    /** Format a recorded session length with the localized minute/second templates. */
    private fun formatHistoryDuration(totalSec: Int): String {
        val m = totalSec / 60
        val s = totalSec % 60
        return if (m > 0) {
            getString(R.string.history_duration_min_sec, m, s)
        } else {
            getString(R.string.history_duration_sec, s)
        }
    }

    /**
     * Publish dynamic launcher shortcuts (visible after long-pressing the app icon). There are
     * always 4 of them; their order defines rank:
     *  0. Workout floating ball -> ShortcutDispatcherActivity (pick a plan first when several exist)
     *  1. Countdown floating ball -> ShortcutDispatcherActivity opens the countdown ball directly
     *  2. Start: the #1 ranked plan -> RunActivity
     *  3. Start: the #2 ranked plan -> RunActivity
     */
    private fun refreshDynamicShortcuts() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) return
        val sm = getSystemService(ShortcutManager::class.java) ?: return

        val list = mutableListOf<ShortcutInfo>()

        val workoutBallIntent = Intent(this, ShortcutDispatcherActivity::class.java).apply {
            action = ShortcutDispatcherActivity.ACTION_OPEN_WORKOUT_FLOAT
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        list.add(
            ShortcutInfo.Builder(this, "workout_ball")
                .setShortLabel(getString(R.string.shortcut_workout_ball))
                .setLongLabel(getString(R.string.shortcut_workout_ball_long))
                .setIcon(Icon.createWithResource(this, R.drawable.ic_sc_workout))
                .setIntent(workoutBallIntent)
                .setRank(0)
                .build()
        )

        val countdownBallIntent = Intent(this, ShortcutDispatcherActivity::class.java).apply {
            action = ShortcutDispatcherActivity.ACTION_OPEN_COUNTDOWN_FLOAT
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        list.add(
            ShortcutInfo.Builder(this, "countdown_ball")
                .setShortLabel(getString(R.string.shortcut_countdown_ball))
                .setLongLabel(getString(R.string.shortcut_countdown_ball_long))
                .setIcon(Icon.createWithResource(this, R.drawable.ic_sc_countdown))
                .setIntent(countdownBallIntent)
                .setRank(1)
                .build()
        )

        plans.take(2).forEachIndexed { index, p ->
            val intent = Intent(this, RunActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                putExtra(RunActivity.EXTRA_PLAN_ID, p.id)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val iconRes = if (index == 0) R.drawable.ic_sc_top1 else R.drawable.ic_sc_top2
            list.add(
                ShortcutInfo.Builder(this, "plan_top_${p.id}")
                    .setShortLabel(getString(R.string.shortcut_plan_start_short, p.name))
                    .setLongLabel(getString(R.string.shortcut_plan_start_long, p.name))
                    .setIcon(Icon.createWithResource(this, iconRes))
                    .setIntent(intent)
                    .setRank(index + 2)
                    .build()
            )
        }

        runCatching { sm.dynamicShortcuts = list }
    }

    inner class PlanAdapter : RecyclerView.Adapter<PlanAdapter.VH>() {
        inner class VH(val card: MaterialCardView) : RecyclerView.ViewHolder(card)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_plan, parent, false) as MaterialCardView
            return VH(v)
        }

        override fun getItemCount() = plans.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val p = plans[position]
            val name = holder.card.findViewById<TextView>(R.id.tvName)
            val meta = holder.card.findViewById<TextView>(R.id.tvMeta)
            val btnEdit = holder.card.findViewById<MaterialButton>(R.id.btnEdit)
            val btnRun = holder.card.findViewById<MaterialButton>(R.id.btnRun)

            name.text = p.name
            val totalMin = p.totalSec() / 60
            meta.text = getString(R.string.item_plan_meta, p.sets.size, p.startTime, totalMin)

            // Only one workout can run at a time: lock every Start button until it finishes/stops
            if (workoutActive) {
                btnRun.isEnabled = false
                btnRun.alpha = 0.45f
                btnRun.text = getString(R.string.item_plan_running)
                btnRun.setOnClickListener(null)
            } else {
                btnRun.isEnabled = true
                btnRun.alpha = 1f
                btnRun.text = getString(R.string.item_plan_start)
                btnRun.setOnClickListener {
                    val i = Intent(this@MainActivity, RunActivity::class.java)
                    i.putExtra(RunActivity.EXTRA_PLAN_ID, p.id)
                    startActivity(i)
                }
            }
            btnEdit.setOnClickListener {
                val i = Intent(this@MainActivity, PlanEditActivity::class.java)
                i.putExtra(PlanEditActivity.EXTRA_PLAN_ID, p.id)
                startActivity(i)
            }
        }
    }
}
