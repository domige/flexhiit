package com.flexhitt.app

import android.app.TimePickerDialog
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import java.util.Calendar

/**
 * Create/edit a workout plan with a one-handed bottom control zone.
 *
 * Sets live in a [RecyclerView] using a reversed [LinearLayoutManager], so set 1 is
 * anchored at the bottom and cards stack upward (swipe the page up to browse later sets).
 * Each card supports long-press drag reorder and left-swipe delete with a 3-second Undo.
 * All minute/second entries use wheel [NumberPicker] dialogs.
 *
 * @author Nancy Deng
 */
class PlanEditActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PLAN_ID = "plan_id"
        private const val UNDO_DURATION_MS = 3000
    }

    private var editingId: Long = -1L
    private val sets = mutableListOf<SetItem>()

    private lateinit var inputName: com.google.android.material.textfield.TextInputEditText
    private lateinit var tvStart: TextView
    private lateinit var recycler: RecyclerView
    private lateinit var adapter: SetsAdapter
    private lateinit var itemTouchHelper: ItemTouchHelper

    // Uniform values for the apply-to-all panel (wheel-picked seconds)
    private var allDurationSec = 30
    private var allRestSec = 15
    private lateinit var btnAllDuration: TextView
    private lateinit var btnAllRest: TextView

    private var startTime = "07:00"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_plan_edit)

        inputName = findViewById(R.id.inputName)
        tvStart = findViewById(R.id.tvStartTime)
        recycler = findViewById(R.id.setsRecycler)
        btnAllDuration = findViewById(R.id.btnAllDuration)
        btnAllRest = findViewById(R.id.btnAllRest)

        editingId = intent.getLongExtra(EXTRA_PLAN_ID, -1L)

        // Load the existing plan when editing
        if (editingId != -1L) {
            val p = Store.loadPlans(this).firstOrNull { it.id == editingId }
            if (p != null) {
                inputName.setText(p.name)
                startTime = p.startTime
                sets.clear()
                sets.addAll(p.sets)
            }
        }
        if (sets.isEmpty()) sets.add(SetItem(30, 15))

        tvStart.text = getString(R.string.plan_edit_start_value, startTime)
        tvStart.setOnClickListener { pickTime() }

        // —— Set list: reversed layout anchors the first set at the bottom ——
        adapter = SetsAdapter()
        recycler.layoutManager = LinearLayoutManager(this).apply { reverseLayout = true }
        recycler.adapter = adapter
        attachGestures()

        findViewById<MaterialButton>(R.id.btnAddSet).setOnClickListener {
            sets.add(SetItem(30, 15))
            adapter.notifyItemInserted(sets.size - 1)
            // New cards appear at the top of the reversed list; scroll to reveal it
            recycler.scrollToPosition(sets.size - 1)
        }

        // —— Apply-to-all wheel chips ——
        renderAllChips()
        btnAllDuration.setOnClickListener {
            showWheelPicker(getString(R.string.plan_edit_wheel_all_duration_title), allDurationSec) { sec ->
                allDurationSec = sec
                renderAllChips()
            }
        }
        btnAllRest.setOnClickListener {
            showWheelPicker(getString(R.string.plan_edit_wheel_all_rest_title), allRestSec) { sec ->
                allRestSec = sec
                renderAllChips()
            }
        }
        findViewById<MaterialButton>(R.id.btnApplyAll).setOnClickListener { applyAllToSets() }

        findViewById<MaterialButton>(R.id.btnSave).setOnClickListener { save() }
    }

    private fun renderAllChips() {
        btnAllDuration.text = formatMmSs(allDurationSec)
        btnAllRest.text = formatMmSs(allRestSec)
    }

    /** Write the wheel-picked uniform values to every set and refresh the cards. */
    private fun applyAllToSets() {
        if (allDurationSec <= 0) {
            Toast.makeText(this, R.string.plan_edit_invalid_duration, Toast.LENGTH_SHORT).show()
            return
        }
        sets.forEach {
            it.durationSec = allDurationSec
            it.restSec = allRestSec
        }
        adapter.notifyItemRangeChanged(0, sets.size)
        Toast.makeText(
            this,
            getString(
                R.string.plan_edit_apply_done,
                sets.size,
                formatMmSs(allDurationSec),
                formatMmSs(allRestSec)
            ),
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun pickTime() {
        val cal = Calendar.getInstance()
        val (h, m) = startTime.split(":").let { it[0].toInt() to it[1].toInt() }
        TimePickerDialog(this, { _, hh, mm ->
            startTime = "%02d:%02d".format(hh, mm)
            tvStart.text = getString(R.string.plan_edit_start_value, startTime)
        }, h, m, true).show()
    }

    // ------------------------------------------------------------------
    // Wheel (NumberPicker) time entry: minutes + seconds
    // ------------------------------------------------------------------

    /**
     * Show a dark-themed dialog with two wrapped [NumberPicker] wheels (minutes 0..59,
     * seconds 0..59). The picked total seconds are delivered to [onPicked].
     */
    private fun showWheelPicker(title: String, initialSec: Int, onPicked: (Int) -> Unit) {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
            setPadding(dp(20), dp(8), dp(20), 0)
        }

        val minPicker = NumberPicker(this).apply {
            minValue = 0
            maxValue = 59
            value = (initialSec / 60).coerceIn(0, 59)
            wrapSelectorWheel = true
            descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS
            layoutParams = LinearLayout.LayoutParams(dp(72), LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        val minUnit = TextView(this).apply {
            text = getString(R.string.wheel_unit_min)
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@PlanEditActivity, R.color.brand_text_sub))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(2); marginEnd = dp(10) }
        }
        val secPicker = NumberPicker(this).apply {
            minValue = 0
            maxValue = 59
            value = initialSec % 60
            wrapSelectorWheel = true
            descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS
            layoutParams = LinearLayout.LayoutParams(dp(72), LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        val secUnit = TextView(this).apply {
            text = getString(R.string.wheel_unit_sec)
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@PlanEditActivity, R.color.brand_text_sub))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(2) }
        }

        container.addView(minPicker)
        container.addView(minUnit)
        container.addView(secPicker)
        container.addView(secUnit)

        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(container)
            .setPositiveButton(R.string.common_confirm) { _, _ ->
                onPicked(minPicker.value * 60 + secPicker.value)
            }
            .setNegativeButton(R.string.common_cancel, null)
            .show()
    }

    private fun formatMmSs(totalSec: Int): String =
        String.format(java.util.Locale.getDefault(), "%02d:%02d", totalSec / 60, totalSec % 60)

    // ------------------------------------------------------------------
    // Save
    // ------------------------------------------------------------------

    private fun save() {
        val name = inputName.text?.toString()?.trim()
        if (name.isNullOrEmpty()) {
            Toast.makeText(this, R.string.plan_edit_name_required, Toast.LENGTH_SHORT).show()
            return
        }
        sets.forEachIndexed { index, item ->
            if (item.durationSec <= 0) {
                Toast.makeText(
                    this,
                    getString(R.string.plan_edit_duration_zero, index + 1),
                    Toast.LENGTH_SHORT
                ).show()
                return
            }
        }

        val list = Store.loadPlans(this).toMutableList()
        if (editingId != -1L) {
            val idx = list.indexOfFirst { it.id == editingId }
            if (idx >= 0) {
                list[idx] = Plan(editingId, name, startTime, sets)
            } else {
                list.add(Plan(Store.nextId(this), name, startTime, sets))
            }
        } else {
            list.add(Plan(Store.nextId(this), name, startTime, sets))
        }
        Store.savePlans(this, list)
        finish()
    }

    // ------------------------------------------------------------------
    // RecyclerView adapter
    // ------------------------------------------------------------------

    private inner class SetsAdapter : RecyclerView.Adapter<SetsAdapter.VH>() {

        inner class VH(itemView: View) : RecyclerView.ViewHolder(itemView) {
            val label: TextView = itemView.findViewById(R.id.tvSetLabel)
            val duration: TextView = itemView.findViewById(R.id.btnDuration)
            val rest: TextView = itemView.findViewById(R.id.btnRest)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_set_edit, parent, false)
            return VH(view)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = sets[position]
            holder.label.text = getString(R.string.item_set_label, position + 1)
            holder.duration.text = formatMmSs(item.durationSec)
            holder.rest.text = formatMmSs(item.restSec)

            holder.duration.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                showWheelPicker(
                    getString(R.string.plan_edit_wheel_duration_title),
                    sets[pos].durationSec
                ) { sec ->
                    sets[pos].durationSec = sec
                    notifyItemChanged(pos)
                }
            }
            holder.rest.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                showWheelPicker(
                    getString(R.string.plan_edit_wheel_rest_title),
                    sets[pos].restSec
                ) { sec ->
                    sets[pos].restSec = sec
                    notifyItemChanged(pos)
                }
            }

            // Long-press anywhere on the card starts a drag reorder
            holder.itemView.setOnLongClickListener {
                itemTouchHelper.startDrag(holder)
                true
            }
        }

        override fun getItemCount(): Int = sets.size
    }

    // ------------------------------------------------------------------
    // Drag reorder + left-swipe delete with 3s Undo
    // ------------------------------------------------------------------

    private fun attachGestures() {
        val density = resources.displayMetrics.density
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E5484D") }
        val deleteIcon = ContextCompat.getDrawable(this, R.drawable.ic_delete_white)
        val corner = 18f * density
        val iconSize = (24f * density).toInt()
        val iconEnd = 26f * density

        val callback = object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            ItemTouchHelper.LEFT
        ) {
            override fun onMove(
                rv: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                java.util.Collections.swap(sets, from, to)
                adapter.notifyItemMoved(from, to)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val pos = viewHolder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return
                val removed = sets[pos]
                sets.removeAt(pos)
                adapter.notifyItemRemoved(pos)

                Snackbar.make(recycler, getString(R.string.item_set_deleted_snackbar, pos + 1), UNDO_DURATION_MS)
                    .setAnchorView(findViewById(R.id.btnSave))
                    .setAction(R.string.common_undo) {
                        val insertAt = pos.coerceAtMost(sets.size)
                        sets.add(insertAt, removed)
                        adapter.notifyItemInserted(insertAt)
                    }
                    .show()
            }

            override fun getSwipeDirs(rv: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
                // Keep at least one set: do not allow swiping the sole remaining card away
                if (sets.size <= 1) return 0
                return super.getSwipeDirs(rv, viewHolder)
            }

            override fun onChildDraw(
                c: Canvas,
                rv: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                dX: Float,
                dY: Float,
                actionState: Int,
                isCurrentlyActive: Boolean
            ) {
                if (actionState == ItemTouchHelper.ACTION_STATE_SWIPE && dX < 0f) {
                    val item = viewHolder.itemView
                    val rect = RectF(
                        item.left.toFloat(), item.top.toFloat(),
                        item.right.toFloat(), item.bottom.toFloat()
                    )
                    c.drawRoundRect(rect, corner, corner, bgPaint)

                    val iconTop = item.top + (item.height - iconSize) / 2
                    val iconRight = item.right - iconEnd
                    deleteIcon?.setBounds(
                        (iconRight - iconSize).toInt(), iconTop,
                        iconRight.toInt(), iconTop + iconSize
                    )
                    deleteIcon?.draw(c)
                }
                super.onChildDraw(c, rv, viewHolder, dX, dY, actionState, isCurrentlyActive)
            }
        }
        itemTouchHelper = ItemTouchHelper(callback)
        itemTouchHelper.attachToRecyclerView(recycler)
    }
}
