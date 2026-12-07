package com.iamxz.simplessh.session

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.compose.ui.graphics.Color
import com.iamxz.simplessh.R
import com.iamxz.simplessh.data.Host
import com.iamxz.simplessh.ssh.HostKeyInfo
import com.iamxz.simplessh.ssh.SshConfig
import com.iamxz.simplessh.ssh.SshConnection
import com.iamxz.simplessh.terminal.MouseReporting
import org.connectbot.terminal.TerminalEmulator
import org.connectbot.terminal.TerminalEmulatorFactory
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * A live terminal session owned by [TerminalSessionManager] rather than by an
 * activity.
 *
 * The SSH channel, its reader thread and the terminal state all live here, so
 * closing the terminal screen does not drop the connection: the session keeps
 * running in the background and the host list can offer to resume it later.
 *
 * Terminal emulation comes from `org.connectbot:termlib` (libvterm). That state
 * is UI independent, so detaching the Compose terminal keeps the screen; a new
 * one simply attaches to the same [emulator].
 */
class TerminalSession internal constructor(
    private val appContext: Context,
    val id: String,
    val host: Host?,
    private val onInactive: (TerminalSession) -> Unit
) {

    enum class State { IDLE, CONNECTING, OPENING_SHELL, CONNECTED, DISCONNECTED, FAILED, CLOSED }

    interface Listener {
        /** The state or the window title changed. Always called on the main thread. */
        fun onSessionUpdated()
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "SimpleSSH-Session").apply { isDaemon = true }
    }
    // JSch writes to the socket synchronously, so terminal input must never be
    // sent from the main thread. A single thread also preserves keystroke order.
    private val writeExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "SimpleSSH-Writer").apply { isDaemon = true }
    }
    private val listeners = CopyOnWriteArrayList<Listener>()

    /** Tracks whether the remote asked for mouse input, so taps can be forwarded. */
    private val mouse = MouseReporting()

    @Volatile
    var state: State = State.IDLE
        private set

    @Volatile
    var error: Throwable? = null
        private set

    @Volatile
    var title: String = host?.displayName ?: appContext.getString(R.string.terminal_default_title)
        private set

    val endpoint: String
        get() = host?.endpoint.orEmpty()

    val isActive: Boolean
        get() = state == State.CONNECTING ||
            state == State.OPENING_SHELL ||
            state == State.CONNECTED

    val hasListeners: Boolean
        get() = listeners.isNotEmpty()

    /**
     * Terminal state, shared by every screen that attaches to this session.
     *
     * Keyboard output — including terminal replies such as cursor position
     * reports — is written straight back to the remote side, resizes are
     * forwarded to the PTY, and OSC 52 clipboard writes land on the system
     * clipboard.
     */
    val emulator: TerminalEmulator = TerminalEmulatorFactory.create(
        looper = Looper.getMainLooper(),
        initialRows = TerminalSessionManager.lastRows(),
        initialCols = TerminalSessionManager.lastColumns(),
        defaultForeground = Color(TERMINAL_FOREGROUND),
        defaultBackground = Color(TERMINAL_BACKGROUND),
        onKeyboardInput = { data -> writeToRemote(data) },
        onResize = { dimensions -> applyGrid(dimensions.columns, dimensions.rows) },
        onClipboardCopy = { text -> copyToSystemClipboard(text) }
    )

    @Volatile
    private var ssh: SshConnection? = null
    private var started = false

    @Volatile
    private var disposed = false

    fun addListener(listener: Listener) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    /**
     * Opens the transport. Safe to call every time an activity attaches; only
     * the first call has an effect.
     */
    fun start() {
        if (started || disposed) return
        started = true
        connect()
    }

    // -------------------------------------------------------------- lifecycle

    /** Reconnects an already running SSH session, keeping the same object. */
    fun reconnect() {
        if (disposed) return
        if (state == State.CONNECTING || state == State.OPENING_SHELL) return
        val previous = ssh
        ssh = null
        if (previous != null) safeClose(previous)
        emulator.clearScreen()
        title = host?.displayName ?: title
        error = null
        notifyUpdated()
        connect()
    }

    /** Closes the transport but keeps the object (the screen shows "disconnected"). */
    fun disconnect() {
        if (disposed) return
        val connection = ssh
        ssh = null
        if (connection != null) safeClose(connection)
        error = null
        setState(State.DISCONNECTED)
    }

    /** Releases every resource. The session cannot be used afterwards. */
    fun close() {
        if (disposed) return
        disposed = true
        val alreadyClosed = state == State.CLOSED
        state = State.CLOSED
        if (!alreadyClosed) notifyUpdated()

        val connection = ssh
        ssh = null
        if (connection != null) {
            try {
                executor.execute { connection.close() }
            } catch (ignored: RejectedExecutionException) {
                try {
                    connection.close()
                } catch (t: Throwable) {
                    Log.d(TAG, "Unable to close SSH connection", t)
                }
            }
        }
        emulator.close()
        listeners.clear()
        executor.shutdown()
        writeExecutor.shutdown()
    }

    // ------------------------------------------------------------- connection

    private fun connect() {
        val target = host ?: return
        if (disposed) return
        error = null
        setState(State.CONNECTING)

        // The view drives the grid; the emulator already holds whatever size the
        // last screen used, so the PTY is opened at that size right away.
        val dimensions = emulator.dimensions
        val config = SshConfig(
            host = target.host.trim(),
            port = target.port,
            username = target.username,
            auth = target.auth,
            password = target.password,
            privateKey = target.privateKey,
            passphrase = target.passphrase
        )

        executor.execute {
            val connection = SshConnection(
                config = config,
                knownHostsFile = File(appContext.filesDir, KNOWN_HOSTS),
                hostKeyVerifier = ::verifyHostKey
            )
            try {
                connection.connect()
                if (disposed) {
                    connection.close()
                    return@execute
                }
                setState(State.OPENING_SHELL)
                connection.openShell(dimensions.columns, dimensions.rows)
                if (disposed) {
                    connection.close()
                    return@execute
                }
                mainHandler.post {
                    if (disposed || state == State.CLOSED) {
                        safeClose(connection)
                        return@post
                    }
                    ssh = connection
                    setState(State.CONNECTED)
                    // The screen may have settled on another size meanwhile.
                    val current = emulator.dimensions
                    if (current.columns != dimensions.columns || current.rows != dimensions.rows) {
                        writeExecutor.execute { connection.resize(current.columns, current.rows) }
                    }
                    startReader(connection)
                }
            } catch (t: Throwable) {
                safeClose(connection)
                Log.w(TAG, "Connection failed", t)
                mainHandler.post {
                    if (disposed || state == State.CLOSED) return@post
                    error = t
                    setState(State.FAILED)
                }
            }
        }
    }

    private fun startReader(connection: SshConnection) {
        try {
            executor.execute {
                val buffer = ByteArray(8192)
                try {
                    while (!disposed) {
                        val count = connection.read(buffer)
                        if (count < 0) break
                        mouse.feed(buffer, count)
                        // writeInput is mutex protected and safe from this thread;
                        // the emulator batches its own frame updates.
                        emulator.writeInput(buffer, 0, count)
                    }
                } catch (t: Throwable) {
                    Log.d(TAG, "Reader stopped: ${t.message}")
                }
                mainHandler.post { onTransportEnded(connection) }
            }
        } catch (ignored: RejectedExecutionException) {
        }
    }

    private fun onTransportEnded(connection: SshConnection) {
        if (disposed) return
        if (ssh !== connection) {
            safeClose(connection)
            return
        }
        ssh = null
        safeClose(connection)
        setState(State.DISCONNECTED)
    }

    // ----------------------------------------------------------------- output

    private fun setState(newState: State) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { setState(newState) }
            return
        }
        if (disposed || state == State.CLOSED || state == newState) return
        state = newState
        notifyUpdated()
        if (newState == State.DISCONNECTED || newState == State.FAILED) {
            onInactive(this)
        }
    }

    private fun notifyUpdated() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { notifyUpdated() }
            return
        }
        listeners.forEach { it.onSessionUpdated() }
    }

    private fun safeClose(connection: SshConnection) {
        try {
            executor.execute { connection.close() }
        } catch (ignored: RejectedExecutionException) {
            try {
                connection.close()
            } catch (t: Throwable) {
                Log.d(TAG, "Unable to close SSH connection", t)
            }
        }
    }

    private fun verifyHostKey(info: HostKeyInfo): Boolean =
        TerminalSessionManager.hostKeyPrompter?.confirmHostKey(info) ?: false

    // ------------------------------------------------------------------ input

    /**
     * Sends a key from `org.connectbot.terminal.VTermKey` so the emulator can
     * honour application cursor mode and the other key encodings.
     */
    fun pressKey(key: Int, modifiers: Int = 0) {
        if (disposed) return
        emulator.dispatchKey(modifiers, key)
    }

    /** Sends a typed character, honouring the sticky Ctrl / Alt modifiers. */
    fun typeCharacter(codePoint: Int, modifiers: Int = 0) {
        if (disposed) return
        emulator.dispatchCharacter(modifiers, codePoint)
    }

    /** True when the remote application wants mouse input (opencode, htop, ...). */
    val mouseReportingEnabled: Boolean
        get() = mouse.enabled

    /**
     * Forwards a tap on a zero-based terminal cell as a left click. Does nothing
     * unless the remote application enabled mouse reporting, so ordinary taps
     * keep their normal meaning (focus, keyboard, selection).
     */
    fun sendMouseClick(col: Int, row: Int) {
        if (disposed) return
        val encoded = mouse.encodeClick(col, row) ?: return
        writeToRemote(encoded)
    }

    /** Pastes text, wrapped in bracketed-paste markers when the remote asked for them. */
    fun paste(text: String) {
        if (disposed || text.isEmpty()) return
        emulator.pasteText(text)
    }

    /**
     * Forwards the grid the terminal widget settled on to the remote PTY and
     * remembers it, so the next session opens at the size the user last saw.
     */
    private fun applyGrid(cols: Int, rows: Int) {
        if (cols <= 0 || rows <= 0) return
        TerminalSessionManager.rememberGrid(cols, rows)
        val connection = ssh ?: return
        if (!connection.isShellOpen) return
        try {
            writeExecutor.execute { connection.resize(cols, rows) }
        } catch (ignored: RejectedExecutionException) {
        }
    }

    private fun writeToRemote(data: ByteArray) {
        val connection = ssh ?: return
        if (!connection.isShellOpen) return
        try {
            writeExecutor.execute {
                if (!connection.isShellOpen) return@execute
                try {
                    connection.write(data)
                } catch (t: Throwable) {
                    Log.w(TAG, "Unable to write to SSH channel", t)
                    mainHandler.post {
                        if (disposed || state == State.CLOSED || ssh !== connection) return@post
                        Toast.makeText(appContext, R.string.send_failed, Toast.LENGTH_SHORT).show()
                        ssh = null
                        safeClose(connection)
                        setState(State.DISCONNECTED)
                    }
                }
            }
        } catch (ignored: RejectedExecutionException) {
        }
    }

    private fun copyToSystemClipboard(text: String) {
        if (text.isEmpty()) return
        mainHandler.post {
            val clipboard = appContext.getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText("terminal", text))
        }
    }

    companion object {
        private const val TAG = "TerminalSession"
        private const val KNOWN_HOSTS = "known_hosts"

        /** Terminal colours, matching `R.color.terminal_fg` / `terminal_bg`. */
        const val TERMINAL_FOREGROUND = 0xFFCCCCCC.toInt()
        const val TERMINAL_BACKGROUND = 0xFF0C0C0C.toInt()

        // libvterm VTermModifier bit flags (vterm_keycodes.h).
        const val MODIFIER_SHIFT = 1
        const val MODIFIER_ALT = 2
        const val MODIFIER_CTRL = 4
    }
}
