package com.iamxz.simplessh.terminal

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import kotlin.math.max

/**
 * Renders a [TerminalEmulator] with a monospace font and handles scrolling.
 * Text input is captured by an EditText owned by the hosting activity.
 */
class TerminalView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var emulator: TerminalEmulator? = null
        set(value) {
            field = value
            scrollOffset = 0
            scrollAccumulator = 0f
            maybeResize()
            invalidate()
        }

    /** Called when the view size or font size changes the terminal dimensions. */
    var onResize: ((cols: Int, rows: Int) -> Unit)? = null

    /** Called when the terminal is tapped, usually to show the keyboard. */
    var onTap: (() -> Unit)? = null

    var textSizeSp: Float = 14f
        set(value) {
            val clamped = value.coerceIn(8f, 32f)
            if (field == clamped) return
            field = clamped
            paint.textSize = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, clamped, resources.displayMetrics
            )
            updateMetrics()
            maybeResize()
            invalidate()
        }

    private var terminalBg = Color.parseColor("#0C0C0C")
    private var terminalFg = Color.parseColor("#CCCCCC")
    private var cursorColor = Color.parseColor("#CCCCCC")

    private var baseTypeface: Typeface = Typeface.MONOSPACE
    private var typefaceRegular: Typeface = Typeface.MONOSPACE
    private var typefaceBold: Typeface = Typeface.MONOSPACE
    private var typefaceItalic: Typeface = Typeface.MONOSPACE
    private var typefaceBoldItalic: Typeface = Typeface.MONOSPACE

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        isSubpixelText = true
    }
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val charBuffer = CharArray(1)

    private var cellWidth = 0f
    private var cellHeight = 0f
    private var baselineOffset = 0f

    private var scrollOffset = 0
    private var scrollAccumulator = 0f

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onScroll(
            e1: MotionEvent?,
            e2: MotionEvent,
            distanceX: Float,
            distanceY: Float
        ): Boolean {
            if (cellHeight <= 0f) return false
            scrollAccumulator += distanceY
            val lines = (scrollAccumulator / cellHeight).toInt()
            if (lines != 0) {
                scrollAccumulator -= lines * cellHeight
                val maxOffset = emulator?.scrollbackLines?.size ?: 0
                scrollOffset = (scrollOffset + lines).coerceIn(0, maxOffset)
                invalidate()
            }
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            performClick()
            return true
        }
    })

    init {
        paint.textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, textSizeSp, resources.displayMetrics
        )
        isClickable = true
        updateTypefaces()
        updateMetrics()
    }

    fun setTerminalTheme(background: Int, foreground: Int, cursor: Int) {
        terminalBg = background
        terminalFg = foreground
        cursorColor = cursor
        invalidate()
    }

    fun setTypeface(typeface: Typeface) {
        baseTypeface = typeface
        updateTypefaces()
        paint.typeface = typefaceRegular
        updateMetrics()
        maybeResize()
        invalidate()
    }

    private fun updateTypefaces() {
        typefaceRegular = baseTypeface
        typefaceBold = Typeface.create(baseTypeface, Typeface.BOLD)
        typefaceItalic = Typeface.create(baseTypeface, Typeface.ITALIC)
        typefaceBoldItalic = Typeface.create(baseTypeface, Typeface.BOLD_ITALIC)
    }

    fun notifyDataChanged() {
        val maxOffset = emulator?.scrollbackLines?.size ?: 0
        if (scrollOffset > maxOffset) scrollOffset = maxOffset
        invalidate()
    }

    fun scrollToBottom() {
        scrollOffset = 0
        scrollAccumulator = 0f
        invalidate()
    }

    fun isScrolledUp(): Boolean = scrollOffset > 0

    override fun performClick(): Boolean {
        super.performClick()
        onTap?.invoke()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        return gestureDetector.onTouchEvent(event) || super.onTouchEvent(event)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        maybeResize()
    }

    private fun updateMetrics() {
        val metrics = paint.fontMetrics
        cellHeight = metrics.descent - metrics.ascent + metrics.leading
        if (cellHeight <= 0f) cellHeight = paint.textSize
        baselineOffset = -metrics.ascent
        cellWidth = max(1f, paint.measureText("M"))
    }

    private fun maybeResize() {
        val emu = emulator ?: return
        if (width <= 0 || height <= 0 || cellWidth <= 0f || cellHeight <= 0f) return
        val usableWidth = width - paddingLeft - paddingRight
        val usableHeight = height - paddingTop - paddingBottom
        if (usableWidth <= 0 || usableHeight <= 0) return
        val cols = max(1, (usableWidth / cellWidth).toInt())
        val rows = max(1, (usableHeight / cellHeight).toInt())
        if (cols != emu.cols || rows != emu.rows) {
            emu.resize(cols, rows)
            scrollOffset = 0
            onResize?.invoke(cols, rows)
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(terminalBg)
        val emu = emulator ?: return
        if (cellWidth <= 0f || cellHeight <= 0f) return

        val scrollback = emu.scrollbackLines
        val scrollbackSize = scrollback.size
        val offset = scrollOffset.coerceIn(0, scrollbackSize)
        val startLine = scrollbackSize - offset

        val left = paddingLeft.toFloat()
        val top = paddingTop.toFloat()
        val cursorLine = scrollbackSize + emu.cursorRow

        for (row in 0 until emu.rows) {
            val lineIndex = startLine + row
            val line = when {
                lineIndex < 0 -> continue
                lineIndex < scrollbackSize -> scrollback[lineIndex]
                lineIndex - scrollbackSize < emu.rows -> emu.screenRow(lineIndex - scrollbackSize)
                else -> continue
            }
            val isCursorRow = offset == 0 && lineIndex == cursorLine
            drawLine(canvas, line, left, top + row * cellHeight, emu, isCursorRow)
        }
    }

    private fun drawLine(
        canvas: Canvas,
        line: Array<Cell>,
        left: Float,
        top: Float,
        emu: TerminalEmulator,
        cursorRow: Boolean
    ) {
        val baseline = top + baselineOffset
        var lastBg = Int.MIN_VALUE

        for (col in line.indices) {
            val cell = line[col]
            if (cell.continuation) continue

            var fg = if (cell.fg == Ansi.DEFAULT_FG) terminalFg else cell.fg
            var bg = if (cell.bg == Ansi.DEFAULT_BG) terminalBg else cell.bg
            if (cell.inverse) {
                val tmp = fg
                fg = bg
                bg = tmp
            }

            if (bg != lastBg) {
                if (bg != terminalBg) {
                    paint.color = bg
                    canvas.drawRect(
                        left + col * cellWidth,
                        top,
                        left + (col + 1) * cellWidth,
                        top + cellHeight,
                        paint
                    )
                }
                lastBg = bg
            }

            val isCursor = cursorRow && col == emu.cursorCol && scrollOffset == 0
            if (isCursor) {
                cursorPaint.color = if (emu.cursorVisible) cursorColor else Color.TRANSPARENT
                val rect = RectF(
                    left + col * cellWidth,
                    top,
                    left + (col + 1) * cellWidth,
                    top + cellHeight
                )
                if (emu.cursorVisible) {
                    canvas.drawRect(rect, cursorPaint)
                } else {
                    cursorPaint.style = Paint.Style.STROKE
                    cursorPaint.strokeWidth = max(1f, resources.displayMetrics.density)
                    canvas.drawRect(rect, cursorPaint)
                    cursorPaint.style = Paint.Style.FILL
                }
                val cursorTextColor = if (emu.cursorVisible) terminalBg else fg
                if (cell.ch != ' ') {
                    drawCellChar(canvas, cell, left + col * cellWidth, baseline, cursorTextColor, cell.bold)
                }
                lastBg = Int.MIN_VALUE
                continue
            }

            if (cell.ch != ' ' || cell.wide) {
                drawCellChar(canvas, cell, left + col * cellWidth, baseline, fg, cell.bold)
                if (cell.underline) {
                    val thickness = max(1f, resources.displayMetrics.density)
                    paint.color = fg
                    canvas.drawRect(
                        left + col * cellWidth,
                        top + cellHeight - thickness,
                        left + (col + 1) * cellWidth,
                        top + cellHeight,
                        paint
                    )
                }
            }
        }
    }

    private fun drawCellChar(canvas: Canvas, cell: Cell, x: Float, baseline: Float, color: Int, bold: Boolean) {
        paint.color = color
        paint.typeface = when {
            bold && cell.italic -> typefaceBoldItalic
            bold -> typefaceBold
            cell.italic -> typefaceItalic
            else -> typefaceRegular
        }
        charBuffer[0] = cell.ch
        canvas.drawText(charBuffer, 0, 1, x, baseline, paint)
    }

    /** Visible column count, mainly used by tests and the hosting activity. */
    fun visibleColumns(): Int = emulator?.cols ?: 0

    fun visibleRows(): Int = emulator?.rows ?: 0

    fun lineHeight(): Float = cellHeight

    fun scrollByLines(lines: Int) {
        val maxOffset = emulator?.scrollbackLines?.size ?: 0
        scrollOffset = (scrollOffset + lines).coerceIn(0, maxOffset)
        invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        scrollAccumulator = 0f
    }
}
