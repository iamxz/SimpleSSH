package com.iamxz.simplessh.session

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.iamxz.simplessh.data.Host
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SshForegroundServiceTest {

    private val app: Application = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() {
        TerminalSessionManager.closeAll()
        shadowOf(app).clearStartedServices()
        ShadowPowerManager.clearWakeLocks()
    }

    @Test
    fun openingAHostStartsTheKeepAliveService() {
        shadowOf(app).clearStartedServices()

        TerminalSessionManager.openHost(app, host("first"))

        val started = shadowOf(app).nextStartedService
        assertNotNull("no keep-alive service was started for the new session", started)
        assertEquals(SshForegroundService::class.java.name, started!!.component?.className)
    }

    @Test
    fun closingEverySessionStopsTheKeepAliveService() {
        TerminalSessionManager.openHost(app, host("first"))
        TerminalSessionManager.openHost(app, host("second"))

        TerminalSessionManager.closeAll()

        val stopped = shadowOf(app).nextStoppedService
        assertNotNull("the keep-alive service outlived its sessions", stopped)
        assertEquals(SshForegroundService::class.java.name, stopped!!.component?.className)
    }

    @Test
    fun keepsTheProcessAliveWithAforegroundNotificationAndAWakeLock() {
        val controller = Robolectric.buildService(SshForegroundService::class.java).create()
        try {
            val shadow = shadowOf(controller.get())
            assertNotNull("the service never went foreground", shadow.lastForegroundNotification)
            val wakeLock = ShadowPowerManager.getLatestWakeLock()
            assertNotNull("no wake lock was taken", wakeLock)
            assertTrue("the wake lock is not held", wakeLock.isHeld)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun releasesTheWakeLockWhenTheServiceGoesAway() {
        val controller = Robolectric.buildService(SshForegroundService::class.java).create()
        val wakeLock = ShadowPowerManager.getLatestWakeLock()
        controller.destroy()

        assertFalse("the wake lock was still held after destroy", wakeLock.isHeld)
    }

    @Test
    fun removesItsNotificationWhenTheServiceGoesAway() {
        val controller = Robolectric.buildService(SshForegroundService::class.java).create()
        controller.destroy()

        assertTrue(
            "the foreground notification outlived the service",
            shadowOf(controller.get()).isForegroundStopped
        )
    }

    @Test
    fun notificationActionClosesEverySession() {
        TerminalSessionManager.openHost(app, host("first"))
        val intent = Intent(app, SshForegroundService::class.java)
            .setAction(SshForegroundService.ACTION_DISCONNECT_ALL)
        val controller = Robolectric.buildService(SshForegroundService::class.java, intent).create()

        controller.startCommand(0, 1)

        assertTrue("sessions survived the notification action", TerminalSessionManager.activeSessions().isEmpty())
    }

    private fun host(id: String) = Host(id = id, label = id, host = "127.0.0.1", username = "testuser")
}
