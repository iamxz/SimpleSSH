package com.iamxz.simplessh.terminal

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.Menu
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.iamxz.simplessh.R
import com.iamxz.simplessh.data.Host
import com.iamxz.simplessh.data.HostStore
import com.iamxz.simplessh.databinding.ActivityTerminalBinding
import com.iamxz.simplessh.session.TerminalSession
import com.iamxz.simplessh.session.TerminalSessionManager
import com.iamxz.simplessh.ssh.HostKeyInfo
import com.iamxz.simplessh.util.applySystemBarAndImeInsets
import org.connectbot.terminal.ModifierManager
import org.connectbot.terminal.SelectionController
import org.connectbot.terminal.Terminal
import org.connectbot.terminal.TerminalEmulator
import org.connectbot.terminal.VTermKey
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Interactive terminal screen.
 *
 * The connection and the terminal state live in a [TerminalSession] owned by
 * [TerminalSessionManager], so pressing back only detaches this screen: the
 * shell keeps running and can be resumed from the host list. Rendering, the
 * soft keyboard, selection and pinch-to-zoom come from the Compose `Terminal`
 * widget in `org.connectbot:termlib`.
 */
class TerminalActivity : AppCompatActivity(),
    TerminalSession.Listener,
    TerminalSessionManager.HostKeyPrompter {

    private lateinit var binding: ActivityTerminalBinding
    private lateinit var store: HostStore

    private var host: Host? = null
    private var session: TerminalSession? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    private var ctrlSticky = false
    private var altSticky = false
    private var lastRenderedState: TerminalSession.State? = null

    /** Emulator drawn by the Compose terminal; null until a session is bound. */
    private val activeEmulator = mutableStateOf<TerminalEmulator?>(null)
    private val fontSizeSp = mutableStateOf(DEFAULT_FONT_SIZE)

    /** Supplied by the terminal widget so the menu can copy the whole screen. */
    private var selectionController: SelectionController? = null

    /**
     * Hands the on-screen Ctrl / Alt buttons to the terminal widget, which
     * applies them to soft-keyboard and hardware input as one-shot modifiers.
     */
    private val modifierManager = object : ModifierManager {
        override fun isCtrlActive(): Boolean = ctrlSticky
        override fun isAltActive(): Boolean = altSticky
        override fun isShiftActive(): Boolean = false
        override fun clearTransients() = clearStickyModifiers()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityTerminalBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { leaveToBackground() }
        binding.root.applySystemBarAndImeInsets()

        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false

        store = HostStore(this)
        val hostId = intent.getStringExtra(EXTRA_HOST_ID)
        // A running session keeps its own host snapshot, so it stays
        // resumable even after the host entry was deleted.
        val loaded = TerminalSessionManager.find(hostId)?.host
            ?: hostId?.let { store.find(it) }
        if (loaded == null) {
            Toast.makeText(this, R.string.connection_failed, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        host = loaded
        supportActionBar?.title = loaded.displayName
        supportActionBar?.subtitle = loaded.endpoint
        binding.statusText.text = getString(R.string.status_connecting, loaded.endpoint)

        fontSizeSp.value = getSharedPreferences(PREFS, MODE_PRIVATE)
            .getFloat(KEY_FONT_SIZE, DEFAULT_FONT_SIZE)

        setupTerminal()
        setupKeys()
        binding.retryButton.setOnClickListener { retryConnection() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = leaveToBackground()
        })

        // Wait for the first layout so the PTY is opened with the real size.
        binding.terminalView.post {
            if (isFinishing || isDestroyed) return@post
            val target = host ?: return@post
            bindSession(TerminalSessionManager.openHost(this, target))
        }
    }

    override fun onStart() {
        super.onStart()
        TerminalSessionManager.hostKeyPrompter = this
        session?.let {
            it.addListener(this)
            renderSession()
        }
    }

    override fun onStop() {
        session?.removeListener(this)
        if (TerminalSessionManager.hostKeyPrompter === this) {
            TerminalSessionManager.hostKeyPrompter = null
        }
        super.onStop()
    }

    override fun onDestroy() {
        super.onDestroy()
        session?.removeListener(this)
        // A live session keeps running in the background; a failed or closed
        // one has nobody left to resume it, so release its threads.
        if (session?.isActive != true) session?.close()
        activeEmulator.value = null
        selectionController = null
    }

    // -------------------------------------------------------------- lifecycle

    private fun setupTerminal() {
        binding.terminalView.setContent {
            val emulator = activeEmulator.value
            if (emulator != null) {
                MaterialTheme {
                    // Re-keying on the font size re-lays out the grid when the
                    // menu changes it; the emulator keeps the screen contents.
                    key(fontSizeSp.value) {
                        val boxSize = remember { mutableStateOf(IntSize.Zero) }
                        Terminal(
                            terminalEmulator = emulator,
                            modifier = Modifier
                                .fillMaxSize()
                                .onSizeChanged { boxSize.value = it }
                                // Full-screen applications that enable mouse reporting
                                // expect clicks; the widget has no mouse API, so observe
                                // taps here without consuming them and forward a click.
                                .pointerInput(emulator) {
                                    awaitPointerEventScope {
                                        var downAt: Offset? = null
                                        var downTime = 0L
                                        var moved = false
                                        while (true) {
                                            val event = awaitPointerEvent(PointerEventPass.Initial)
                                            if (event.changes.size > 1) {
                                                // Pinch to zoom: never a click.
                                                downAt = null
                                                continue
                                            }
                                            val change = event.changes.firstOrNull() ?: continue
                                            val position = change.position
                                            if (change.pressed && !change.previousPressed) {
                                                downAt = position
                                                downTime = change.uptimeMillis
                                                moved = false
                                            } else if (change.pressed) {
                                                val start = downAt
                                                if (start != null &&
                                                    (position - start).getDistance() > viewConfiguration.touchSlop
                                                ) {
                                                    moved = true
                                                }
                                            } else if (change.previousPressed) {
                                                val start = downAt
                                                downAt = null
                                                if (start != null && !moved &&
                                                    change.uptimeMillis - downTime <= TAP_TIMEOUT_MS
                                                ) {
                                                    forwardTap(start, boxSize.value, emulator)
                                                }
                                            }
                                        }
                                    }
                                },
                            initialFontSize = fontSizeSp.value.sp,
                            backgroundColor = Color(TerminalSession.TERMINAL_BACKGROUND),
                            foregroundColor = Color(TerminalSession.TERMINAL_FOREGROUND),
                            keyboardEnabled = true,
                            showSoftKeyboard = true,
                            modifierManager = modifierManager,
                            onSelectionControllerAvailable = { selectionController = it },
                            onPasteRequest = { pasteFromClipboard() }
                        )
                    }
                }
            }
        }
    }

    /**
     * Maps a tap inside the terminal to a cell and forwards it as a left click.
     * Does nothing unless the remote application asked for mouse input.
     */
    private fun forwardTap(position: Offset, size: IntSize, emulator: TerminalEmulator) {
        val current = session ?: return
        if (!current.mouseReportingEnabled) return
        val dimensions = emulator.dimensions
        if (size.width <= 0 || size.height <= 0 ||
            dimensions.columns <= 0 || dimensions.rows <= 0
        ) {
            return
        }
        val cellWidth = size.width.toFloat() / dimensions.columns
        val cellHeight = size.height.toFloat() / dimensions.rows
        if (cellWidth <= 0f || cellHeight <= 0f) return
        val col = (position.x / cellWidth).toInt().coerceIn(0, dimensions.columns - 1)
        val row = (position.y / cellHeight).toInt().coerceIn(0, dimensions.rows - 1)
        current.sendMouseClick(col, row)
    }

    private fun bindSession(next: TerminalSession) {
        if (session === next) {
            activeEmulator.value = next.emulator
            renderSession()
            return
        }
        session?.removeListener(this)
        session = next

        activeEmulator.value = next.emulator
        next.addListener(this)
        lastRenderedState = null
        renderSession()

        next.start()
    }

    private fun renderSession() {
        val current = session ?: return
        supportActionBar?.let { bar ->
            bar.title = current.title
            bar.subtitle = current.endpoint
        }

        val changed = lastRenderedState != current.state
        lastRenderedState = current.state

        when (current.state) {
            TerminalSession.State.IDLE, TerminalSession.State.CONNECTING -> {
                binding.overlay.visibility = View.VISIBLE
                binding.progress.visibility = View.VISIBLE
                binding.retryButton.visibility = View.GONE
                binding.statusText.text = getString(
                    R.string.status_connecting,
                    host?.endpoint.orEmpty()
                )
            }
            TerminalSession.State.OPENING_SHELL -> {
                binding.overlay.visibility = View.VISIBLE
                binding.progress.visibility = View.VISIBLE
                binding.retryButton.visibility = View.GONE
                binding.statusText.text = getString(R.string.status_opening_shell)
            }
            TerminalSession.State.CONNECTED -> {
                binding.overlay.visibility = View.GONE
                binding.progress.visibility = View.GONE
                binding.retryButton.visibility = View.GONE
                if (changed) {
                    // The terminal takes focus and requests the keyboard itself.
                    binding.terminalView.requestFocus()
                }
            }
            TerminalSession.State.FAILED -> {
                binding.overlay.visibility = View.VISIBLE
                binding.progress.visibility = View.GONE
                binding.retryButton.visibility = View.VISIBLE
                binding.statusText.text = getString(
                    R.string.status_failed,
                    getString(R.string.connection_failed),
                    describeError(current.error)
                )
            }
            TerminalSession.State.DISCONNECTED -> {
                binding.overlay.visibility = View.VISIBLE
                binding.progress.visibility = View.GONE
                binding.retryButton.visibility = View.VISIBLE
                binding.statusText.text = getString(R.string.disconnected)
            }
            TerminalSession.State.CLOSED -> {
                if (!isFinishing && !isDestroyed) finish()
            }
        }
    }

    private fun retryConnection() {
        val current = session
        if (current != null && current.isActive) {
            current.reconnect()
            return
        }
        // Detach before closing, otherwise the CLOSED callback would finish
        // this screen before the replacement session is bound.
        current?.removeListener(this)
        current?.close()
        session = null
        bindSession(TerminalSessionManager.openHost(this, host ?: return))
    }

    private fun disconnectSession() {
        session?.disconnect()
    }

    /**
     * Back / up leaves the screen without touching the connection. The running
     * session stays listed under "Active" on the host screen.
     */
    private fun leaveToBackground() {
        if (session?.isActive == true) {
            Toast.makeText(this, R.string.session_backgrounded, Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    // -------------------------------------------------------------- input

    private fun setupKeys() {
        binding.keyEsc.setOnClickListener { pressKey(VTermKey.ESCAPE) }
        binding.keyTab.setOnClickListener { pressKey(VTermKey.TAB) }
        binding.keyCtrl.setOnClickListener { setCtrlSticky(!ctrlSticky) }
        binding.keyAlt.setOnClickListener { setAltSticky(!altSticky) }
        // Keys that make sense to hold down repeat while pressed, like a hardware keyboard.
        setRepeatableKey(binding.keyLeft) { pressKey(VTermKey.LEFT) }
        setRepeatableKey(binding.keyUp) { pressKey(VTermKey.UP) }
        setRepeatableKey(binding.keyDown) { pressKey(VTermKey.DOWN) }
        setRepeatableKey(binding.keyRight) { pressKey(VTermKey.RIGHT) }
        binding.keyCtrlC.setOnClickListener {
            clearStickyModifiers()
            session?.typeCharacter('c'.code, TerminalSession.MODIFIER_CTRL)
        }
        setRepeatableKey(binding.keyPipe) { sendSymbol('|') }
        setRepeatableKey(binding.keyTilde) { sendSymbol('~') }
        setRepeatableKey(binding.keySlash) { sendSymbol('/') }
        setRepeatableKey(binding.keyMinus) { sendSymbol('-') }
        setRepeatableKey(binding.keyHome) { pressKey(VTermKey.HOME) }
        setRepeatableKey(binding.keyEnd) { pressKey(VTermKey.END) }
        binding.keyPaste.setOnClickListener { pasteFromClipboard() }
    }

    /** Sends a terminal key, applying and then clearing the sticky modifiers. */
    private fun pressKey(key: Int) {
        val modifiers = stickyModifiers()
        session?.pressKey(key, modifiers)
        if (modifiers != 0) clearStickyModifiers()
    }

    private fun sendSymbol(symbol: Char) {
        val modifiers = stickyModifiers()
        session?.typeCharacter(symbol.code, modifiers)
        if (modifiers != 0) clearStickyModifiers()
    }

    private fun stickyModifiers(): Int {
        var modifiers = 0
        if (ctrlSticky) modifiers = modifiers or TerminalSession.MODIFIER_CTRL
        if (altSticky) modifiers = modifiers or TerminalSession.MODIFIER_ALT
        return modifiers
    }

    private fun setCtrlSticky(enabled: Boolean) {
        ctrlSticky = enabled
        binding.keyCtrl.isSelected = enabled
    }

    private fun setAltSticky(enabled: Boolean) {
        altSticky = enabled
        binding.keyAlt.isSelected = enabled
    }

    private fun clearStickyModifiers() {
        if (ctrlSticky) setCtrlSticky(false)
        if (altSticky) setAltSticky(false)
    }

    /**
     * Runs [action] on press and keeps repeating it while the key is held.
     * The click listener stays in place for keyboard and accessibility
     * activation.
     */
    // Clicks are reported through the click listener; this handler only adds press feedback and repeat.
    @SuppressLint("ClickableViewAccessibility")
    private fun setRepeatableKey(key: View, action: () -> Unit) {
        key.setOnClickListener { action() }
        val repeat = object : Runnable {
            override fun run() {
                action()
                key.postDelayed(this, KEY_REPEAT_MS)
            }
        }
        key.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.isPressed = true
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    action()
                    view.postDelayed(repeat, ViewConfiguration.getLongPressTimeout().toLong())
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.removeCallbacks(repeat)
                    view.isPressed = false
                    true
                }
                else -> false
            }
        }
    }

    // -------------------------------------------------------------- clipboard & menu

    private fun pasteFromClipboard() {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(this)?.toString()
        if (text.isNullOrEmpty()) return
        session?.paste(text)
    }

    private fun copyAll() {
        val controller = selectionController
        if (controller == null) {
            Toast.makeText(this, R.string.nothing_to_copy, Toast.LENGTH_SHORT).show()
            return
        }
        controller.selectAll()
        // Copies to the clipboard and clears the selection again.
        val text = controller.copySelection()
        val message = if (text.isBlank()) R.string.nothing_to_copy else R.string.copied
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.terminal_menu, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val showSessionActions = session?.isActive == true
        menu.findItem(R.id.action_reconnect)?.isVisible = showSessionActions
        menu.findItem(R.id.action_disconnect)?.isVisible = showSessionActions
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
                session?.emulator?.clearScreen()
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
                retryConnection()
                true
            }
            R.id.action_disconnect -> {
                disconnectSession()
                true
            }
            android.R.id.home -> {
                leaveToBackground()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun changeFontSize(delta: Float) {
        val next = (fontSizeSp.value + delta).coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE)
        if (next == fontSizeSp.value) return
        fontSizeSp.value = next
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putFloat(KEY_FONT_SIZE, next).apply()
    }

    private fun describeError(error: Throwable?): String {
        val message = error?.message.orEmpty()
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
            message.isBlank() -> error?.javaClass?.simpleName ?: getString(R.string.connection_failed)
            else -> message
        }
    }

    // -------------------------------------------------------------- session callbacks

    override fun onSessionUpdated() {
        renderSession()
        invalidateOptionsMenu()
    }

    override fun confirmHostKey(info: HostKeyInfo): Boolean = askHostKey(info)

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

    companion object {
        const val EXTRA_HOST_ID = "extra_host_id"
        private const val PREFS = "terminal_prefs"
        private const val KEY_FONT_SIZE = "font_size"
        private const val DEFAULT_FONT_SIZE = 14f
        private const val MIN_FONT_SIZE = 8f
        private const val MAX_FONT_SIZE = 32f
        private const val KEY_REPEAT_MS = 60L
        private const val TAP_TIMEOUT_MS = 300L
    }
}
