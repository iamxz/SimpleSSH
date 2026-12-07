package com.iamxz.simplessh.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.KeyEvent
import android.view.Menu
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.iamxz.simplessh.R
import com.iamxz.simplessh.data.Host
import com.iamxz.simplessh.data.HostStore
import com.iamxz.simplessh.local.LocalShellMessages
import com.iamxz.simplessh.local.LocalShellSession
import com.iamxz.simplessh.databinding.ActivityTerminalBinding
import com.iamxz.simplessh.ssh.HostKeyInfo
import com.iamxz.simplessh.ssh.SshConfig
import com.iamxz.simplessh.ssh.SshConnection
import com.iamxz.simplessh.util.applySystemBarAndImeInsets
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Interactive SSH terminal.
 *
 * The SSH connection runs on background threads. Taps are forwarded through a
 * hidden EditText so Android IMEs can deliver composed (e.g. Chinese) text.
 */
class TerminalActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTerminalBinding
    private lateinit var store: HostStore
    private lateinit var host: Host
    private lateinit var emulator: TerminalEmulator

    private var localMode = false
    private var localSession: LocalShellSession? = null

    private val executor = Executors.newCachedThreadPool()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var ssh: SshConnection? = null
    private var connecting = false
    private var sessionReady = false

    private var ctrlSticky = false
    private var altSticky = false
    private var suppressInput = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityTerminalBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { confirmExit() }
        binding.root.applySystemBarAndImeInsets()

        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false

        store = HostStore(this)
        localMode = intent.getBooleanExtra(EXTRA_LOCAL, false)
        if (localMode) {
            host = Host(
                id = LOCAL_HOST_ID,
                label = getString(R.string.local_terminal),
                host = "",
                username = ""
            )
            supportActionBar?.title = getString(R.string.local_terminal)
            supportActionBar?.subtitle = getString(R.string.local_terminal_subtitle)
        } else {
            val hostId = intent.getStringExtra(EXTRA_HOST_ID)
            val loaded = hostId?.let { store.find(it) }
            if (loaded == null) {
                Toast.makeText(this, R.string.connection_failed, Toast.LENGTH_SHORT).show()
                finish()
                return
            }
            host = loaded
            supportActionBar?.title = host.displayName
            supportActionBar?.subtitle = host.endpoint
        }

        emulator = TerminalEmulator()
        emulator.onReply = { reply -> sendRaw(reply) }
        emulator.onTitleChanged = { title ->
            if (title.isNotBlank()) supportActionBar?.title = title
        }

        binding.terminalView.setTerminalTheme(
            ContextCompat.getColor(this, R.color.terminal_bg),
            ContextCompat.getColor(this, R.color.terminal_fg),
            ContextCompat.getColor(this, R.color.terminal_cursor)
        )
        binding.terminalView.emulator = emulator
        binding.terminalView.textSizeSp = getSharedPreferences(PREFS, MODE_PRIVATE)
            .getFloat(KEY_FONT_SIZE, DEFAULT_FONT_SIZE)
        binding.terminalView.onResize = { cols, rows ->
            if (!localMode) ssh?.resize(cols, rows)
        }
        binding.terminalView.onTap = { showKeyboard() }

        setupInput()
        setupKeys()
        binding.retryButton.setOnClickListener { reconnect() }
        binding.hiddenInput.requestFocus()

        if (localMode) {
            binding.overlay.visibility = View.GONE
            binding.progress.visibility = View.GONE
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = confirmExit()
        })

        // Wait for the first layout so the PTY is opened with the real size.
        binding.terminalView.post {
            if (localMode) startLocalShell() else connect()
        }
    }

    // -------------------------------------------------------------- input

    private fun setupInput() {
        binding.hiddenInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (suppressInput || s == null || s.isEmpty()) return
                if (android.view.inputmethod.BaseInputConnection.getComposingSpanStart(s) >= 0) return
                val text = s.toString()
                suppressInput = true
                s.clear()
                suppressInput = false
                sendTypedText(text)
            }
        })
        binding.hiddenInput.setOnEditorActionListener { _, _, _ ->
            if (localMode) localSession?.submit() else sendRaw("\r")
            true
        }
    }

    private fun setupKeys() {
        binding.keyEsc.setOnClickListener {
            if (localMode) localSession?.escape() else sendRaw("\u001b")
        }
        binding.keyTab.setOnClickListener {
            if (localMode) localSession?.tab() else sendRaw("\t")
        }
        binding.keyCtrl.setOnClickListener { setCtrlSticky(!ctrlSticky) }
        binding.keyAlt.setOnClickListener { setAltSticky(!altSticky) }
        binding.keyLeft.setOnClickListener {
            if (localMode) localSession?.moveLeft() else sendCursorKey("D")
        }
        binding.keyUp.setOnClickListener {
            if (localMode) localSession?.historyUp() else sendCursorKey("A")
        }
        binding.keyDown.setOnClickListener {
            if (localMode) localSession?.historyDown() else sendCursorKey("B")
        }
        binding.keyRight.setOnClickListener {
            if (localMode) localSession?.moveRight() else sendCursorKey("C")
        }
        binding.keyCtrlC.setOnClickListener {
            if (localMode) localSession?.interrupt() else sendRaw("\u0003")
        }
        binding.keyPipe.setOnClickListener { sendSymbolKey("|") }
        binding.keyTilde.setOnClickListener { sendSymbolKey("~") }
        binding.keySlash.setOnClickListener { sendSymbolKey("/") }
        binding.keyMinus.setOnClickListener { sendSymbolKey("-") }
        binding.keyHome.setOnClickListener {
            if (localMode) localSession?.moveHome() else sendRaw("\u001b[H")
        }
        binding.keyEnd.setOnClickListener {
            if (localMode) localSession?.moveEnd() else sendRaw("\u001b[F")
        }
        binding.keyPaste.setOnClickListener { pasteFromClipboard() }
    }

    private fun sendCursorKey(suffix: String) {
        val sequence = if (emulator.applicationCursorKeys) {
            "\u001bO$suffix"
        } else {
            "\u001b[$suffix"
        }
        sendRaw(sequence)
    }

    private fun sendSymbolKey(symbol: String) {
        val payload = applyStickyModifiers(symbol)
        if (localMode) localSession?.type(payload) else sendRaw(payload)
    }

    private fun setCtrlSticky(enabled: Boolean) {
        ctrlSticky = enabled
        binding.keyCtrl.isSelected = enabled
    }

    private fun setAltSticky(enabled: Boolean) {
        altSticky = enabled
        binding.keyAlt.isSelected = enabled
    }

    /** Applies the sticky Ctrl/Alt modifiers to the next input and resets them. */
    private fun applyStickyModifiers(text: String): String {
        var payload = text
        if (ctrlSticky) {
            controlSequence(payload)?.let { payload = it }
            setCtrlSticky(false)
        }
        if (altSticky) {
            payload = "\u001b$payload"
            setAltSticky(false)
        }
        return payload
    }

    /** Text typed through the IME; newlines are normalised to Enter. */
    private fun sendTypedText(text: String) {
        if (text.isEmpty()) return
        val payload = applyStickyModifiers(text.replace("\r\n", "\r").replace('\n', '\r'))
        if (localMode) localSession?.type(payload) else sendRaw(payload)
    }

    private fun controlSequence(text: String): String? {
        if (text.isEmpty()) return null
        val code = text[0].code
        return when {
            code in 'a'.code..'z'.code -> ((code - 'a'.code + 1).toChar()).toString()
            code in 'A'.code..'Z'.code -> ((code - 'A'.code + 1).toChar()).toString()
            text[0] == ' ' || text[0] == '@' -> "\u0000"
            code in 0x5B..0x5F -> ((code - 0x40).toChar()).toString()
            text[0] == '?' -> "\u007f"
            else -> null
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (handleHardwareKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    private fun handleHardwareKey(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return false
        return when (event.keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (localMode) localSession?.submit() else sendRaw("\r")
                true
            }
            KeyEvent.KEYCODE_DEL -> {
                if (localMode) localSession?.backspace() else sendRaw("\u007f")
                true
            }
            KeyEvent.KEYCODE_FORWARD_DEL -> {
                if (localMode) localSession?.deleteForward() else sendRaw("\u001b[3~")
                true
            }
            KeyEvent.KEYCODE_TAB -> {
                if (localMode) localSession?.tab()
                else sendRaw(if (event.isShiftPressed) "\u001b[Z" else "\t")
                true
            }
            KeyEvent.KEYCODE_ESCAPE -> {
                if (localMode) localSession?.escape() else sendRaw("\u001b")
                true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (localMode) localSession?.historyUp() else sendCursorKey("A")
                true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (localMode) localSession?.historyDown() else sendCursorKey("B")
                true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (localMode) localSession?.moveLeft() else sendCursorKey("D")
                true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (localMode) localSession?.moveRight() else sendCursorKey("C")
                true
            }
            KeyEvent.KEYCODE_MOVE_HOME -> {
                if (localMode) localSession?.moveHome() else sendRaw("\u001b[H")
                true
            }
            KeyEvent.KEYCODE_MOVE_END -> {
                if (localMode) localSession?.moveEnd() else sendRaw("\u001b[F")
                true
            }
            KeyEvent.KEYCODE_PAGE_UP -> {
                binding.terminalView.scrollByLines(-10)
                true
            }
            KeyEvent.KEYCODE_PAGE_DOWN -> {
                binding.terminalView.scrollByLines(10)
                true
            }
            else -> {
                if (event.isCtrlPressed) {
                    val unicode = event.unicodeChar
                    if (unicode != 0) {
                        val sequence = controlSequence(unicode.toChar().toString())
                        if (sequence != null) {
                            if (localMode) localSession?.type(sequence) else sendRaw(sequence)
                            return true
                        }
                    }
                }
                if (event.isAltPressed) {
                    val unicode = event.unicodeChar
                    if (unicode != 0) {
                        val sequence = "\u001b" + unicode.toChar()
                        if (localMode) localSession?.type(sequence) else sendRaw(sequence)
                        return true
                    }
                }
                false
            }
        }
    }

    private fun showKeyboard() {
        binding.hiddenInput.requestFocus()
        val imm = getSystemService(InputMethodManager::class.java)
        imm?.showSoftInput(binding.hiddenInput, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideKeyboard() {
        val imm = getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(binding.hiddenInput.windowToken, 0)
    }

    // -------------------------------------------------------------- session

    private fun connect() {
        if (connecting || isFinishing || isDestroyed) return
        connecting = true
        sessionReady = false

        binding.overlay.visibility = View.VISIBLE
        binding.progress.visibility = View.VISIBLE
        binding.retryButton.visibility = View.GONE
        binding.statusText.text = getString(R.string.status_connecting, host.endpoint)

        val cols = emulator.cols
        val rows = emulator.rows
        val config = SshConfig(
            host = host.host.trim(),
            port = host.port,
            username = host.username,
            auth = host.auth,
            password = host.password,
            privateKey = host.privateKey,
            passphrase = host.passphrase
        )

        executor.execute {
            val connection = SshConnection(
                config = config,
                knownHostsFile = File(filesDir, KNOWN_HOSTS),
                hostKeyVerifier = ::askHostKey
            )
            try {
                connection.connect()
                mainHandler.post {
                    if (connecting) binding.statusText.text = getString(R.string.status_opening_shell)
                }
                connection.openShell(cols, rows)
                mainHandler.post {
                    ssh = connection
                    onConnected()
                    startReader(connection)
                }
            } catch (t: Throwable) {
                connection.close()
                mainHandler.post { onConnectFailed(t) }
            }
        }
    }

    private fun startLocalShell() {
        if (isFinishing || isDestroyed) return
        val homeDir = File(filesDir, "home").apply { mkdirs() }
        localSession = LocalShellSession(
            homeDir = homeDir,
            tempDir = cacheDir,
            messages = LocalShellMessages(
                banner = getString(R.string.local_shell_banner),
                help = getString(R.string.local_shell_help),
                commandFailed = { getString(R.string.local_shell_command_failed, it) },
                notADirectory = { getString(R.string.local_shell_not_a_directory, it) },
                processNotAcceptingInput = getString(R.string.local_shell_process_not_accepting_input),
                stdinClosed = getString(R.string.local_shell_stdin_closed)
            ),
            emit = { bytes ->
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    emulator.feed(bytes)
                    binding.terminalView.notifyDataChanged()
                }
            },
            onExit = {
                mainHandler.post { if (!isFinishing && !isDestroyed) finish() }
            }
        )
        localSession?.start()
        binding.terminalView.scrollToBottom()
        binding.hiddenInput.postDelayed({ if (!isFinishing && !isDestroyed) showKeyboard() }, 150)
    }

    private fun onConnected() {
        if (isFinishing || isDestroyed) return
        connecting = false
        sessionReady = true
        binding.overlay.visibility = View.GONE
        binding.progress.visibility = View.GONE
        binding.terminalView.scrollToBottom()
        ssh?.resize(emulator.cols, emulator.rows)
        binding.hiddenInput.postDelayed({ if (!isFinishing && !isDestroyed) showKeyboard() }, 150)
    }

    private fun onConnectFailed(error: Throwable) {
        if (isFinishing || isDestroyed) return
        connecting = false
        sessionReady = false
        ssh = null
        Log.w(TAG, "Connection failed", error)
        binding.progress.visibility = View.GONE
        binding.retryButton.visibility = View.VISIBLE
        binding.statusText.text = getString(
            R.string.status_failed,
            getString(R.string.connection_failed),
            describeError(error)
        )
        binding.overlay.visibility = View.VISIBLE
    }

    private fun startReader(connection: SshConnection) {
        executor.execute {
            val buffer = ByteArray(8192)
            try {
                while (true) {
                    val count = connection.read(buffer)
                    if (count < 0) break
                    if (count == 0) continue
                    val chunk = buffer.copyOf(count)
                    mainHandler.post {
                        if (isFinishing || isDestroyed) return@post
                        emulator.feed(chunk)
                        binding.terminalView.notifyDataChanged()
                    }
                }
            } catch (t: Throwable) {
                Log.d(TAG, "Reader stopped: ${t.message}")
            }
            mainHandler.post { onSessionEnded(connection) }
        }
    }

    private fun onSessionEnded(connection: SshConnection) {
        if (ssh !== connection || isFinishing || isDestroyed) {
            connection.close()
            return
        }
        ssh = null
        connecting = false
        sessionReady = false
        connection.close()
        binding.overlay.visibility = View.VISIBLE
        binding.progress.visibility = View.GONE
        binding.retryButton.visibility = View.VISIBLE
        binding.statusText.text = getString(R.string.disconnected)
        emulator.feed("\r\n")
        binding.terminalView.notifyDataChanged()
    }

    private fun disconnectSession() {
        if (localMode) return
        val connection = ssh ?: return
        sessionReady = false
        binding.overlay.visibility = View.VISIBLE
        binding.progress.visibility = View.GONE
        binding.retryButton.visibility = View.VISIBLE
        binding.statusText.text = getString(R.string.disconnected)
        executor.execute { connection.close() }
    }

    private fun reconnect() {
        if (localMode) return
        val old = ssh
        ssh = null
        connecting = false
        sessionReady = false
        executor.execute { old?.close() }
        emulator.reset()
        supportActionBar?.title = host.displayName
        binding.terminalView.notifyDataChanged()
        connect()
    }

    private fun askHostKey(info: HostKeyInfo): Boolean {
        val latch = CountDownLatch(1)
        val accepted = AtomicBoolean(false)
        val shown = AtomicBoolean(false)

        mainHandler.post {
            if (isFinishing || isDestroyed) {
                latch.countDown()
                return@post
            }
            val title = if (info.changed) R.string.host_key_changed_title else R.string.unknown_host_title
            val message = if (info.changed) {
                getString(R.string.host_key_changed_message, info.host, info.keyType, info.fingerprint)
            } else {
                getString(R.string.unknown_host_message, info.host, info.keyType, info.fingerprint)
            }
            MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(R.string.trust_and_continue) { _, _ ->
                    accepted.set(true)
                    latch.countDown()
                }
                .setNegativeButton(R.string.cancel) { _, _ -> latch.countDown() }
                .setOnCancelListener { latch.countDown() }
                .show()
            shown.set(true)
        }
        mainHandler.postDelayed({ if (!shown.get()) latch.countDown() }, 3000)

        return try {
            latch.await(120, TimeUnit.SECONDS)
            accepted.get()
        } catch (e: InterruptedException) {
            false
        }
    }

    private fun sendRaw(data: String) {
        if (localMode) {
            localSession?.type(data)
            return
        }
        val connection = ssh ?: return
        try {
            connection.write(data)
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to write to SSH channel", t)
            Toast.makeText(this, R.string.send_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun describeError(error: Throwable): String {
        val message = error.message.orEmpty()
        return when {
            message.contains("Auth fail", true) || message.contains("Auth cancel", true) ->
                getString(R.string.error_auth)
            message.contains("HostKey has been changed", true) ->
                getString(R.string.error_host_changed)
            message.contains("UnknownHostKey", true) || message.contains("UnknownHost", true) ->
                getString(R.string.error_unknown_host)
            message.contains("Connection refused", true) -> getString(R.string.error_refused)
            message.contains("timeout", true) || message.contains("timed out", true) ->
                getString(R.string.error_timeout)
            message.contains("unreachable", true) || message.contains("Network is", true) ->
                getString(R.string.error_network)
            message.isBlank() -> error.javaClass.simpleName
            else -> message
        }
    }

    // -------------------------------------------------------------- clipboard & menu

    private fun pasteFromClipboard() {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(this)?.toString()
        if (text.isNullOrEmpty()) return
        if (localMode) {
            localSession?.type(text)
            return
        }
        if (emulator.bracketedPaste) {
            sendRaw("\u001b[200~")
            sendRaw(text)
            sendRaw("\u001b[201~")
        } else {
            sendRaw(text)
        }
        binding.terminalView.scrollToBottom()
    }

    private fun copyAll() {
        val text = emulator.snapshotText()
        if (text.isBlank()) {
            Toast.makeText(this, R.string.nothing_to_copy, Toast.LENGTH_SHORT).show()
            return
        }
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("terminal", text))
        Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.terminal_menu, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_reconnect)?.isVisible = !localMode
        menu.findItem(R.id.action_disconnect)?.isVisible = !localMode
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_copy -> {
                copyAll()
                true
            }
            R.id.action_paste -> {
                pasteFromClipboard()
                true
            }
            R.id.action_clear -> {
                emulator.clearScreen()
                binding.terminalView.notifyDataChanged()
                true
            }
            R.id.action_font_increase -> {
                changeFontSize(2f)
                true
            }
            R.id.action_font_decrease -> {
                changeFontSize(-2f)
                true
            }
            R.id.action_reconnect -> {
                reconnect()
                true
            }
            R.id.action_disconnect -> {
                disconnectSession()
                true
            }
            android.R.id.home -> {
                confirmExit()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun changeFontSize(delta: Float) {
        val newSize = (binding.terminalView.textSizeSp + delta).coerceIn(8f, 32f)
        binding.terminalView.textSizeSp = newSize
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putFloat(KEY_FONT_SIZE, newSize)
            .apply()
    }

    private fun confirmExit() {
        if (localMode) {
            finish()
            return
        }
        if (!sessionReady && !connecting) {
            finish()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.exit_confirm_title)
            .setMessage(R.string.exit_confirm_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.exit) { _, _ ->
                sessionReady = false
                connecting = false
                val connection = ssh
                ssh = null
                if (connection != null) executor.execute { connection.close() }
                finish()
            }
            .show()
    }

    override fun onDestroy() {
        super.onDestroy()
        localSession?.close()
        localSession = null
        hideKeyboard()
        val connection = ssh
        ssh = null
        if (connection != null) executor.execute { connection.close() }
        executor.shutdown()
    }

    companion object {
        const val EXTRA_HOST_ID = "extra_host_id"
        const val EXTRA_LOCAL = "extra_local"
        private const val LOCAL_HOST_ID = "__local__"
        private const val TAG = "TerminalActivity"
        private const val KNOWN_HOSTS = "known_hosts"
        private const val PREFS = "terminal_prefs"
        private const val KEY_FONT_SIZE = "font_size"
        private const val DEFAULT_FONT_SIZE = 14f
    }
}
