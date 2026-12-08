package com.iamxz.simplessh.session

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.iamxz.simplessh.data.Host
import com.iamxz.simplessh.ssh.HostKeyInfo
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Process-wide registry of live terminal sessions.
 *
 * Sessions are keyed by host id so re-entering the same host resumes the
 * running shell instead of opening a second connection. The registry
 * intentionally lives in memory only: closing the app ends sessions.
 */
object TerminalSessionManager {

    fun interface HostKeyPrompter {
        fun confirmHostKey(info: HostKeyInfo): Boolean
    }

    fun interface Listener {
        fun onSessionsChanged()
    }

    private val lock = Any()
    private val sessions = LinkedHashMap<String, TerminalSession>()
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Kept so the keep-alive service can be stopped when the last session ends. */
    @Volatile
    private var appContext: Context? = null

    /** Set by the visible terminal screen; host-key prompts cannot be shown without it. */
    @Volatile
    var hostKeyPrompter: HostKeyPrompter? = null

    // Last grid the terminal widget settled on. Kept in memory only, so a new
    // session opens its PTY at the size the user last saw instead of having to
    // reflow from the default 80x24.
    @Volatile
    private var lastColumnsInternal = 80

    @Volatile
    private var lastRowsInternal = 24

    fun rememberGrid(cols: Int, rows: Int) {
        if (cols <= 0 || rows <= 0) return
        lastColumnsInternal = cols
        lastRowsInternal = rows
    }

    fun lastColumns(): Int = lastColumnsInternal

    fun lastRows(): Int = lastRowsInternal

    /** Active sessions in the order they were started. */
    fun activeSessions(): List<TerminalSession> = synchronized(lock) {
        sessions.values.filter { it.isActive }
    }

    fun find(id: String?): TerminalSession? {
        if (id == null) return null
        return synchronized(lock) { sessions[id]?.takeIf { it.isActive } }
    }

    fun hasActiveSession(id: String): Boolean =
        synchronized(lock) { sessions[id]?.isActive == true }

    fun openHost(context: Context, host: Host): TerminalSession {
        appContext = context.applicationContext
        val session = synchronized(lock) {
            sessions[host.id]?.takeIf { it.isActive }?.let { return@synchronized it }
            sessions.remove(host.id)?.close()
            TerminalSession(
                appContext = context.applicationContext,
                id = host.id,
                host = host,
                onInactive = ::onInactive
            ).also { sessions[host.id] = it }
        }
        notifyChanged()
        // Always started from a visible screen: Android forbids starting a
        // foreground service from the background.
        SshForegroundService.start(context.applicationContext)
        return session
    }

    fun addListener(listener: Listener) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    /** Disposes every session, e.g. from tests. */
    fun closeAll() {
        val snapshot = synchronized(lock) {
            sessions.values.toList().also { sessions.clear() }
        }
        snapshot.forEach { it.close() }
        notifyChanged()
        stopKeepAliveServiceIfIdle()
    }

    private fun onInactive(session: TerminalSession) {
        synchronized(lock) {
            if (sessions[session.id] === session) sessions.remove(session.id)
        }
        notifyChanged()
        // Nobody is showing this session any more: release its threads.
        if (!session.hasListeners) session.close()
        stopKeepAliveServiceIfIdle()
    }

    /** The keep-alive service only makes sense while a session is registered. */
    private fun stopKeepAliveServiceIfIdle() {
        val context = appContext ?: return
        if (synchronized(lock) { sessions.isEmpty() }) {
            SshForegroundService.stop(context)
        }
    }

    private fun notifyChanged() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            listeners.forEach { it.onSessionsChanged() }
        } else {
            mainHandler.post { listeners.forEach { it.onSessionsChanged() } }
        }
    }
}
