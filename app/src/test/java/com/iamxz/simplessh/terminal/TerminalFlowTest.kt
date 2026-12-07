package com.iamxz.simplessh.terminal

import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.EditText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.iamxz.simplessh.R
import com.iamxz.simplessh.data.Host
import com.iamxz.simplessh.data.HostAuth
import com.iamxz.simplessh.data.HostStore
import com.iamxz.simplessh.ssh.SshConfig
import com.iamxz.simplessh.ssh.SshConnection
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.password.PasswordAuthenticator
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.server.shell.ProcessShellFactory
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/**
 * Drives the real TerminalActivity (views, input handling and SSH wiring)
 * against a local SSH server.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TerminalFlowTest {

    private lateinit var server: SshServer
    private lateinit var knownHosts: File

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        knownHosts = File(context.filesDir, "known_hosts")
        knownHosts.delete()
        HostStore(context).load().forEach { HostStore(context).delete(it.id) }

        server = SshServer.setUpDefaultServer()
        server.host = "127.0.0.1"
        server.port = 0
        val provider = SimpleGeneratorHostKeyProvider(Files.createTempFile("hostkey", ".ser").toFile().toPath())
        provider.algorithm = "RSA"
        provider.keySize = 2048
        server.keyPairProvider = provider
        server.passwordAuthenticator = PasswordAuthenticator { username, password, _ ->
            username == "testuser" && password == "secret-password"
        }
        server.shellFactory = ProcessShellFactory("/bin/cat", "/bin/cat")
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(true)
    }

    @Test
    fun connectsRendersOutputAndSendsTypedText() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val config = SshConfig(
            host = "127.0.0.1",
            port = server.port,
            username = "testuser",
            auth = HostAuth.PASSWORD,
            password = "secret-password"
        )

        // Trust the host once so the activity does not need to show a dialog.
        SshConnection(config, knownHosts) { true }.apply {
            connect(8000)
            close()
        }
        assertTrue(knownHosts.exists())

        val host = Host(
            id = "test-host",
            label = "Test",
            host = "127.0.0.1",
            port = server.port,
            username = "testuser",
            auth = HostAuth.PASSWORD,
            password = "secret-password"
        )
        HostStore(context).save(host)

        val intent = Intent(context, TerminalActivity::class.java)
            .putExtra(TerminalActivity.EXTRA_HOST_ID, host.id)
        val controller = Robolectric.buildActivity(TerminalActivity::class.java, intent).setup()
        try {
            val activity = controller.get()
            val overlay = activity.findViewById<View>(R.id.overlay)
            val connected = waitFor(15000) { overlay.visibility == View.GONE }
            assertTrue(
                "terminal did not connect: " +
                    activity.findViewById<android.widget.TextView>(R.id.statusText).text,
                connected
            )

            val input = activity.findViewById<EditText>(R.id.hiddenInput)
            input.setText("hello-ui\n")

            val terminal = activity.findViewById<TerminalView>(R.id.terminalView)
            val rendered = waitFor(10000) {
                terminal.emulator?.snapshotText()?.contains("hello-ui") == true
            }
            assertTrue(
                "remote output not rendered, screen was:\n" +
                    terminal.emulator?.snapshotText(),
                rendered
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun waitFor(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return true
            Thread.sleep(25)
        }
        shadowOf(Looper.getMainLooper()).idle()
        return condition()
    }
}
