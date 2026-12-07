package com.iamxz.simplessh.local

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LocalShellSessionTest {

    private lateinit var root: File
    private lateinit var home: File
    private lateinit var session: LocalShellSession
    private val output = StringBuffer()
    private val exitLatch = CountDownLatch(1)

    @Before
    fun setUp() {
        root = Files.createTempDirectory("local-shell-test").toFile()
        home = File(root, "home").apply { mkdirs() }
        session = LocalShellSession(
            homeDir = home,
            tempDir = File(root, "tmp").apply { mkdirs() },
            messages = LocalShellMessages(
                banner = "Local shell · test build",
                help = "Built-in commands:\n  help            Show this help",
                commandFailed = { "Unable to run command: $it" },
                notADirectory = { "cd: $it: Not a directory" },
                processNotAcceptingInput = "[Process is not accepting input]",
                stdinClosed = "[Standard input closed]"
            ),
            shellPath = "/bin/sh",
            emit = { bytes -> output.append(String(bytes, Charsets.UTF_8)) },
            onExit = { exitLatch.countDown() }
        )
        session.start()
        awaitPrompt()
    }

    @After
    fun tearDown() {
        session.close()
        root.deleteRecursively()
    }

    @Test
    fun executesCommands() {
        run("echo local-ok")
        assertTrue(lines().contains("local-ok"))
    }

    @Test
    fun helpPrintsEveryLineFromColumnZero() {
        run("help")
        val text = output.toString()
        assertFalse(
            "help output must not contain bare line feeds",
            Regex("(?<!\\r)\\n").containsMatchIn(text)
        )
        assertTrue(lines().contains("Built-in commands:"))
        assertTrue(lines().any { it.startsWith("help ") && it.endsWith("Show this help") })
    }

    @Test
    fun cdChangesDirectoryForFollowingCommands() {
        val sub = File(home, "sub").apply { mkdirs() }
        run("cd sub")
        run("pwd")
        assertTrue(lines().contains(sub.canonicalPath))
    }

    @Test
    fun cdSupportsParentAndHome() {
        File(home, "sub").mkdirs()
        run("cd sub")
        run("cd -")
        run("pwd")
        assertTrue(lines().contains(home.canonicalPath))

        run("cd sub")
        run("cd ~")
        run("pwd")
        assertTrue(lines().contains(home.canonicalPath))
    }

    @Test
    fun exportAppliesToCommands() {
        run("export FOO=bar")
        run("echo \$FOO")
        assertTrue(lines().contains("bar"))
    }

    @Test
    fun backspaceEditsTheLine() {
        session.type("echo hix")
        session.backspace()
        session.type("\n")
        awaitPrompt()
        assertTrue(lines().contains("hi"))
    }

    @Test
    fun historyRecallsPreviousCommand() {
        run("echo hist-ok")
        assertEquals(1, lines().count { it == "hist-ok" })
        session.historyUp()
        session.type("\n")
        awaitPrompt()
        assertEquals(2, lines().count { it == "hist-ok" })
    }

    @Test
    fun tabCompletesFileNames() {
        File(home, "sample.txt").writeText("tab-ok\n")
        session.type("cat samp")
        session.tab()
        session.type("\n")
        awaitPrompt()
        assertTrue(lines().contains("tab-ok"))
    }

    @Test
    fun ctrlCStopsRunningCommand() {
        session.type("sleep 5\n")
        Thread.sleep(200)
        assertTrue(session.isBusy)
        session.interrupt()
        awaitPrompt(6000)
        assertFalse(session.isBusy)
    }

    @Test
    fun rejectsMissingDirectory() {
        run("cd does-not-exist")
        assertTrue(output.contains("Not a directory"))
    }

    @Test
    fun exitNotifiesListener() {
        session.type("exit\n")
        assertTrue(exitLatch.await(3, TimeUnit.SECONDS))
    }

    @Test
    fun outputUsesCrLf() {
        run("echo newline-check")
        assertFalse(Regex("(?<!\\r)\\n").containsMatchIn(output.toString()))
    }

    private fun run(command: String) {
        session.type(command + "\n")
        awaitPrompt()
    }

    private fun awaitPrompt(timeoutMs: Long = 5000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (output.endsWith("$ ")) return
            Thread.sleep(10)
        }
        fail("prompt not reached, output was:\n$output")
    }

    private fun lines(): List<String> =
        output.toString().split("\r\n").map { it.trim() }.filter { it.isNotEmpty() }
}
