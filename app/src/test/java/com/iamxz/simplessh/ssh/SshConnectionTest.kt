package com.iamxz.simplessh.ssh

import com.iamxz.simplessh.data.HostAuth
import com.iamxz.simplessh.util.Base64Codec
import org.apache.sshd.common.channel.RequestHandler
import org.apache.sshd.common.session.ConnectionService
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.password.PasswordAuthenticator
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.server.shell.ProcessShellFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class SshConnectionTest {

    private lateinit var server: SshServer
    private lateinit var tempDir: File
    private lateinit var knownHosts: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("sshterm-test").toFile()
        knownHosts = File(tempDir, "known_hosts")

        server = SshServer.setUpDefaultServer()
        server.host = "127.0.0.1"
        server.port = 0
        val hostKeyProvider = SimpleGeneratorHostKeyProvider(File(tempDir, "hostkey.ser").toPath())
        hostKeyProvider.algorithm = "RSA"
        hostKeyProvider.keySize = 2048
        server.keyPairProvider = hostKeyProvider
        server.passwordAuthenticator = PasswordAuthenticator { username, password, _ ->
            username == USER && password == PASSWORD
        }
        server.shellFactory = ProcessShellFactory(echoCommand(), echoCommand())
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(true)
        tempDir.deleteRecursively()
    }

    /** `cat` echoes stdin on POSIX; cmd.exe does the same on the Windows dev box. */
    private fun echoCommand(): String =
        if (System.getProperty("os.name").orEmpty().lowercase().contains("win")) "cmd.exe" else "/bin/cat"

    @Test
    fun connectsWithPasswordAndRunsInteractiveShell() {
        val prompts = AtomicInteger(0)
        val connection = newConnection(prompts) { true }
        try {
            connection.connect(8000)
            connection.openShell(cols = 100, rows = 30)
            connection.write("hello-ssh\n")

            val output = readFor(connection, "hello-ssh")
            assertTrue("expected remote echo, got: $output", output.contains("hello-ssh"))
            assertEquals(1, prompts.get())
        } finally {
            connection.close()
        }

        assertTrue(knownHosts.exists())
        assertTrue(knownHosts.readText().contains("[127.0.0.1]:${server.port}"))
    }

    @Test
    fun acceptedHostKeyIsNotPromptedAgain() {
        val first = newConnection(AtomicInteger(0)) { true }
        first.connect(8000)
        first.close()

        val secondPrompts = AtomicInteger(0)
        val second = newConnection(secondPrompts) { true }
        try {
            second.connect(8000)
            assertEquals(0, secondPrompts.get())
        } finally {
            second.close()
        }
    }

    @Test
    fun rejectsUnknownHostKeyWhenUserDeclines() {
        val connection = newConnection(AtomicInteger(0)) { false }
        val error = assertThrows(Exception::class.java) { connection.connect(8000) }
        assertTrue(
            "unexpected message: ${error.message}",
            error.message.orEmpty().contains("reject", ignoreCase = true) ||
                error.message.orEmpty().contains("UnknownHostKey", ignoreCase = true)
        )
        assertTrue(!knownHosts.exists() || knownHosts.readText().isBlank())
    }

    @Test
    fun detectsChangedHostKey() {
        val first = newConnection(AtomicInteger(0)) { true }
        first.connect(8000)
        first.close()

        // Replace the stored key with a corrupted key of the same type.
        val line = knownHosts.readLines().first { it.isNotBlank() }
        val parts = line.split(Regex("\\s+"))
        val key = Base64Codec.decode(parts[2])!!
        key[key.size - 1] = (key[key.size - 1].toInt() xor 0xFF).toByte()
        knownHosts.writeText("${parts[0]} ${parts[1]} ${Base64Codec.encode(key)}\n")

        val changedSeen = AtomicBoolean(false)
        val connection = newConnection(AtomicInteger(0)) { info ->
            changedSeen.set(info.changed)
            false
        }
        val error = assertThrows(Exception::class.java) { connection.connect(8000) }
        assertTrue(changedSeen.get())
        assertTrue(
            "unexpected message: ${error.message}",
            error.message.orEmpty().contains("changed", ignoreCase = true)
        )
    }

    @Test
    fun failsWithWrongPassword() {
        val connection = SshConnection(
            SshConfig(
                host = "127.0.0.1",
                port = server.port,
                username = USER,
                auth = HostAuth.PASSWORD,
                password = "wrong-password"
            ),
            knownHosts
        ) { true }
        val error = assertThrows(Exception::class.java) { connection.connect(8000) }
        assertTrue(
            "unexpected message: ${error.message}",
            error.message.orEmpty().contains("Auth", ignoreCase = true)
        )
    }

    @Test
    fun sendsKeepAliveWhileTheShellSitsIdle() {
        val keepAlives = AtomicInteger(0)
        server.globalRequestHandlers = listOf(
            RequestHandler<ConnectionService> { _, requestType, _, _ ->
                if (requestType == "keepalive@jcraft.com") keepAlives.incrementAndGet()
                RequestHandler.Result.ReplyFailure
            }
        )

        val connection = newConnection(AtomicInteger(0)) { true }
        try {
            connection.connect(timeoutMs = 8000, keepAliveIntervalMs = 500)
            connection.openShell(cols = 80, rows = 24)

            val deadline = System.currentTimeMillis() + 5000
            while (System.currentTimeMillis() < deadline && keepAlives.get() == 0) {
                Thread.sleep(50)
            }
            assertTrue(
                "the server received no keepalive while the shell sat idle",
                keepAlives.get() > 0
            )
        } finally {
            connection.close()
        }
    }

    @Test
    fun reportsFingerprintInOpenSshFormat() {
        val key = Base64Codec.decode(
            "AAAAB3NzaC1yc2EAAAADAQABAAABgQC7test"
        )
        // Only verifies the prefix/format; the payload does not need to be a real key.
        if (key != null) {
            val fingerprint = FileHostKeyRepository.fingerprint(key)
            assertTrue(fingerprint.startsWith("SHA256:"))
            assertTrue(!fingerprint.contains("="))
        }
    }

    private fun newConnection(
        prompts: AtomicInteger,
        verifier: (HostKeyInfo) -> Boolean
    ): SshConnection = SshConnection(
        SshConfig(
            host = "127.0.0.1",
            port = server.port,
            username = USER,
            auth = HostAuth.PASSWORD,
            password = PASSWORD
        ),
        knownHosts
    ) { info ->
        prompts.incrementAndGet()
        verifier(info)
    }

    private fun readFor(connection: SshConnection, needle: String, timeoutMs: Long = 8000): String {
        val output = StringBuffer()
        val reader = Thread {
            val buffer = ByteArray(4096)
            try {
                while (!Thread.currentThread().isInterrupted) {
                    val count = connection.read(buffer)
                    if (count < 0) break
                    if (count > 0) output.append(String(buffer, 0, count, Charsets.UTF_8))
                }
            } catch (ignored: Exception) {
            }
        }
        reader.isDaemon = true
        reader.start()

        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (output.contains(needle)) break
            Thread.sleep(25)
        }
        connection.close()
        reader.join(1000)
        return output.toString()
    }

    private companion object {
        const val USER = "testuser"
        const val PASSWORD = "secret-password"
    }
}
