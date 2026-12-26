// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.features.gbalink.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import org.dolphinemu.dolphinemu.features.gbalink.model.GbaButton

/** Draws the GBA's buttons and turns touches on them into a button mask. */
class GbaControlsView(context: Context) : View(context) {
    /** Called with every button now held, and the ones just pressed. */
    var onButtonsChanged: ((buttons: Int, newlyPressed: Int) -> Unit)? = null

    var gbaLayout: GbaLayout? = null
        set(value) {
            field = value
            invalidate()
        }

    private class Pointer(var x: Float, var y: Float, val onDpad: Boolean)

    private val pointers = HashMap<Int, Pointer>()
    private var buttons = 0

    private val density = resources.displayMetrics.density
    private val buttonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BUTTON }
    private val pressedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BUTTON_PRESSED }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = SHADOW }
    private val bezelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BEZEL }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = LABEL
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val rect = RectF()

    /** Lets go of everything, for example when the app leaves the foreground. */
    fun releaseAll() {
        pointers.clear()
        gbaLayout?.let { updateButtons(it) }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val layout = gbaLayout ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                val x = event.getX(index)
                val y = event.getY(index)
                // A thumb that lands on the D-pad keeps steering it even if it slides off.
                val onDpad =
                    hypot(x - layout.dpadCenter.x, y - layout.dpadCenter.y) <= layout.dpadRadius * 1.3f
                pointers[event.getPointerId(index)] = Pointer(x, y, onDpad)
            }

            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    pointers[event.getPointerId(i)]?.let {
                        it.x = event.getX(i)
                        it.y = event.getY(i)
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                pointers.remove(event.getPointerId(event.actionIndex))
            }

            MotionEvent.ACTION_CANCEL -> pointers.clear()
        }
        updateButtons(layout)
        return true
    }

    private fun updateButtons(layout: GbaLayout) {
        var mask = 0
        for (pointer in pointers.values) {
            mask = mask or if (pointer.onDpad) {
                dpadDirection(layout, pointer.x, pointer.y)
            } else {
                buttonsAt(layout, pointer.x, pointer.y)
            }
        }
        if (mask != buttons) {
            val newlyPressed = mask and buttons.inv()
            buttons = mask
            onButtonsChanged?.invoke(mask, newlyPressed)
            invalidate()
        }
    }

    /** Eight even slices around the center, diagonals included. */
    private fun dpadDirection(layout: GbaLayout, x: Float, y: Float): Int {
        val dx = x - layout.dpadCenter.x
        val dy = y - layout.dpadCenter.y
        val distance = hypot(dx, dy)
        if (distance < layout.dpadRadius * 0.16f) return 0
        val lean = distance * 0.38f // sin(22.5 degrees)
        var mask = 0
        if (dx > lean) mask = mask or GbaButton.RIGHT else if (dx < -lean) mask = mask or GbaButton.LEFT
        if (dy > lean) mask = mask or GbaButton.DOWN else if (dy < -lean) mask = mask or GbaButton.UP
        return mask
    }

    /** Touch targets are a bit bigger than the drawings; between A and B presses both. */
    private fun buttonsAt(layout: GbaLayout, x: Float, y: Float): Int {
        var mask = 0
        val reach = layout.faceButtonRadius * 1.32f
        if (hypot(x - layout.buttonA.x, y - layout.buttonA.y) <= reach) mask = mask or GbaButton.A
        if (hypot(x - layout.buttonB.x, y - layout.buttonB.y) <= reach) mask = mask or GbaButton.B
        if (inside(layout.shoulderL, x, y, 14 * density)) mask = mask or GbaButton.L
        if (inside(layout.shoulderR, x, y, 14 * density)) mask = mask or GbaButton.R
        if (inside(layout.select, x, y, 10 * density)) mask = mask or GbaButton.SELECT
        if (inside(layout.start, x, y, 10 * density)) mask = mask or GbaButton.START
        return mask
    }

    private fun inside(area: RectF, x: Float, y: Float, grow: Float): Boolean =
        x >= area.left - grow && x <= area.right + grow && y >= area.top - grow && y <= area.bottom + grow

    override fun onDraw(canvas: Canvas) {
        val layout = gbaLayout ?: return

        rect.set(layout.screen)
        rect.inset(-layout.bezelPadding, -layout.bezelPadding)
        canvas.drawRoundRect(rect, 12 * density, 12 * density, bezelPaint)

        drawDpad(canvas, layout)
        drawRoundButton(canvas, layout.buttonA, layout.faceButtonRadius, "A", GbaButton.A)
        drawRoundButton(canvas, layout.buttonB, layout.faceButtonRadius, "B", GbaButton.B)
        drawRectButton(canvas, layout.shoulderL, 14 * density, "L", GbaButton.L, 18 * density)
        drawRectButton(canvas, layout.shoulderR, 14 * density, "R", GbaButton.R, 18 * density)
        drawRectButton(
            canvas, layout.select, layout.select.height() / 2, "SELECT", GbaButton.SELECT, 11 * density
        )
        drawRectButton(
            canvas, layout.start, layout.start.height() / 2, "START", GbaButton.START, 11 * density
        )
    }

    private fun isPressed(flag: Int) = buttons and flag != 0

    private fun drawRoundButton(canvas: Canvas, center: PointF, radius: Float, label: String, flag: Int) {
        if (radius <= 0) return
        val pressed = isPressed(flag)
        val drop = if (pressed) 2 * density else 0f
        if (!pressed) canvas.drawCircle(center.x, center.y + 3 * density, radius, shadowPaint)
        canvas.drawCircle(center.x, center.y + drop, radius, if (pressed) pressedPaint else buttonPaint)
        labelPaint.textSize = radius * 0.72f
        canvas.drawText(label, center.x, center.y + drop + labelPaint.textSize * 0.36f, labelPaint)
    }

    private fun drawRectButton(
        canvas: Canvas,
        area: RectF,
        cornerRadius: Float,
        label: String,
        flag: Int,
        textSize: Float,
    ) {
        if (area.width() <= 0 || area.height() <= 0) return
        val pressed = isPressed(flag)
        if (!pressed) {
            rect.set(area)
            rect.offset(0f, 3 * density)
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, shadowPaint)
        }
        rect.set(area)
        if (pressed) rect.offset(0f, 2 * density)
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, if (pressed) pressedPaint else buttonPaint)
        labelPaint.textSize = textSize
        canvas.drawText(label, rect.centerX(), rect.centerY() + textSize * 0.36f, labelPaint)
    }

    private fun drawDpad(canvas: Canvas, layout: GbaLayout) {
        val radius = layout.dpadRadius
        if (radius <= 0) return
        val third = radius * 2 / 3
        val left = layout.dpadCenter.x - radius
        val top = layout.dpadCenter.y - radius
        val corner = 8 * density
        val shadow = 3 * density

        // Each arm is a cell of a 3x3 grid around the center cell.
        fun arm(column: Int, row: Int, dy: Float, paint: Paint, rounded: Boolean) {
            rect.set(
                left + column * third, top + row * third + dy,
                left + (column + 1) * third, top + (row + 1) * third + dy
            )
            if (rounded) {
                canvas.drawRoundRect(rect, corner, corner, paint)
            } else {
                canvas.drawRect(rect, paint)
            }
        }

        val cells = listOf(
            Triple(1, 0, GbaButton.UP),
            Triple(1, 2, GbaButton.DOWN),
            Triple(0, 1, GbaButton.LEFT),
            Triple(2, 1, GbaButton.RIGHT),
        )
        for ((column, row, _) in cells) arm(column, row, shadow, shadowPaint, true)
        arm(1, 1, shadow, shadowPaint, false)
        for ((column, row, flag) in cells) {
            arm(column, row, 0f, if (isPressed(flag)) pressedPaint else buttonPaint, true)
        }
        arm(1, 1, 0f, buttonPaint, false)
    }

    companion object {
        private const val BUTTON = 0xFF363A80.toInt()
        private const val BUTTON_PRESSED = 0xFF7D83F0.toInt()
        private const val SHADOW = 0x66000000
        private const val BEZEL = 0xFF101126.toInt()
        private const val LABEL = 0xFFE3E5FF.toInt()
    }
}
