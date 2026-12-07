package com.iamxz.simplessh.terminal

/** A single character cell of the terminal screen. */
class Cell {
    var ch: Char = ' '
    var fg: Int = Ansi.DEFAULT_FG
    var bg: Int = Ansi.DEFAULT_BG
    var bold: Boolean = false
    var italic: Boolean = false
    var underline: Boolean = false
    var inverse: Boolean = false

    /** Leading cell of a double width character. */
    var wide: Boolean = false

    /** Trailing cell that belongs to the preceding double width character. */
    var continuation: Boolean = false

    fun copyFrom(other: Cell) {
        ch = other.ch
        fg = other.fg
        bg = other.bg
        bold = other.bold
        italic = other.italic
        underline = other.underline
        inverse = other.inverse
        wide = other.wide
        continuation = other.continuation
    }

    fun blank(background: Int = Ansi.DEFAULT_BG) {
        ch = ' '
        fg = Ansi.DEFAULT_FG
        bg = background
        bold = false
        italic = false
        underline = false
        inverse = false
        wide = false
        continuation = false
    }
}
