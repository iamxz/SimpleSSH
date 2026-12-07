package com.iamxz.simplessh.terminal

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import kotlin.math.max
import kotlin.math.min

/**
 * A small ANSI/VT100 compatible screen buffer used by [TerminalView].
 *
 * The emulator has no Android dependencies so it can be covered by plain JVM
 * unit tests. It supports the escape sequences emitted by common shells,
 * vim, htop and other curses applications.
 */
class TerminalEmulator(
    cols: Int = 80,
    rows: Int = 24,
    private val scrollbackLimit: Int = 2000
) {
    private enum class State { GROUND, ESCAPE, ESCAPE_INTERMEDIATE, CSI, OSC, OSC_ESCAPE, STRING, STRING_ESCAPE }

    private var state = State.GROUND
    private val csiBuffer = StringBuilder()
    private val oscBuffer = StringBuilder()

    var cols: Int = cols
        private set
    var rows: Int = rows
        private set

    private var screen: Array<Array<Cell>> = blankScreen(cols, rows)
    private var cursorRowInternal = 0
    private var cursorColInternal = 0
    private var pendingWrap = false
    private var scrollTop = 0
    private var scrollBottom = rows - 1

    private var currentFg = Ansi.DEFAULT_FG
    private var currentBg = Ansi.DEFAULT_BG
    private var currentBold = false
    private var currentItalic = false
    private var currentUnderline = false
    private var currentInverse = false

    private var savedCursor: SavedCursor? = null
    private var savedScreen: SavedScreen? = null

    private val scrollback = ArrayDeque<Array<Cell>>()

    /** Called with data that must be written back to the remote side. */
    var onReply: ((String) -> Unit)? = null

    /** Window title set through OSC 0/2. */
    var onTitleChanged: ((String) -> Unit)? = null

    var onBell: (() -> Unit)? = null

    var title: String = ""
        private set

    var cursorVisible: Boolean = true
        private set

    var applicationCursorKeys: Boolean = false
        private set

    var bracketedPaste: Boolean = false
        private set

    var autoWrap: Boolean = true
        private set

    var isAlternateScreen: Boolean = false
        private set

    val cursorRow: Int get() = cursorRowInternal
    val cursorCol: Int get() = cursorColInternal
    val scrollbackLines: List<Array<Cell>> get() = scrollback

    fun screenRow(row: Int): Array<Cell> = screen[row]

    fun cursorAtBottom(): Boolean = cursorRowInternal == rows - 1

    fun feed(bytes: ByteArray, length: Int = bytes.size) {
        if (length <= 0) return
        val incoming = ByteArray(length)
        System.arraycopy(bytes, 0, incoming, 0, length)
        val data = if (carry.isEmpty()) incoming else carry + incoming
        val input = ByteBuffer.wrap(data)
        val chars = CharBuffer.allocate(data.size + 4)
        decoder.reset()
        val result = decoder.decode(input, chars, false)
        carry = if (result.isUnderflow) data.copyOfRange(input.position(), data.size) else ByteArray(0)
        chars.flip()
        while (chars.hasRemaining()) handleChar(chars.get())
    }

    fun feed(text: CharSequence) {
        for (element in text) handleChar(element)
    }

    fun resize(newCols: Int, newRows: Int) {
        if (newCols <= 0 || newRows <= 0) return
        if (newCols == cols && newRows == rows) return

        val resized = blankScreen(newCols, newRows)
        val copyRows = min(rows, newRows)
        val copyCols = min(cols, newCols)
        for (r in 0 until copyRows) {
            for (c in 0 until copyCols) resized[r][c].copyFrom(screen[r][c])
        }
        if (newCols < cols) {
            val last = resized[min(copyRows, newRows) - 1][newCols - 1]
            if (last.wide) last.blank(currentBg)
        }
        for (r in 0 until copyRows) sanitizeRow(resized[r])

        savedScreen?.let { saved ->
            val savedRows = min(saved.screen.size, newRows)
            val savedCols = min(saved.screen.firstOrNull()?.size ?: 0, newCols)
            val copy = blankScreen(newCols, newRows)
            for (r in 0 until savedRows) {
                for (c in 0 until savedCols) copy[r][c].copyFrom(saved.screen[r][c])
            }
            saved.screen = copy
            saved.row = min(saved.row, newRows - 1)
            saved.col = min(saved.col, newCols - 1)
        }

        screen = resized
        cols = newCols
        rows = newRows
        cursorRowInternal = min(cursorRowInternal, rows - 1)
        cursorColInternal = min(cursorColInternal, cols - 1)
        scrollTop = 0
        scrollBottom = rows - 1
        pendingWrap = false
    }

    /** Clear the visible screen but keep the scrollback. */
    fun clearScreen() {
        screen = blankScreen(cols, rows)
        cursorRowInternal = 0
        cursorColInternal = 0
        scrollTop = 0
        scrollBottom = rows - 1
        pendingWrap = false
    }

    fun clearScrollback() {
        scrollback.clear()
    }

    /** Full reset, equivalent to the RIS escape sequence. */
    fun reset() {
        screen = blankScreen(cols, rows)
        scrollback.clear()
        cursorRowInternal = 0
        cursorColInternal = 0
        scrollTop = 0
        scrollBottom = rows - 1
        pendingWrap = false
        resetStyle()
        savedCursor = null
        savedScreen = null
        title = ""
        isAlternateScreen = false
        cursorVisible = true
        applicationCursorKeys = false
        bracketedPaste = false
        autoWrap = true
        newlineMode = false
        state = State.GROUND
        carry = ByteArray(0)
        csiBuffer.setLength(0)
        oscBuffer.setLength(0)
    }

    /** Plain text of the visible screen plus scrollback, useful for copying. */
    fun snapshotText(includeScrollback: Boolean = true): String {
        val builder = StringBuilder()
        if (includeScrollback) {
            for (line in scrollback) appendLine(builder, line)
        }
        for (line in screen) appendLine(builder, line)
        // Remove trailing empty lines so copying does not add a wall of blank lines.
        var end = builder.length
        while (end > 0 && (builder[end - 1] == '\n' || builder[end - 1] == '\r')) end--
        return builder.substring(0, end)
    }

    // ---------------------------------------------------------------- parsing

    private fun handleChar(c: Char) {
        when (state) {
            State.GROUND -> handleGround(c)
            State.ESCAPE -> handleEscape(c)
            State.ESCAPE_INTERMEDIATE -> state = State.GROUND
            State.CSI -> handleCsiChar(c)
            State.OSC -> handleOscChar(c)
            State.OSC_ESCAPE -> {
                state = if (c == '\\') {
                    finishOsc()
                    State.GROUND
                } else if (c == '\u0007') {
                    finishOsc()
                    State.GROUND
                } else {
                    State.OSC
                }
            }
            State.STRING -> if (c == '\u001b') state = State.STRING_ESCAPE
            State.STRING_ESCAPE -> state = if (c == '\\') State.GROUND else State.STRING
        }
    }

    private fun handleGround(c: Char) {
        when {
            c == '\u001b' -> {
                state = State.ESCAPE
                csiBuffer.setLength(0)
            }
            c == '\u0007' -> onBell?.invoke()
            c == '\b' -> {
                if (cursorColInternal > 0) cursorColInternal--
                pendingWrap = false
            }
            c == '\t' -> {
                cursorColInternal = min(cols - 1, (cursorColInternal / 8 + 1) * 8)
                pendingWrap = false
            }
            c == '\n' || c == '\u000B' || c == '\u000C' -> {
                if (newlineMode) cursorColInternal = 0
                lineFeed()
            }
            c == '\r' -> {
                cursorColInternal = 0
                pendingWrap = false
            }
            c.code < 0x20 || c.code == 0x7F -> Unit
            else -> putChar(c)
        }
    }

    private fun handleEscape(c: Char) {
        when (c) {
            '[' -> {
                state = State.CSI
                csiBuffer.setLength(0)
            }
            ']' -> {
                state = State.OSC
                oscBuffer.setLength(0)
            }
            'P', 'X', '^', '_' -> state = State.STRING
            '7' -> saveCursor()
            '8' -> restoreCursor()
            'D' -> lineFeed()
            'E' -> {
                cursorColInternal = 0
                lineFeed()
            }
            'M' -> reverseIndex()
            'c' -> reset()
            '(', ')', '*', '+', '-', '.', '/' -> state = State.ESCAPE_INTERMEDIATE
            else -> state = State.GROUND
        }
    }

    private fun handleCsiChar(c: Char) {
        when {
            c == '\u001b' -> state = State.ESCAPE
            c == '\u0018' || c == '\u001a' -> state = State.GROUND
            c.isDigit() || c == ';' || c == ':' || c == '?' || c == '>' || c == '<' || c == '=' || c == '!' -> {
                if (csiBuffer.length < 64) csiBuffer.append(c)
            }
            c.code in 0x40..0x7E -> {
                executeCsi(c, csiBuffer.toString())
                state = State.GROUND
            }
            // Intermediate bytes (space, quotes, ...) are simply ignored.
        }
    }

    private fun handleOscChar(c: Char) {
        if (c == '\u0007') {
            finishOsc()
            state = State.GROUND
        } else if (c == '\u001b') {
            state = State.OSC_ESCAPE
        } else if (oscBuffer.length < 2048) {
            oscBuffer.append(c)
        }
    }

    private fun finishOsc() {
        val text = oscBuffer.toString()
        oscBuffer.setLength(0)
        val separator = text.indexOf(';')
        if (separator < 0) return
        val command = text.substring(0, separator)
        val value = text.substring(separator + 1)
        if (command == "0" || command == "2") {
            title = value
            onTitleChanged?.invoke(value)
        }
    }

    private fun executeCsi(finalChar: Char, raw: String) {
        var index = 0
        val prefix = if (raw.isNotEmpty() && raw[0] in "?><=!") raw[0] else ' '
        if (prefix != ' ') index = 1
        val params = parseParams(raw.substring(index))
        when (finalChar) {
            'A' -> cursorUp(value(params, 0, 1))
            'B', 'e' -> cursorDown(value(params, 0, 1))
            'C', 'a' -> cursorForward(value(params, 0, 1))
            'D' -> cursorBackward(value(params, 0, 1))
            'E' -> {
                cursorDown(value(params, 0, 1))
                cursorColInternal = 0
                pendingWrap = false
            }
            'F' -> {
                cursorUp(value(params, 0, 1))
                cursorColInternal = 0
                pendingWrap = false
            }
            'G' -> {
                cursorColInternal = (value(params, 0, 1) - 1).coerceIn(0, cols - 1)
                pendingWrap = false
            }
            'd' -> {
                cursorRowInternal = (value(params, 0, 1) - 1).coerceIn(0, rows - 1)
                pendingWrap = false
            }
            'H', 'f' -> {
                cursorRowInternal = (value(params, 0, 1) - 1).coerceIn(0, rows - 1)
                cursorColInternal = (value(params, 1, 1) - 1).coerceIn(0, cols - 1)
                pendingWrap = false
            }
            'J' -> eraseDisplay(value(params, 0, 0, allowZero = true))
            'K' -> eraseLine(value(params, 0, 0, allowZero = true))
            'L' -> insertLines(value(params, 0, 1))
            'M' -> deleteLines(value(params, 0, 1))
            'P' -> deleteChars(value(params, 0, 1))
            'X' -> eraseChars(value(params, 0, 1))
            '@' -> insertChars(value(params, 0, 1))
            'S' -> scrollUp(value(params, 0, 1))
            'T' -> scrollDown(value(params, 0, 1))
            'h' -> setMode(params, enabled = true, private = prefix == '?')
            'l' -> setMode(params, enabled = false, private = prefix == '?')
            'm' -> if (prefix == ' ') applySgr(params)
            'n' -> deviceStatusReport(params, prefix)
            'r' -> setScrollRegion(params)
            's' -> saveCursor()
            'u' -> restoreCursor()
            'c' -> if (prefix == ' ' || prefix == '>') onReply?.invoke("\u001b[?1;2c")
            'g' -> Unit // tab stops use the default every-8 layout
            'q' -> Unit // cursor style
            't' -> Unit // window manipulation
        }
    }

    private fun parseParams(raw: String): IntArray {
        if (raw.isEmpty()) return IntArray(0)
        val parts = raw.split(';', ':')
        return IntArray(parts.size) { parts[it].toIntOrNull()?.coerceAtLeast(0) ?: -1 }
    }

    private fun value(params: IntArray, index: Int, default: Int, allowZero: Boolean = false): Int {
        val raw = params.getOrNull(index) ?: return default
        if (raw < 0) return default
        if (raw == 0 && !allowZero) return default
        return raw
    }

    // ------------------------------------------------------------- operations

    private fun putChar(c: Char) {
        val width = Ansi.displayWidth(c.code)
        if (width == 0) return
        if (pendingWrap && autoWrap) {
            cursorColInternal = 0
            lineFeed()
        }
        pendingWrap = false
        var w = width
        if (w == 2 && cols < 2) w = 1
        if (w == 2 && cursorColInternal >= cols - 1) {
            cursorColInternal = 0
            lineFeed()
        }
        clearWideAt(cursorRowInternal, cursorColInternal)
        if (w == 2) clearWideAt(cursorRowInternal, cursorColInternal + 1)

        val line = screen[cursorRowInternal]
        val cell = line[cursorColInternal]
        cell.ch = c
        cell.fg = currentFg
        cell.bg = currentBg
        cell.bold = currentBold
        cell.italic = currentItalic
        cell.underline = currentUnderline
        cell.inverse = currentInverse
        cell.wide = w == 2
        cell.continuation = false

        if (w == 2) {
            val trail = line[cursorColInternal + 1]
            trail.ch = ' '
            trail.fg = currentFg
            trail.bg = currentBg
            trail.bold = currentBold
            trail.italic = currentItalic
            trail.underline = false
            trail.inverse = currentInverse
            trail.wide = false
            trail.continuation = true
        }

        cursorColInternal += w
        if (cursorColInternal >= cols) {
            cursorColInternal = cols - 1
            pendingWrap = autoWrap
        }
    }

    private fun clearWideAt(row: Int, col: Int) {
        if (row !in 0 until rows || col !in 0 until cols) return
        val line = screen[row]
        val cell = line[col]
        if (cell.continuation && col > 0) {
            line[col - 1].ch = ' '
            line[col - 1].wide = false
            line[col - 1].continuation = false
        }
        if (cell.wide && col + 1 < cols) {
            line[col + 1].ch = ' '
            line[col + 1].wide = false
            line[col + 1].continuation = false
        }
    }

    private fun lineFeed() {
        pendingWrap = false
        if (cursorRowInternal == scrollBottom) {
            scrollUp(1)
        } else if (cursorRowInternal < rows - 1) {
            cursorRowInternal++
        }
    }

    private fun reverseIndex() {
        pendingWrap = false
        if (cursorRowInternal == scrollTop) {
            scrollDown(1)
        } else if (cursorRowInternal > 0) {
            cursorRowInternal--
        }
    }

    private fun scrollUp(count: Int) {
        if (scrollTop > scrollBottom) return
        val regionHeight = scrollBottom - scrollTop + 1
        repeat(count.coerceIn(1, regionHeight)) {
            val removed = screen[scrollTop]
            for (r in scrollTop until scrollBottom) screen[r] = screen[r + 1]
            screen[scrollBottom] = blankLine()
            if (scrollTop == 0 && scrollBottom == rows - 1 && !isAlternateScreen) {
                if (scrollbackLimit > 0) {
                    scrollback.addLast(removed)
                    while (scrollback.size > scrollbackLimit) scrollback.removeFirst()
                }
            }
        }
    }

    private fun scrollDown(count: Int) {
        if (scrollTop > scrollBottom) return
        val regionHeight = scrollBottom - scrollTop + 1
        repeat(count.coerceIn(1, regionHeight)) {
            for (r in scrollBottom downTo scrollTop + 1) screen[r] = screen[r - 1]
            screen[scrollTop] = blankLine()
        }
    }

    private fun insertLines(count: Int) {
        if (cursorRowInternal < scrollTop || cursorRowInternal > scrollBottom) return
        val n = count.coerceIn(1, scrollBottom - cursorRowInternal + 1)
        for (r in scrollBottom downTo cursorRowInternal + n) screen[r] = screen[r - n]
        for (r in cursorRowInternal until cursorRowInternal + n) screen[r] = blankLine()
        cursorColInternal = 0
        pendingWrap = false
    }

    private fun deleteLines(count: Int) {
        if (cursorRowInternal < scrollTop || cursorRowInternal > scrollBottom) return
        val n = count.coerceIn(1, scrollBottom - cursorRowInternal + 1)
        for (r in cursorRowInternal..scrollBottom - n) screen[r] = screen[r + n]
        for (r in scrollBottom - n + 1..scrollBottom) screen[r] = blankLine()
        cursorColInternal = 0
        pendingWrap = false
    }

    private fun deleteChars(count: Int) {
        val n = count.coerceIn(1, cols - cursorColInternal)
        val line = screen[cursorRowInternal]
        for (c in cursorColInternal until cols - n) line[c].copyFrom(line[c + n])
        for (c in cols - n until cols) line[c].blank(currentBg)
        sanitizeRow(line)
        pendingWrap = false
    }

    private fun insertChars(count: Int) {
        val n = count.coerceIn(1, cols - cursorColInternal)
        val line = screen[cursorRowInternal]
        for (c in cols - 1 downTo cursorColInternal + n) line[c].copyFrom(line[c - n])
        for (c in cursorColInternal until cursorColInternal + n) line[c].blank(currentBg)
        sanitizeRow(line)
        pendingWrap = false
    }

    private fun eraseChars(count: Int) {
        val n = count.coerceIn(1, cols - cursorColInternal)
        val line = screen[cursorRowInternal]
        for (c in cursorColInternal until cursorColInternal + n) line[c].blank(currentBg)
        sanitizeRow(line)
        pendingWrap = false
    }

    private fun eraseLine(mode: Int) {
        val line = screen[cursorRowInternal]
        when (mode) {
            0 -> for (c in cursorColInternal until cols) line[c].blank(currentBg)
            1 -> for (c in 0..cursorColInternal.coerceAtMost(cols - 1)) line[c].blank(currentBg)
            2 -> for (c in 0 until cols) line[c].blank(currentBg)
        }
        sanitizeRow(line)
        pendingWrap = false
    }

    private fun eraseDisplay(mode: Int) {
        when (mode) {
            0 -> {
                eraseLine(0)
                for (r in cursorRowInternal + 1 until rows) screen[r] = blankLine()
            }
            1 -> {
                eraseLine(1)
                for (r in 0 until cursorRowInternal) screen[r] = blankLine()
            }
            2 -> {
                for (r in 0 until rows) screen[r] = blankLine()
            }
            3 -> scrollback.clear()
        }
        pendingWrap = false
    }

    private fun cursorUp(count: Int) {
        cursorRowInternal = max(scrollTop, cursorRowInternal - count)
        pendingWrap = false
    }

    private fun cursorDown(count: Int) {
        cursorRowInternal = min(scrollBottom, cursorRowInternal + count)
        pendingWrap = false
    }

    private fun cursorForward(count: Int) {
        cursorColInternal = min(cols - 1, cursorColInternal + count)
        pendingWrap = false
    }

    private fun cursorBackward(count: Int) {
        cursorColInternal = max(0, cursorColInternal - count)
        pendingWrap = false
    }

    private fun setScrollRegion(params: IntArray) {
        if (params.isEmpty() || params.all { it < 0 }) {
            scrollTop = 0
            scrollBottom = rows - 1
        } else {
            val top = (value(params, 0, 1) - 1).coerceIn(0, rows - 1)
            val bottom = (value(params, 1, rows) - 1).coerceIn(0, rows - 1)
            if (bottom > top) {
                scrollTop = top
                scrollBottom = bottom
            }
        }
        cursorRowInternal = 0
        cursorColInternal = 0
        pendingWrap = false
    }

    private fun deviceStatusReport(params: IntArray, prefix: Char) {
        if (prefix != ' ') return
        when (value(params, 0, 0, allowZero = true)) {
            5 -> onReply?.invoke("\u001b[0n")
            6 -> onReply?.invoke("\u001b[${cursorRowInternal + 1};${cursorColInternal + 1}R")
        }
    }

    private fun setMode(params: IntArray, enabled: Boolean, private: Boolean) {
        if (!private) {
            if (params.contains(20)) newlineMode = enabled
            return
        }
        for (mode in params) {
            when (mode) {
                1 -> applicationCursorKeys = enabled
                7 -> autoWrap = enabled
                25 -> cursorVisible = enabled
                47, 1047, 1049 -> {
                    if (enabled) enterAlternateScreen() else exitAlternateScreen()
                }
                2004 -> bracketedPaste = enabled
            }
        }
    }

    private var newlineMode = false

    private fun setColor(index: Int, foreground: Boolean) {
        val colour = Ansi.colour256(index)
        if (foreground) currentFg = colour else currentBg = colour
    }

    private fun applySgr(params: IntArray) {
        if (params.isEmpty()) {
            resetStyle()
            return
        }
        var i = 0
        while (i < params.size) {
            val raw = params[i]
            val p = if (raw < 0) 0 else raw
            when {
                p == 0 -> resetStyle()
                p == 1 -> currentBold = true
                p == 2 -> Unit
                p == 3 -> currentItalic = true
                p == 4 -> currentUnderline = true
                p == 7 -> currentInverse = true
                p == 22 -> currentBold = false
                p == 23 -> currentItalic = false
                p == 24 -> currentUnderline = false
                p == 27 -> currentInverse = false
                p in 30..37 -> currentFg = Ansi.palette[p - 30]
                p == 38 -> i += applyExtendedColour(params, i + 1, foreground = true)
                p == 39 -> currentFg = Ansi.DEFAULT_FG
                p in 40..47 -> currentBg = Ansi.palette[p - 40]
                p == 48 -> i += applyExtendedColour(params, i + 1, foreground = false)
                p == 49 -> currentBg = Ansi.DEFAULT_BG
                p in 90..97 -> currentFg = Ansi.palette[p - 90 + 8]
                p in 100..107 -> currentBg = Ansi.palette[p - 100 + 8]
            }
            i++
        }
    }

    private fun applyExtendedColour(params: IntArray, start: Int, foreground: Boolean): Int {
        val mode = params.getOrNull(start) ?: return 0
        when (mode) {
            5 -> {
                val index = params.getOrNull(start + 1) ?: return 1
                if (index >= 0) setColor(index, foreground)
                return 2
            }
            2 -> {
                var index = start + 1
                if (params.getOrNull(index) == -1) index++
                val r = params.getOrNull(index)?.coerceIn(0, 255) ?: 0
                val g = params.getOrNull(index + 1)?.coerceIn(0, 255) ?: 0
                val b = params.getOrNull(index + 2)?.coerceIn(0, 255) ?: 0
                val colour = 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
                if (foreground) currentFg = colour else currentBg = colour
                return index + 3 - start
            }
        }
        return 1
    }

    private fun resetStyle() {
        currentFg = Ansi.DEFAULT_FG
        currentBg = Ansi.DEFAULT_BG
        currentBold = false
        currentItalic = false
        currentUnderline = false
        currentInverse = false
    }

    private fun saveCursor() {
        savedCursor = SavedCursor(
            cursorRowInternal, cursorColInternal, currentFg, currentBg,
            currentBold, currentItalic, currentUnderline, currentInverse, pendingWrap
        )
    }

    private fun restoreCursor() {
        val saved = savedCursor ?: return
        cursorRowInternal = saved.row.coerceIn(0, rows - 1)
        cursorColInternal = saved.col.coerceIn(0, cols - 1)
        currentFg = saved.fg
        currentBg = saved.bg
        currentBold = saved.bold
        currentItalic = saved.italic
        currentUnderline = saved.underline
        currentInverse = saved.inverse
        pendingWrap = saved.pendingWrap
    }

    private fun enterAlternateScreen() {
        if (isAlternateScreen) return
        savedScreen = SavedScreen(
            screen, cursorRowInternal, cursorColInternal,
            scrollTop, scrollBottom, pendingWrap
        )
        isAlternateScreen = true
        screen = blankScreen(cols, rows)
        cursorRowInternal = 0
        cursorColInternal = 0
        scrollTop = 0
        scrollBottom = rows - 1
        pendingWrap = false
    }

    private fun exitAlternateScreen() {
        val saved = savedScreen ?: return
        screen = saved.screen
        cursorRowInternal = saved.row.coerceIn(0, rows - 1)
        cursorColInternal = saved.col.coerceIn(0, cols - 1)
        scrollTop = saved.top.coerceIn(0, rows - 1)
        scrollBottom = saved.bottom.coerceIn(scrollTop, rows - 1)
        pendingWrap = saved.pendingWrap
        savedScreen = null
        isAlternateScreen = false
    }

    private fun sanitizeRow(line: Array<Cell>) {
        var c = 0
        while (c < line.size) {
            val cell = line[c]
            if (cell.wide) {
                if (c + 1 >= line.size || !line[c + 1].continuation) {
                    cell.blank(cell.bg)
                } else {
                    c++
                }
            } else if (cell.continuation) {
                cell.blank(cell.bg)
            }
            c++
        }
    }

    private fun blankLine(): Array<Cell> = Array(cols) { Cell().apply { blank(currentBg) } }

    private fun appendLine(builder: StringBuilder, line: Array<Cell>) {
        var end = line.size
        while (end > 0 && line[end - 1].ch == ' ' && !line[end - 1].continuation) end--
        for (i in 0 until end) {
            if (!line[i].continuation) builder.append(line[i].ch)
        }
        builder.append('\n')
    }

    private data class SavedCursor(
        val row: Int,
        val col: Int,
        val fg: Int,
        val bg: Int,
        val bold: Boolean,
        val italic: Boolean,
        val underline: Boolean,
        val inverse: Boolean,
        val pendingWrap: Boolean
    )

    private class SavedScreen(
        var screen: Array<Array<Cell>>,
        var row: Int,
        var col: Int,
        var top: Int,
        var bottom: Int,
        var pendingWrap: Boolean
    )

    private val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)

    private var carry = ByteArray(0)

    private companion object {
        fun blankScreen(cols: Int, rows: Int): Array<Array<Cell>> =
            Array(rows) { Array(cols) { Cell() } }
    }
}
