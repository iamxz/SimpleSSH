package com.iamxz.simplessh.local

import com.iamxz.simplessh.terminal.Ansi
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.Executors

/**
 * Localized text used by [LocalShellSession]. Injected so the session stays
 * free of Android dependencies and can be exercised by JVM tests.
 */
class LocalShellMessages(
    val banner: String,
    val help: String,
    val commandFailed: (String?) -> String,
    val notADirectory: (String) -> String,
    val processNotAcceptingInput: String,
    val stdinClosed: String
)

/**
 * A small interactive shell that runs commands with the Android system shell
 * (`/system/bin/sh`) under the app's own UID.
 *
 * Android apps cannot easily allocate a real PTY without native code, so this
 * session implements the terminal-side line discipline itself: local echo,
 * backspace, history, tab completion and Ctrl shortcuts. Command output is
 * streamed to [emit] as UTF-8 bytes.
 */
class LocalShellSession(
    private val homeDir: File,
    private val tempDir: File,
    private val messages: LocalShellMessages,
    private val shellPath: String = defaultShell(),
    private val emit: (ByteArray) -> Unit,
    private val onExit: () -> Unit = {}
) : Closeable {

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "local-shell").apply { isDaemon = true }
    }
    private val lock = Any()

    private val buffer = StringBuilder()
    private var cursor = 0
    private val history = ArrayList<String>()
    private var historyIndex = 0
    private var historyDraft = ""
    private val extraEnv = LinkedHashMap<String, String>()

    private val home: File = try {
        homeDir.canonicalFile
    } catch (e: IOException) {
        homeDir.absoluteFile
    }
    private var cwd: File = home
    private var previousCwd: File? = null

    private var process: Process? = null
    private var processStdin: OutputStream? = null

    @Volatile
    private var running = false

    @Volatile
    private var closed = false

    private var lastOutputByte = -1

    val isBusy: Boolean get() = running

    fun start() {
        home.mkdirs()
        tempDir.mkdirs()
        loadHistory()
        emitBlock(messages.banner)
        printPrompt()
    }

    // ------------------------------------------------------------ line input

    fun type(text: String) {
        synchronized(lock) {
            for (char in text) handleChar(char)
        }
    }

    private fun handleChar(char: Char) {
        when (char) {
            '\r', '\n' -> submit()
            '\u007f', '\b' -> backspace()
            '\t' -> tab()
            '\u0003' -> interrupt()
            '\u0004' -> eof()
            '\u0001' -> moveHome()
            '\u0005' -> moveEnd()
            '\u000b' -> {
                buffer.setLength(cursor)
                redraw()
            }
            '\u000c' -> {
                emitText("\u001b[2J\u001b[H")
                redraw()
            }
            '\u0015' -> {
                buffer.delete(0, cursor)
                cursor = 0
                redraw()
            }
            else -> if (char.code >= 0x20) insertText(char.toString())
        }
    }

    fun submit() {
        synchronized(lock) {
            val line = buffer.toString()
            emitText("\r\n")
            buffer.setLength(0)
            cursor = 0

            if (running) {
                writeToRunningProcess(line + "\n")
                return@synchronized
            }
            if (line.isBlank()) {
                printPrompt()
                return@synchronized
            }
            addHistory(line)
            if (handleBuiltin(line)) return@synchronized
            execute(line)
        }
    }

    fun backspace() {
        synchronized(lock) {
            if (cursor > 0) {
                buffer.deleteCharAt(cursor - 1)
                cursor--
                redraw()
            }
        }
    }

    fun deleteForward() {
        synchronized(lock) {
            if (cursor < buffer.length) {
                buffer.deleteCharAt(cursor)
                redraw()
            }
        }
    }

    fun moveLeft() {
        synchronized(lock) {
            if (cursor > 0) {
                cursor--
                redraw()
            }
        }
    }

    fun moveRight() {
        synchronized(lock) {
            if (cursor < buffer.length) {
                cursor++
                redraw()
            }
        }
    }

    fun moveHome() {
        synchronized(lock) {
            cursor = 0
            redraw()
        }
    }

    fun moveEnd() {
        synchronized(lock) {
            cursor = buffer.length
            redraw()
        }
    }

    fun historyUp() {
        synchronized(lock) {
            if (history.isEmpty()) return@synchronized
            if (historyIndex == history.size) historyDraft = buffer.toString()
            if (historyIndex > 0) historyIndex--
            replaceLine(history[historyIndex])
        }
    }

    fun historyDown() {
        synchronized(lock) {
            if (historyIndex >= history.size) return@synchronized
            historyIndex++
            replaceLine(if (historyIndex >= history.size) historyDraft else history[historyIndex])
        }
    }

    fun tab() {
        synchronized(lock) {
            val text = buffer.toString()
            val tokenStart = text.lastIndexOfAny(charArrayOf(' ', '\t')) + 1
            val token = text.substring(tokenStart)
            if (token.isEmpty() && text.isEmpty()) {
                insertText("    ")
                return@synchronized
            }

            val slash = token.lastIndexOf('/')
            val dirPart = if (slash >= 0) token.substring(0, slash + 1) else ""
            val prefix = token.substring(slash + 1)
            val directory = resolvePath(if (dirPart.isEmpty()) "." else dirPart)
            val files = try {
                directory?.listFiles()?.toList().orEmpty()
            } catch (e: Exception) {
                emptyList()
            }
            val matches = files.filter { it.name.startsWith(prefix) }.sortedBy { it.name }

            when {
                matches.isEmpty() -> emitText("\u0007")
                matches.size == 1 -> {
                    val match = matches.first()
                    val completed = dirPart + match.name + if (match.isDirectory) "/" else ""
                    replaceToken(text, tokenStart, completed)
                }
                else -> {
                    val common = commonPrefix(matches.map { it.name })
                    if (common.length > prefix.length) {
                        replaceToken(text, tokenStart, dirPart + common)
                    } else {
                        emitText("\r\n")
                        matches.take(40).forEach { file ->
                            emitText(file.name + (if (file.isDirectory) "/" else "") + "  ")
                        }
                        emitText("\r\n")
                        redraw()
                    }
                }
            }
        }
    }

    fun escape() {
        synchronized(lock) {
            buffer.setLength(0)
            cursor = 0
            redraw()
        }
    }

    fun interrupt() {
        synchronized(lock) {
            emitText("^C\r\n")
            val active = process
            if (active == null) {
                buffer.setLength(0)
                cursor = 0
                printPrompt()
                return@synchronized
            }
            try {
                active.destroy()
            } catch (ignored: Exception) {
            }
            executor.execute {
                try {
                    Thread.sleep(1000)
                } catch (ignored: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return@execute
                }
                try {
                    active.exitValue()
                } catch (e: IllegalThreadStateException) {
                    active.destroy()
                } catch (ignored: Exception) {
                }
            }
        }
    }

    fun eof() {
        synchronized(lock) {
            val stdin = processStdin
            if (running && stdin != null) {
                emitText("\r\n")
                try {
                    stdin.close()
                } catch (ignored: IOException) {
                }
            } else {
                emitText("^D\r\n")
                printPrompt()
            }
        }
    }

    private fun insertText(text: String) {
        if (text.isEmpty()) return
        if (cursor == buffer.length) {
            buffer.append(text)
            cursor = buffer.length
            emitText(text)
        } else {
            buffer.insert(cursor, text)
            cursor += text.length
            redraw()
        }
    }

    private fun replaceLine(text: String) {
        buffer.setLength(0)
        buffer.append(text)
        cursor = buffer.length
        redraw()
    }

    private fun replaceToken(text: String, tokenStart: Int, replacement: String) {
        replaceLine(text.substring(0, tokenStart) + replacement)
    }

    // -------------------------------------------------------------- commands

    private fun execute(line: String) {
        val builder = ProcessBuilder(shellPath, "-c", line)
            .directory(cwd)
            .redirectErrorStream(true)
        builder.environment().apply {
            put("HOME", home.absolutePath)
            put("PWD", cwd.absolutePath)
            put("TMPDIR", tempDir.absolutePath)
            put("PATH", defaultPath())
            put("LANG", "en_US.UTF-8")
            put("TERM", "xterm-256color")
            putAll(extraEnv)
        }

        val started = try {
            builder.start()
        } catch (t: Throwable) {
            emitText(messages.commandFailed(t.message) + "\r\n")
            printPrompt()
            return
        }
        process = started
        processStdin = started.outputStream
        running = true
        lastOutputByte = -1
        executor.execute { pump(started) }
    }

    private fun pump(started: Process) {
        val buffer = ByteArray(8192)
        try {
            started.inputStream.use { input ->
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count > 0 && !closed) emit(normalizeNewlines(buffer, count))
                }
            }
        } catch (ignored: IOException) {
        }

        try {
            started.waitFor()
        } catch (ignored: InterruptedException) {
            Thread.currentThread().interrupt()
        }

        synchronized(lock) {
            if (closed) return@synchronized
            running = false
            if (process === started) {
                process = null
                processStdin = null
            }
            printPrompt()
        }
    }

    private fun writeToRunningProcess(text: String) {
        val stdin = processStdin
        if (stdin == null) {
            emitText(messages.processNotAcceptingInput + "\r\n")
            return
        }
        try {
            stdin.write(text.toByteArray(Charsets.UTF_8))
            stdin.flush()
        } catch (e: IOException) {
            emitText(messages.stdinClosed + "\r\n")
        }
    }

    private fun handleBuiltin(line: String): Boolean {
        val trimmed = line.trim()
        val command = trimmed.substringBefore(' ')
        val args = trimmed.substringAfter(' ', "").trim()
        when (command) {
            "help" -> {
                emitBlock(messages.help)
                printPrompt()
                return true
            }
            "exit", "logout" -> {
                onExit()
                return true
            }
            "cd" -> {
                changeDirectory(args)
                return true
            }
            "pwd" -> {
                emitText(cwd.absolutePath + "\r\n")
                printPrompt()
                return true
            }
            "clear" -> {
                emitText("\u001b[2J\u001b[H")
                printPrompt()
                return true
            }
            "history" -> {
                history.forEachIndexed { index, entry -> emitText("${index + 1}  $entry\r\n") }
                printPrompt()
                return true
            }
            "export" -> {
                exportVariable(args)
                return true
            }
            "unset" -> {
                if (args.isNotEmpty()) extraEnv.remove(args.substringBefore(' '))
                printPrompt()
                return true
            }
        }
        return false
    }

    private fun changeDirectory(args: String) {
        val target = when {
            args.isEmpty() -> home
            args == "-" -> previousCwd ?: run {
                failedCd(args)
                return
            }
            else -> resolvePath(args) ?: run {
                failedCd(args)
                return
            }
        }
        if (!target.isDirectory) {
            failedCd(args)
            return
        }
        if (args == "-") emitText(target.absolutePath + "\r\n")
        previousCwd = cwd
        cwd = target
        printPrompt()
    }

    private fun failedCd(args: String) {
        emitText(messages.notADirectory(args.ifEmpty { "~" }) + "\r\n")
        printPrompt()
    }

    private fun exportVariable(args: String) {
        if (args.isEmpty()) {
            val all = LinkedHashMap<String, String>()
            all.putAll(extraEnv)
            all["HOME"] = home.absolutePath
            all["PWD"] = cwd.absolutePath
            all["PATH"] = defaultPath()
            all.toSortedMap().forEach { (key, value) -> emitText("$key=$value\r\n") }
            printPrompt()
            return
        }
        val index = args.indexOf('=')
        if (index <= 0) {
            val name = args.substringBefore(' ')
            System.getenv(name)?.let { extraEnv[name] = it }
        } else {
            extraEnv[args.substring(0, index).trim()] = args.substring(index + 1)
        }
        printPrompt()
    }

    private fun resolvePath(path: String): File? {
        val cleaned = path.trim().trim('"', '\'')
        val expanded = when {
            cleaned == "~" -> home
            cleaned.startsWith("~/") -> File(home, cleaned.substring(2))
            cleaned.startsWith("~") -> home
            cleaned.startsWith("/") -> File(cleaned)
            else -> File(cwd, cleaned)
        }
        return try {
            expanded.canonicalFile
        } catch (e: IOException) {
            expanded.absoluteFile
        }
    }

    // --------------------------------------------------------------- display

    private fun promptText(): String = "\u001b[36m${displayCwd()}\u001b[0m $ "

    private fun displayCwd(): String {
        val homePath = home.absolutePath
        val path = cwd.absolutePath
        val displayed = when {
            path == homePath -> "~"
            path.startsWith("$homePath/") -> "~" + path.removePrefix(homePath)
            else -> path
        }
        return if (displayed.length > 42) "..." + displayed.takeLast(39) else displayed
    }

    private fun printPrompt() {
        emitText(promptText())
        if (buffer.isNotEmpty()) {
            emitText(buffer.toString())
            val trailing = displayWidthOf(buffer.substring(cursor))
            if (trailing > 0) emitText("\u001b[${trailing}D")
        }
    }

    private fun redraw() {
        emitText("\r\u001b[K" + promptText() + buffer)
        val trailing = displayWidthOf(buffer.substring(cursor))
        if (trailing > 0) emitText("\u001b[${trailing}D")
    }

    private fun displayWidthOf(text: CharSequence): Int {
        var width = 0
        var index = 0
        while (index < text.length) {
            val codePoint = Character.codePointAt(text, index)
            width += Ansi.displayWidth(codePoint)
            index += Character.charCount(codePoint)
        }
        return width
    }

    private fun addHistory(line: String) {
        if (history.lastOrNull() != line) {
            history.add(line)
            while (history.size > MAX_HISTORY) history.removeAt(0)
        }
        historyIndex = history.size
        historyDraft = ""
        saveHistory()
    }

    private fun loadHistory() {
        try {
            val file = File(home, HISTORY_FILE)
            if (!file.exists()) return
            file.readLines().takeLast(MAX_HISTORY).forEach { if (it.isNotBlank()) history.add(it) }
            historyIndex = history.size
        } catch (ignored: IOException) {
        }
    }

    private fun saveHistory() {
        try {
            File(home, HISTORY_FILE).writeText(history.takeLast(MAX_HISTORY).joinToString("\n"))
        } catch (ignored: IOException) {
        }
    }

    private fun emitText(text: String) = emit(text.toByteArray(Charsets.UTF_8))

    /** Emits a multi-line block with CRLF line endings and a trailing newline. */
    private fun emitBlock(text: String) {
        emitText(text.trimEnd('\n').replace("\n", "\r\n") + "\r\n")
    }

    /**
     * Converts bare LF bytes into CRLF because the terminal emulator needs an
     * explicit carriage return. UTF-8 multi-byte sequences are untouched.
     */
    private fun normalizeNewlines(data: ByteArray, length: Int): ByteArray {
        val out = ByteArrayOutputStream(length + 16)
        for (index in 0 until length) {
            val value = data[index].toInt() and 0xFF
            if (value == 0x0A && lastOutputByte != 0x0D) out.write(0x0D)
            out.write(value)
            lastOutputByte = value
        }
        return out.toByteArray()
    }

    private fun defaultPath(): String {
        val inherited = System.getenv("PATH").orEmpty()
        return if (inherited.contains("/system/bin")) {
            inherited
        } else {
            ANDROID_PATH + if (inherited.isEmpty()) "" else ":$inherited"
        }
    }

    private fun commonPrefix(values: List<String>): String {
        if (values.isEmpty()) return ""
        var prefix = values.first()
        for (value in values.drop(1)) {
            var index = 0
            while (index < prefix.length && index < value.length && prefix[index] == value[index]) index++
            prefix = prefix.substring(0, index)
            if (prefix.isEmpty()) break
        }
        return prefix
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            process?.destroy()
        } catch (ignored: Exception) {
        }
        try {
            processStdin?.close()
        } catch (ignored: IOException) {
        }
        synchronized(lock) { saveHistory() }
        executor.shutdownNow()
    }

    companion object {
        private const val MAX_HISTORY = 200
        private const val HISTORY_FILE = ".sshterm_history"
        private const val ANDROID_PATH =
            "/product/bin:/apex/com.android.runtime/bin:/apex/com.android.art/bin:" +
                "/system_ext/bin:/system/bin:/system/xbin:/odm/bin:/vendor/bin"

        fun defaultShell(): String {
            val candidates = listOf("/system/bin/sh", "/bin/sh", "/usr/bin/sh")
            return candidates.firstOrNull { File(it).canExecute() } ?: "/system/bin/sh"
        }
    }
}
