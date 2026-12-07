package com.iamxz.simplessh.terminal

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.widget.EditText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.iamxz.simplessh.R
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Exercises the built-in local shell through the real terminal activity. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class LocalTerminalFlowTest {

    @Test
    fun runsCommandsInTheLocalShell() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = Intent(context, TerminalActivity::class.java)
            .putExtra(TerminalActivity.EXTRA_LOCAL, true)
        val controller = Robolectric.buildActivity(TerminalActivity::class.java, intent).setup()
        try {
            val activity = controller.get()
            val terminal = activity.findViewById<TerminalView>(R.id.terminalView)
            assertTrue(
                "local prompt not shown",
                waitFor(10000) { terminal.emulator?.snapshotText()?.contains("$") == true }
            )

            activity.findViewById<EditText>(R.id.hiddenInput).setText("echo local-ui-ok\n")
            val rendered = waitFor(10000) {
                terminal.emulator?.snapshotText()?.lineSequence()?.any { it.trim() == "local-ui-ok" } == true
            }
            assertTrue("local output missing:\n" + terminal.emulator?.snapshotText(), rendered)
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
