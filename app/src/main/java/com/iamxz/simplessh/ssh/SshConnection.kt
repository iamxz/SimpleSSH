package com.iamxz.simplessh.ssh

import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import com.iamxz.simplessh.data.HostAuth
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * Owns one SSH session plus an interactive shell channel.
 *
 * This class is intentionally free of Android dependencies so the connection
 * path can be exercised by JVM integration tests.
 */
class SshConnection(
    private val config: SshConfig,
    knownHostsFile: File,
    hostKeyVerifier: (HostKeyInfo) -> Boolean
) {

    private val jsch = JSch().apply {
        hostKeyRepository = FileHostKeyRepository(knownHostsFile, config.port, hostKeyVerifier)
    }

    @Volatile
    private var session: Session? = null

    @Volatile
    private var channel: ChannelShell? = null

    @Volatile
    private var inputStream: InputStream? = null

    @Volatile
    private var outputStream: OutputStream? = null

    @Volatile
    var isConnected: Boolean = false
        private set

    @Volatile
    var isShellOpen: Boolean = false
        private set

    private val writeLock = Any()

    fun connect(timeoutMs: Int = 20000, keepAliveIntervalMs: Int = KEEP_ALIVE_INTERVAL_MS) {
        if (config.auth == HostAuth.KEY) {
            require(config.privateKey.contains("PRIVATE KEY")) {
                "Unsupported private key format; use an OpenSSH or PEM key"
            }
            val passphrase = config.passphrase.takeIf { it.isNotEmpty() }?.toByteArray()
            jsch.addIdentity(
                "key-${config.username}-${config.host}",
                config.privateKey.toByteArray(Charsets.UTF_8),
                null,
                passphrase
            )
        }

        val newSession = jsch.getSession(config.username, config.host, config.port)
        if (config.auth == HostAuth.PASSWORD) {
            newSession.setPassword(config.password)
        }
        newSession.setUserInfo(PasswordUserInfo(config.password, config.passphrase))
        newSession.setConfig("StrictHostKeyChecking", "yes")
        newSession.setConfig(
            "PreferredAuthentications",
            if (config.auth == HostAuth.KEY) "publickey" else "keyboard-interactive,password"
        )
        newSession.setConfig(
            "PubkeyAcceptedAlgorithms",
            "ssh-ed25519,ecdsa-sha2-nistp256,ecdsa-sha2-nistp384,ecdsa-sha2-nistp521," +
                "rsa-sha2-512,rsa-sha2-256,ssh-rsa"
        )
        // JSch only reads ServerAliveInterval / ConnectTimeout from its config
        // while constructing the Session, so these have to go through the setters.
        newSession.setServerAliveInterval(keepAliveIntervalMs)
        newSession.setServerAliveCountMax(KEEP_ALIVE_COUNT_MAX)
        newSession.connect(timeoutMs)
        session = newSession
        isConnected = true
    }

    fun openShell(cols: Int, rows: Int, timeoutMs: Int = 15000) {
        val currentSession = session ?: throw JSchException("SSH session is not established")
        val shell = currentSession.openChannel("shell") as ChannelShell
        shell.setPtyType("xterm-256color", cols, rows, 0, 0)
        inputStream = shell.inputStream
        outputStream = shell.outputStream
        shell.connect(timeoutMs)
        channel = shell
        isShellOpen = true
    }

    /** Blocking read; returns -1 when the remote side closed the channel. */
    fun read(buffer: ByteArray): Int {
        val input = inputStream ?: return -1
        return try {
            input.read(buffer)
        } catch (e: Exception) {
            -1
        }
    }

    fun write(data: ByteArray) {
        val output = outputStream ?: throw IllegalStateException("Terminal is not ready")
        synchronized(writeLock) {
            output.write(data)
            output.flush()
        }
    }

    fun write(text: String) = write(text.toByteArray(Charsets.UTF_8))

    fun resize(cols: Int, rows: Int) {
        val shell = channel ?: return
        if (!shell.isConnected) return
        try {
            shell.setPtySize(cols, rows, 0, 0)
        } catch (e: Exception) {
            // Resizing is cosmetic; a closed channel simply stops accepting it.
        }
    }

    fun close() {
        isShellOpen = false
        isConnected = false
        try {
            channel?.disconnect()
        } catch (ignored: Exception) {
        }
        try {
            session?.disconnect()
        } catch (ignored: Exception) {
        }
        channel = null
        session = null
        inputStream = null
        outputStream = null
    }

    private class PasswordUserInfo(
        private val password: String,
        private val passphrase: String
    ) : UserInfo {
        override fun getPassphrase(): String = passphrase
        override fun getPassword(): String = password
        override fun promptPassword(message: String?): Boolean = true
        override fun promptPassphrase(message: String?): Boolean = passphrase.isNotEmpty()
        override fun promptYesNo(message: String?): Boolean = false
        override fun showMessage(message: String?) = Unit
    }

    companion object {
        /** Idle connections are probed this often; three missed replies end them. */
        private const val KEEP_ALIVE_INTERVAL_MS = 20_000
        private const val KEEP_ALIVE_COUNT_MAX = 3
    }
}
