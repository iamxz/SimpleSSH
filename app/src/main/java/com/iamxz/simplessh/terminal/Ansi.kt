package com.iamxz.simplessh.terminal

/**
 * ANSI colour handling. Colours are stored as ARGB integers so that the
 * emulator stays independent from the Android framework.
 */
object Ansi {
    const val DEFAULT_FG = -1
    const val DEFAULT_BG = -2

    private val base16 = intArrayOf(
        0xFF0C0C0C.toInt(), 0xFFC50F1F.toInt(), 0xFF13A10E.toInt(), 0xFFC19C00.toInt(),
        0xFF0037DA.toInt(), 0xFF881798.toInt(), 0xFF3A96DD.toInt(), 0xFFCCCCCC.toInt(),
        0xFF767676.toInt(), 0xFFE74856.toInt(), 0xFF16C60C.toInt(), 0xFFF9F1A5.toInt(),
        0xFF3B78FF.toInt(), 0xFFB4009E.toInt(), 0xFF61D6D6.toInt(), 0xFFF2F2F2.toInt()
    )

    val palette: IntArray = IntArray(256).apply {
        base16.copyInto(this, 0, 0, 16)
        val levels = intArrayOf(0, 95, 135, 175, 215, 255)
        var index = 16
        for (r in 0..5) {
            for (g in 0..5) {
                for (b in 0..5) {
                    this[index++] = 0xFF000000.toInt() or (levels[r] shl 16) or (levels[g] shl 8) or levels[b]
                }
            }
        }
        for (i in 0..23) {
            val v = 8 + i * 10
            this[index++] = 0xFF000000.toInt() or (v shl 16) or (v shl 8) or v
        }
    }

    fun colour256(index: Int): Int = palette[index.coerceIn(0, 255)]

    /** Approximate Unicode display width (0, 1 or 2 columns). */
    fun displayWidth(codePoint: Int): Int {
        if (codePoint == 0) return 0
        if (codePoint < 0x20 || (codePoint in 0x7F..0x9F)) return 0
        if (Character.isISOControl(codePoint)) return 0
        when (Character.getType(codePoint)) {
            Character.NON_SPACING_MARK.toInt(),
            Character.ENCLOSING_MARK.toInt(),
            Character.COMBINING_SPACING_MARK.toInt() -> return 0
        }
        return if (isWide(codePoint)) 2 else 1
    }

    private fun isWide(cp: Int): Boolean = when {
        cp in 0x1100..0x115F -> true
        cp in 0x2E80..0x303E -> true
        cp in 0x3041..0x33FF -> true
        cp in 0x3400..0x4DBF -> true
        cp in 0x4E00..0x9FFF -> true
        cp in 0xA000..0xA4CF -> true
        cp in 0xA960..0xA97F -> true
        cp in 0xAC00..0xD7A3 -> true
        cp in 0xF900..0xFAFF -> true
        cp in 0xFE10..0xFE19 -> true
        cp in 0xFE30..0xFE6F -> true
        cp in 0xFF00..0xFF60 -> true
        cp in 0xFFE0..0xFFE6 -> true
        cp in 0x1B000..0x1B2FF -> true
        cp in 0x1F000..0x1F02F -> true
        cp in 0x1F0A0..0x1F0FF -> true
        cp in 0x1F100..0x1F1AD -> true
        cp in 0x1F200..0x1F2FF -> true
        cp in 0x1F300..0x1F64F -> true
        cp in 0x1F680..0x1F6FF -> true
        cp in 0x1F900..0x1F9FF -> true
        cp in 0x1FA70..0x1FAFF -> true
        cp in 0x20000..0x3FFFD -> true
        else -> false
    }
}
