package com.charli.auraxrlauncher.immersive.spatial

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Floating native-View 3D editor control bar shown above the bottom utility orb arc
 * when `SortOrder.MANUAL` is active.
 */
class ManualEditPanelView(
    context: Context,
    private val onToggleEdit: () -> Unit,
    private val onToggleAimMove: () -> Unit,
    private val onNudgeDistance: (Float) -> Unit,
    private val onNudgeScale: (Float) -> Unit,
    private val onNudgeAngles: (Float, Float) -> Unit,
    private val onToggleSwap: () -> Unit,
    private val onResetSelected: () -> Unit,
) : LinearLayout(context) {

    private val statusLabel: TextView
    private val editButton: TextView
    private val controlsRow: LinearLayout
    private val aimMoveButton: TextView
    private val swapButton: TextView
    private val resetButton: TextView
    private val actionButtons = mutableListOf<TextView>()

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        val padH = dp(12)
        val padV = dp(8)
        setPadding(padH, padV, padH, padV)
        background = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor(Color.argb(0xD8, 0x0B, 0x15, 0x28))
            setStroke(dp(1), Color.parseColor("#AA4EC9FF"))
        }

        // Row 1: Status readout + Edit / Done toggle
        val topRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        statusLabel = TextView(context).apply {
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
            text = "Manual Mode — tap Edit to arrange"
            setTextColor(Color.parseColor("#FFD9F2FF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        editButton = makeChip("Edit", accent = true) { onToggleEdit() }
        topRow.addView(statusLabel)
        topRow.addView(editButton)
        addView(topRow)

        // Row 2: 3D manipulation controls (visible while editing)
        controlsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(7)
            }
            visibility = View.GONE
        }

        aimMoveButton = makeChip("◎ Aim-Move", accent = false) { onToggleAimMove() }
        val closerBtn = makeChip("−Near", accent = false) { onNudgeDistance(-0.12f) }
        val furtherBtn = makeChip("+Far", accent = false) { onNudgeDistance(+0.12f) }
        val smallerBtn = makeChip("S−", accent = false) { onNudgeScale(0.85f) }
        val biggerBtn = makeChip("S+", accent = false) { onNudgeScale(1.18f) }
        val leftBtn = makeChip("◀", accent = false) { onNudgeAngles(-12f, 0f) }
        val rightBtn = makeChip("▶", accent = false) { onNudgeAngles(+12f, 0f) }
        val upBtn = makeChip("▲", accent = false) { onNudgeAngles(0f, +10f) }
        val downBtn = makeChip("▼", accent = false) { onNudgeAngles(0f, -10f) }
        swapButton = makeChip("⇄ Swap", accent = false) { onToggleSwap() }
        resetButton = makeChip("↺ Reset", accent = false) { onResetSelected() }

        val rowButtons = listOf(
            aimMoveButton,
            closerBtn,
            furtherBtn,
            smallerBtn,
            biggerBtn,
            leftBtn,
            rightBtn,
            upBtn,
            downBtn,
            swapButton,
            resetButton,
        )
        rowButtons.forEach { btn ->
            actionButtons.add(btn)
            controlsRow.addView(btn)
        }
        addView(controlsRow)
    }

    fun updateState(
        editMode: Boolean,
        statusText: String,
        hasSelection: Boolean,
        aimMoveActive: Boolean,
        swapActive: Boolean,
    ) {
        statusLabel.text = statusText
        editButton.text = if (editMode) "Done" else "Edit"
        styleChip(editButton, active = editMode, accent = true)
        controlsRow.visibility = if (editMode) View.VISIBLE else View.GONE

        val enableOrbOps = editMode && hasSelection
        for (btn in actionButtons) {
            val enabled = if (btn === resetButton) editMode else enableOrbOps
            btn.isEnabled = enabled
            btn.alpha = if (enabled) 1.0f else 0.42f
        }
        styleChip(aimMoveButton, active = aimMoveActive, accent = false)
        styleChip(swapButton, active = swapActive, accent = false)
    }

    private fun makeChip(label: String, accent: Boolean, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            val ph = dp(7)
            val pv = dp(5)
            setPadding(ph, pv, ph, pv)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(2)
                marginEnd = dp(2)
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            styleChip(this, active = false, accent = accent)
        }

    private fun styleChip(view: TextView, active: Boolean, accent: Boolean) {
        val fill = when {
            active -> Color.parseColor("#FF1987A8")
            accent -> Color.parseColor("#FF1E4C7A")
            else -> Color.argb(0xCC, 0x16, 0x26, 0x42)
        }
        val stroke = when {
            active -> Color.parseColor("#FF5CFFE0")
            accent -> Color.parseColor("#FF64D2FF")
            else -> Color.parseColor("#884EC9FF")
        }
        view.background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(fill)
            setStroke(dp(1), stroke)
        }
        view.setTextColor(Color.WHITE)
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}
