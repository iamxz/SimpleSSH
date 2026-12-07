package com.iamxz.simplessh.terminal

/**
 * Watches the SSH byte stream for the sequences that switch mouse reporting on,
 * and encodes a tap in whichever protocol the remote application asked for.
 *
 * The terminal library we use (`org.connectbot:termlib`) renders the screen and
 * handles selection and scrolling, but it has no mouse API of its own. Without
 * this bridge a tap on a full-screen application (opencode, htop, midnight
 * commander, ...) can never reach the application's own buttons.
 *
 * This is not escape-sequence emulation: it only remembers `DECSET`/`DECRST`
 * for the mouse modes, so it must stay tiny.
 */
class MouseReporting {

    /** The remote application enabled mouse reporting (DECSET 9/1000/1002/1003). */
    @Volatile
    var enabled: Boolean = false
        private set

    /** Clicks must be encoded with the SGR protocol (DECSET 1006). */
    @Volatile
    var sgrEncoding: Boolean = false
        private set

    // 0 = ground, 1 = saw ESC, 2 = saw "ESC [", 3 = collecting "ESC [ ?" parameters.
    private var state = 0
    private val params = IntArray(8)
    private var count = 0
    private var current = -1

    /** Feeds transport bytes; safe to call with sequences split across chunks. */
    fun feed(data: ByteArray, length: Int) {
        for (i in 0 until length) {
            val b = data[i].toInt() and 0xFF
            when (state) {
                0 -> if (b == 0x1B) state = 1
                1 -> state = if (b == '['.code) 2 else 0
                2 -> if (b == '?'.code) {
                    count = 0
                    current = -1
                    state = 3
                } else {
                    state = 0
                }
                3 -> when {
                    b in '0'.code..'9'.code ->
                        current = if (current < 0) b - '0'.code else (current * 10 + (b - '0'.code)).coerceAtMost(9999)
                    b == ';'.code -> {
                        addParam()
                        current = -1
                    }
                    b == 'h'.code || b == 'l'.code -> {
                        addParam()
                        apply(enabled = b == 'h'.code)
                        state = 0
                    }
                    else -> state = 0
                }
            }
        }
    }

    /**
     * Encodes a left click on a zero-based cell, or returns null when the remote
     * side never asked for mouse input — then the tap belongs to the terminal
     * itself (focus, keyboard, text selection).
     */
    fun encodeClick(col: Int, row: Int): ByteArray? {
        if (!enabled) return null
        val c = col + 1
        val r = row + 1
        val text = if (sgrEncoding) {
            // SGR: press then release, both with the same cell.
            "\u001b[<0;$c;${r}M\u001b[<0;$c;${r}m"
        } else {
            // X10: button + 32, column + 32, row + 32; release is button 3.
            val cx = (col + 33).toChar()
            val cy = (row + 33).toChar()
            "\u001b[M${' '}$cx$cy" + "\u001b[M${(3 + 32).toChar()}$cx$cy"
        }
        // One byte per character: the coordinates are already raw 8-bit values.
        return text.toByteArray(Charsets.ISO_8859_1)
    }

    private fun addParam() {
        if (count < params.size) params[count++] = if (current < 0) 0 else current
    }

    private fun apply(enabled: Boolean) {
        for (i in 0 until count) {
            when (params[i]) {
                9, 1000, 1002, 1003 -> this.enabled = enabled
                1006, 1015 -> sgrEncoding = enabled
            }
        }
    }
}
