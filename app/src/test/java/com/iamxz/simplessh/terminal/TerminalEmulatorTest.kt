package com.iamxz.simplessh.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalEmulatorTest {

    private fun text(emulator: TerminalEmulator, row: Int): String {
        val builder = StringBuilder()
        for (cell in emulator.screenRow(row)) {
            if (cell.continuation) continue
            builder.append(cell.ch)
        }
        return builder.toString().trimEnd()
    }

    private fun feed(emulator: TerminalEmulator, text: String) {
        emulator.feed(text.toByteArray(Charsets.UTF_8))
    }

    @Test
    fun writesPlainText() {
        val emulator = TerminalEmulator(cols = 20, rows = 3)
        feed(emulator, "hello")
        assertEquals("hello", text(emulator, 0))
        assertEquals(0, emulator.cursorRow)
        assertEquals(5, emulator.cursorCol)
    }

    @Test
    fun wrapsAtRightEdge() {
        val emulator = TerminalEmulator(cols = 5, rows = 3)
        feed(emulator, "abcdef")
        assertEquals("abcde", text(emulator, 0))
        assertEquals("f", text(emulator, 1))
        assertEquals(1, emulator.cursorRow)
        assertEquals(1, emulator.cursorCol)
    }

    @Test
    fun carriageReturnOverwritesLine() {
        val emulator = TerminalEmulator(cols = 10, rows = 3)
        feed(emulator, "abcdef\rxy")
        assertEquals("xycdef", text(emulator, 0))
    }

    @Test
    fun backspaceMovesCursor() {
        val emulator = TerminalEmulator(cols = 10, rows = 3)
        feed(emulator, "abc\bX")
        assertEquals("abX", text(emulator, 0))
    }

    @Test
    fun tabMovesToNextTabStop() {
        val emulator = TerminalEmulator(cols = 20, rows = 3)
        feed(emulator, "a\tb")
        assertEquals("a       b", text(emulator, 0))
    }

    @Test
    fun parsesBasicSgrColours() {
        val emulator = TerminalEmulator(cols = 10, rows = 2)
        feed(emulator, "\u001b[1;31mX")
        val cell = emulator.screenRow(0)[0]
        assertEquals(Ansi.palette[1], cell.fg)
        assertTrue(cell.bold)

        feed(emulator, "\u001b[0mY")
        val reset = emulator.screenRow(0)[1]
        assertEquals(Ansi.DEFAULT_FG, reset.fg)
        assertFalse(reset.bold)
    }

    @Test
    fun parses256AndTrueColour() {
        val emulator = TerminalEmulator(cols = 10, rows = 2)
        feed(emulator, "\u001b[38;5;196mX")
        assertEquals(Ansi.palette[196], emulator.screenRow(0)[0].fg)

        feed(emulator, "\u001b[38;2;1;2;3mY")
        assertEquals(0xFF010203.toInt(), emulator.screenRow(0)[1].fg)

        feed(emulator, "\u001b[48;2;10;20;30mZ")
        assertEquals(0xFF0A141E.toInt(), emulator.screenRow(0)[2].bg)
    }

    @Test
    fun cursorPositioningAndOverwrite() {
        val emulator = TerminalEmulator(cols = 10, rows = 3)
        feed(emulator, "abc\r\nDEF")
        feed(emulator, "\u001b[1;2H")
        assertEquals(0, emulator.cursorRow)
        assertEquals(1, emulator.cursorCol)
        feed(emulator, "Z")
        assertEquals("aZc", text(emulator, 0))
    }

    @Test
    fun erasesLineAndDisplay() {
        val emulator = TerminalEmulator(cols = 10, rows = 3)
        feed(emulator, "abc")
        feed(emulator, "\r\u001b[K")
        assertEquals("", text(emulator, 0))

        feed(emulator, "\u001b[Habc")
        feed(emulator, "\u001b[2J")
        assertEquals("", text(emulator, 0))
        assertEquals(3, emulator.cursorCol)
        feed(emulator, "X")
        assertEquals("   X", text(emulator, 0))
    }

    @Test
    fun scrollingPushesLinesIntoScrollback() {
        val emulator = TerminalEmulator(cols = 10, rows = 2)
        feed(emulator, "a\r\nb\r\nc")
        assertEquals(1, emulator.scrollbackLines.size)
        assertEquals("a", rowText(emulator.scrollbackLines[0]))
        assertEquals("b", text(emulator, 0))
        assertEquals("c", text(emulator, 1))
        assertTrue(emulator.snapshotText().contains("c"))
    }

    @Test
    fun scrollbackIsBounded() {
        val emulator = TerminalEmulator(cols = 10, rows = 2, scrollbackLimit = 3)
        repeat(10) { feed(emulator, "line$it\r\n") }
        assertEquals(3, emulator.scrollbackLines.size)
    }

    @Test
    fun alternateScreenIsRestored() {
        val emulator = TerminalEmulator(cols = 20, rows = 3)
        feed(emulator, "main")
        feed(emulator, "\u001b[?1049h")
        assertTrue(emulator.isAlternateScreen)
        assertEquals("", text(emulator, 0))
        feed(emulator, "alt")
        assertEquals("alt", text(emulator, 0))
        feed(emulator, "\u001b[?1049l")
        assertFalse(emulator.isAlternateScreen)
        assertEquals("main", text(emulator, 0))
        assertEquals(4, emulator.cursorCol)
    }

    @Test
    fun alternateScreenDoesNotFillScrollback() {
        val emulator = TerminalEmulator(cols = 10, rows = 2)
        feed(emulator, "\u001b[?1049h")
        repeat(10) { feed(emulator, "x\r\n") }
        assertEquals(0, emulator.scrollbackLines.size)
    }

    @Test
    fun resizeKeepsContent() {
        val emulator = TerminalEmulator(cols = 5, rows = 2)
        feed(emulator, "abc")
        emulator.resize(10, 3)
        assertEquals(10, emulator.cols)
        assertEquals(3, emulator.rows)
        assertEquals("abc", text(emulator, 0))
        feed(emulator, "def")
        assertEquals("abcdef", text(emulator, 0))
    }

    @Test
    fun wideCharactersUseTwoCells() {
        val emulator = TerminalEmulator(cols = 10, rows = 2)
        feed(emulator, "你好")
        val line = emulator.screenRow(0)
        assertEquals('你', line[0].ch)
        assertTrue(line[0].wide)
        assertTrue(line[1].continuation)
        assertEquals('好', line[2].ch)
        assertEquals(4, emulator.cursorCol)
    }

    @Test
    fun decodesUtf8SplitAcrossChunks() {
        val emulator = TerminalEmulator(cols = 10, rows = 2)
        val bytes = "你好".toByteArray(Charsets.UTF_8)
        emulator.feed(bytes, 2)
        assertEquals("", text(emulator, 0))
        emulator.feed(bytes.copyOfRange(2, bytes.size))
        assertEquals("你好", text(emulator, 0))
    }

    @Test
    fun reportsCursorPosition() {
        val emulator = TerminalEmulator(cols = 10, rows = 3)
        val replies = StringBuilder()
        emulator.onReply = { replies.append(it) }
        feed(emulator, "abc")
        feed(emulator, "\u001b[6n")
        assertEquals("\u001b[1;4R", replies.toString())
    }

    @Test
    fun updatesTitleFromOsc() {
        val emulator = TerminalEmulator()
        feed(emulator, "\u001b]0;my server\u0007")
        assertEquals("my server", emulator.title)
    }

    @Test
    fun togglesApplicationCursorKeysAndBracketedPaste() {
        val emulator = TerminalEmulator()
        feed(emulator, "\u001b[?1h\u001b[?2004h")
        assertTrue(emulator.applicationCursorKeys)
        assertTrue(emulator.bracketedPaste)
        feed(emulator, "\u001b[?1l\u001b[?2004l")
        assertFalse(emulator.applicationCursorKeys)
        assertFalse(emulator.bracketedPaste)
    }

    @Test
    fun hideCursorModeIsTracked() {
        val emulator = TerminalEmulator()
        feed(emulator, "\u001b[?25l")
        assertFalse(emulator.cursorVisible)
        feed(emulator, "\u001b[?25h")
        assertTrue(emulator.cursorVisible)
    }

    @Test
    fun fullResetClearsScreenAndScrollback() {
        val emulator = TerminalEmulator(cols = 10, rows = 2)
        feed(emulator, "a\r\nb\r\nc")
        feed(emulator, "\u001bc")
        assertEquals(0, emulator.scrollbackLines.size)
        assertEquals("", text(emulator, 0))
        assertEquals(0, emulator.cursorRow)
        assertEquals(0, emulator.cursorCol)
    }

    @Test
    fun snapshotTrimsTrailingBlankLines() {
        val emulator = TerminalEmulator(cols = 10, rows = 3)
        feed(emulator, "hello\r\nworld")
        assertEquals("hello\nworld", emulator.snapshotText())
    }

    private fun rowText(line: Array<Cell>): String {
        val builder = StringBuilder()
        for (cell in line) {
            if (cell.continuation) continue
            builder.append(cell.ch)
        }
        return builder.toString().trimEnd()
    }
}
