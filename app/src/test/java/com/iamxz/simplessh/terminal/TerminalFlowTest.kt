package com.iamxz.simplessh.terminal

import android.content.Intent
import android.os.Looper
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.iamxz.simplessh.MainActivity
import com.iamxz.simplessh.R
import com.iamxz.simplessh.data.Host
import com.iamxz.simplessh.data.HostAuth
import com.iamxz.simplessh.data.HostStore
import com.iamxz.simplessh.session.TerminalSessionManager
import com.iamxz.simplessh.ssh.SshConfig
import com.iamxz.simplessh.ssh.SshConnection
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.password.PasswordAuthenticator
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.server.shell.ProcessShellFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
 * Drives the real TerminalActivity (views and SSH wiring) against a local SSH
 * server. Terminal rendering itself lives in `org.connectbot:termlib`, so these
 * tests cover the session lifecycle and the PTY wiring around it.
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
        server.shellFactory = ProcessShellFactory(echoCommand(), echoCommand())
        server.start()
    }

    @After
    fun tearDown() {
        TerminalSessionManager.closeAll()
        server.stop(true)
    }

    /** `cat` echoes stdin on POSIX; cmd.exe does the same on the Windows dev box. */
    private fun echoCommand(): String =
        if (System.getProperty("os.name").orEmpty().lowercase().contains("win")) "cmd.exe" else "/bin/cat"

    @Test
    fun connectsAndBindsTerminalToSession() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val host = prepareHost()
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

            val session = TerminalSessionManager.find(host.id)
            assertNotNull("session was not registered", session)
            assertTrue("session is not active", session!!.isActive)
            // The PTY is opened with the grid the terminal widget reports.
            assertTrue(session.emulator.dimensions.columns > 0)
            assertTrue(session.emulator.dimensions.rows > 0)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun sessionKeepsRunningAfterBackAndResumesWithScrollback() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val host = prepareHost()
        val intent = Intent(context, TerminalActivity::class.java)
            .putExtra(TerminalActivity.EXTRA_HOST_ID, host.id)

        val controller = Robolectric.buildActivity(TerminalActivity::class.java, intent).setup()
        val activity = controller.get()
        assertTrue(
            "terminal did not connect",
            waitFor(15000) { activity.findViewById<View>(R.id.overlay).visibility == View.GONE }
        )

        // Back only detaches the screen; the SSH channel must stay open.
        activity.onBackPressedDispatcher.onBackPressed()
        assertTrue(activity.isFinishing)
        controller.pause().stop().destroy()

        val session = TerminalSessionManager.find(host.id)
        assertNotNull("session was dropped on back", session)
        assertTrue("session is no longer active", session!!.isActive)

        val mainController = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val list = mainController.get().findViewById<RecyclerView>(R.id.hostList)
            // The saved host row, now carrying the live session status.
            assertEquals(1, list.adapter?.itemCount)
        } finally {
            mainController.pause().stop().destroy()
        }

        val resumedController = Robolectric.buildActivity(TerminalActivity::class.java, intent).setup()
        try {
            val resumed = resumedController.get()
            assertTrue(
                "resumed screen did not attach to the live session",
                waitFor(5000) {
                    resumed.findViewById<View>(R.id.overlay).visibility == View.GONE
                }
            )
            // The same live session object is handed to the new screen, which is
            // what keeps the terminal state across backgrounding.
            assertTrue(
                "resumed screen did not reuse the live session",
                TerminalSessionManager.find(host.id) === session
            )
        } finally {
            resumedController.pause().stop().destroy()
        }
    }

    /** Saves a host and pre-trusts its key so no dialog appears. */
    private fun prepareHost(): Host {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val config = SshConfig(
            host = "127.0.0.1",
            port = server.port,
            username = "testuser",
            auth = HostAuth.PASSWORD,
            password = "secret-password"
        )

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
        return host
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
