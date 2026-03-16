package com.example.givemewifi

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.pm.ServiceInfo
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class LoopForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loopJob: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopLoop(userStopped = true)
            ACTION_START, null -> startLoop(intent)
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startLoop(intent: Intent?) {
        if (loopJob?.isActive == true) {
            updateNotification(ServiceStateRepository.state.value.currentCode)
            return
        }

        val networkName = intent?.getStringExtra(EXTRA_NETWORK_NAME)
        val networkBssid = intent?.getStringExtra(EXTRA_NETWORK_BSSID)

        createNotificationChannel()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(currentCode = "0000"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )

        ServiceStateRepository.start(networkName = networkName, networkBssid = networkBssid)

        loopJob = serviceScope.launch {
            try {
                for (value in 0..9999) {
                    if (!isActive) break

                    val code = value.toString().padStart(4, '0')
                    ServiceStateRepository.updateRunning(code)
                    updateNotification(code)
                    runShellCommand(code)
                    delay(1_000)
                }

                if (isActive) {
                    stopLoop(userStopped = false)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                ServiceStateRepository.stop(
                    lastCode = ServiceStateRepository.state.value.currentCode,
                    statusMessage = "Service stopped after a command failure."
                )
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun stopLoop(userStopped: Boolean) {
        loopJob?.cancel()
        loopJob = null

        val currentCode = ServiceStateRepository.state.value.currentCode
        val statusMessage = if (userStopped) {
            "Service stopped"
        } else {
            "Finished iterating through 9999"
        }

        ServiceStateRepository.stop(
            lastCode = currentCode,
            statusMessage = statusMessage
        )
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun updateNotification(currentCode: String?) {
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(NOTIFICATION_ID, buildNotification(currentCode))
    }

    private fun buildNotification(currentCode: String?): android.app.Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            REQUEST_CONTENT,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(MainActivity.EXTRA_OPEN_SERVICE_STATUS, true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            REQUEST_STOP,
            Intent(this, LoopForegroundService::class.java).apply {
                action = ACTION_STOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val code = currentCode ?: "----"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Give Me Wifi")
            .setContentText("Running: $code")
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    "Background loop is active. Current code: $code"
                )
            )
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return
        }

        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Loop Service",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shows the state of the running background loop"
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun runShellCommand(code: String) {
        val command = "echo '$code'"
        val process = ProcessBuilder("sh", "-c", command)
            .redirectErrorStream(true)
            .start()

        process.inputStream.bufferedReader().use { reader ->
            while (reader.readLine() != null) {
                // Intentionally ignore shell output for now.
            }
        }

        process.waitFor()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.example.givemewifi.action.START_LOOP"
        const val ACTION_STOP = "com.example.givemewifi.action.STOP_LOOP"
        const val EXTRA_NETWORK_NAME = "extra_network_name"
        const val EXTRA_NETWORK_BSSID = "extra_network_bssid"

        private const val CHANNEL_ID = "loop_service_channel"
        private const val NOTIFICATION_ID = 1001
        private const val REQUEST_CONTENT = 1002
        private const val REQUEST_STOP = 1003
    }
}
