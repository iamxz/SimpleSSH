package com.iamxz.simplessh.session

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.iamxz.simplessh.MainActivity
import com.iamxz.simplessh.R

/**
 * Holds the process in the foreground while terminal sessions are registered.
 *
 * Android freezes a backgrounded process and suspends its network access, so
 * without this the SSH keep-alive never gets to run and the connection dies
 * shortly after the screen turns off.
 */
class SshForegroundService : Service(), TerminalSessionManager.Listener {

    private var wakeLock: PowerManager.WakeLock? = null

    // The lock is meant to last exactly as long as the sessions do, and
    // onDestroy releases it.
    @SuppressLint("WakelockTimeout")
    override fun onCreate() {
        super.onCreate()
        createChannel()
        val notification = buildNotification()
        // The specialUse type only exists from API 34; older releases read it
        // from the manifest through the two-argument call.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        // The CPU still sleeps under a foreground service, which would stall the
        // keep-alive just as badly as a frozen process.
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
            .apply {
                setReferenceCounted(false)
                acquire()
            }

        TerminalSessionManager.addListener(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DISCONNECT_ALL) {
            TerminalSessionManager.closeAll()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onSessionsChanged() {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification())
    }

    override fun onDestroy() {
        TerminalSessionManager.removeListener(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        wakeLock?.release()
        wakeLock = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(): Notification {
        val active = TerminalSessionManager.activeSessions().size
        val openApp = PendingIntent.getActivity(
            this,
            REQUEST_OPEN_APP,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val disconnectAll = PendingIntent.getService(
            this,
            REQUEST_DISCONNECT_ALL,
            Intent(this, SshForegroundService::class.java).setAction(ACTION_DISCONNECT_ALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_terminal)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(
                resources.getQuantityString(R.plurals.notification_active_sessions, active, active)
            )
            .setContentIntent(openApp)
            .addAction(
                R.drawable.ic_terminal,
                getString(R.string.notification_disconnect_all),
                disconnectAll
            )
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    companion object {
        const val ACTION_DISCONNECT_ALL = "com.iamxz.simplessh.action.DISCONNECT_ALL"

        private const val CHANNEL_ID = "active_sessions"
        private const val NOTIFICATION_ID = 1
        private const val REQUEST_OPEN_APP = 0
        private const val REQUEST_DISCONNECT_ALL = 1
        private const val WAKE_LOCK_TAG = "SimpleSSH:SessionKeepAlive"

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, SshForegroundService::class.java)
            )
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, SshForegroundService::class.java))
        }
    }
}
