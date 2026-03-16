package com.example.givemewifi

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.pm.ServiceInfo
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.NetworkInfo
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

class LoopForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loopJob: Job? = null
    private val wifiManager by lazy {
        applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopLoop(userStopped = true)
            ACTION_START, null -> startLoop(intent)
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startLoop(intent: Intent?) {
        ShizukuManager.initialize(applicationContext)

        if (loopJob?.isActive == true) {
            updateNotification(ServiceStateRepository.state.value.currentCode)
            return
        }

        val networkName = intent?.getStringExtra(EXTRA_NETWORK_NAME)
        val networkSsid = intent?.getStringExtra(EXTRA_NETWORK_SSID)
        val networkBssid = intent?.getStringExtra(EXTRA_NETWORK_BSSID)
        val networkMode = intent?.getStringExtra(EXTRA_NETWORK_MODE)

        if (networkSsid.isNullOrBlank() || networkMode.isNullOrBlank()) {
            ServiceStateRepository.stop(
                lastCode = null,
                statusMessage = "Service could not start.",
                lastError = "Missing SSID or security mode for the selected network."
            )
            stopSelf()
            return
        }

        createNotificationChannel()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(currentCode = "0000"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )

        ServiceStateRepository.start(
            networkName = networkName,
            networkBssid = networkBssid,
            networkMode = networkMode
        )

        loopJob = serviceScope.launch {
            try {
                for (value in 0..9999) {
                    if (!isActive) break

                    val code = value.toString().padStart(4, '0')
                    ServiceStateRepository.updateRunning(code)
                    updateNotification(code)
                    runShellCommand(networkSsid, networkMode, code)
                    when (val attemptResult = awaitConnectionResult(networkSsid, code)) {
                        ConnectionAttemptResult.Connected -> {
                            completeLoop(
                                statusMessage = "Connected successfully to ${networkName ?: networkSsid}",
                                lastCode = code
                            )
                            return@launch
                        }

                        ConnectionAttemptResult.AuthenticationFailed -> {
                            ServiceStateRepository.updateRunning(
                                code = code,
                                statusMessage = "Authentication failed for $code, trying next code"
                            )
                            updateNotification(code)
                        }

                        is ConnectionAttemptResult.Fatal -> {
                            completeLoop(
                                statusMessage = "Service stopped after a connection error.",
                                lastCode = code,
                                lastError = attemptResult.message
                            )
                            return@launch
                        }
                    }
                    delay(1_000)
                }

                if (isActive) {
                    stopLoop(userStopped = false)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                val errorMessage = t.message?.takeIf { it.isNotBlank() }
                    ?: "Unknown shell command failure"
                ServiceStateRepository.stop(
                    lastCode = ServiceStateRepository.state.value.currentCode,
                    statusMessage = "Service stopped after a command failure.",
                    lastError = errorMessage
                )
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun stopLoop(userStopped: Boolean) {
        val statusMessage = if (userStopped) {
            "Service stopped"
        } else {
            "Finished iterating through 9999"
        }

        completeLoop(
            statusMessage = statusMessage,
            lastCode = ServiceStateRepository.state.value.currentCode
        )
    }

    private fun completeLoop(statusMessage: String, lastCode: String?, lastError: String? = null) {
        loopJob?.cancel()
        loopJob = null
        ServiceStateRepository.stop(
            lastCode = lastCode,
            statusMessage = statusMessage,
            lastError = lastError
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

    private fun runShellCommand(ssid: String, networkMode: String, code: String) {
        val result = runBlocking {
            ShizukuManager.executeConnectNetwork(
                context = applicationContext,
                ssid = ssid,
                networkMode = networkMode,
                passphrase = code
            )
        }

        if (!result.isSuccess) {
            throw IllegalStateException(
                result.bestMessage ?: "Shizuku command failed without details"
            )
        }
    }

    private suspend fun awaitConnectionResult(ssid: String, code: String): ConnectionAttemptResult {
        val normalizedTargetSsid = normalizeSsid(ssid)

        currentConnectedSsid()?.let { current ->
            if (current == normalizedTargetSsid) {
                return ConnectionAttemptResult.Connected
            }
        }

        val result = withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
            suspendCancellableCoroutine<ConnectionAttemptResult> { continuation ->
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(context: Context?, intent: Intent?) {
                        when (intent?.action) {
                            WifiManager.SUPPLICANT_STATE_CHANGED_ACTION -> {
                                val supplicantError = intent.getIntExtra(
                                    WifiManager.EXTRA_SUPPLICANT_ERROR,
                                    -1
                                )
                                if (supplicantError == WifiManager.ERROR_AUTHENTICATING) {
                                    finishReceiver(continuation, this, ConnectionAttemptResult.AuthenticationFailed)
                                }
                            }

                            WifiManager.NETWORK_STATE_CHANGED_ACTION -> {
                                val networkInfo = intent.parcelableExtraCompat<NetworkInfo>(
                                    WifiManager.EXTRA_NETWORK_INFO
                                )
                                val wifiInfo = intent.parcelableExtraCompat<WifiInfo>(WifiManager.EXTRA_WIFI_INFO)
                                val connectedSsid = normalizeSsid(
                                    wifiInfo?.ssid ?: currentConnectedSsidRaw()
                                )

                                if (networkInfo?.isConnected == true && connectedSsid == normalizedTargetSsid) {
                                    finishReceiver(continuation, this, ConnectionAttemptResult.Connected)
                                }
                            }

                            WifiManager.WIFI_STATE_CHANGED_ACTION -> {
                                val wifiState = intent.getIntExtra(
                                    WifiManager.EXTRA_WIFI_STATE,
                                    WifiManager.WIFI_STATE_UNKNOWN
                                )
                                if (wifiState == WifiManager.WIFI_STATE_DISABLED) {
                                    finishReceiver(
                                        continuation,
                                        this,
                                        ConnectionAttemptResult.Fatal("Wi-Fi was turned off while trying passphrase $code")
                                    )
                                }
                            }
                        }
                    }
                }

                val filter = IntentFilter().apply {
                    addAction(WifiManager.SUPPLICANT_STATE_CHANGED_ACTION)
                    addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
                    addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
                }

                ContextCompat.registerReceiver(
                    applicationContext,
                    receiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )

                continuation.invokeOnCancellation {
                    runCatching { unregisterReceiver(receiver) }
                }
            }
        }

        return result ?: ConnectionAttemptResult.Fatal(
            "Timed out waiting for Wi-Fi to connect using passphrase $code"
        )
    }

    private fun finishReceiver(
        continuation: CancellableContinuation<ConnectionAttemptResult>,
        receiver: BroadcastReceiver,
        result: ConnectionAttemptResult
    ) {
        runCatching { unregisterReceiver(receiver) }
        if (continuation.isActive) {
            continuation.resume(result)
        }
    }

    @Suppress("DEPRECATION")
    private fun currentConnectedSsid(): String? {
        return normalizeSsid(currentConnectedSsidRaw())
    }

    @Suppress("DEPRECATION")
    private fun currentConnectedSsidRaw(): String? {
        return wifiManager.connectionInfo?.ssid
    }

    private fun normalizeSsid(ssid: String?): String? {
        val value = ssid?.trim()?.removePrefix("\"")?.removeSuffix("\"")
        return value?.takeIf { it.isNotBlank() && it != WifiManager.UNKNOWN_SSID }
    }

    @Suppress("DEPRECATION")
    private inline fun <reified T> Intent.parcelableExtraCompat(name: String): T? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(name, T::class.java)
        } else {
            getParcelableExtra(name) as? T
        }
    }

    private sealed interface ConnectionAttemptResult {
        data object Connected : ConnectionAttemptResult
        data object AuthenticationFailed : ConnectionAttemptResult
        data class Fatal(val message: String) : ConnectionAttemptResult
    }

    override fun onDestroy() {
        ShizukuManager.unbindUserService()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.example.givemewifi.action.START_LOOP"
        const val ACTION_STOP = "com.example.givemewifi.action.STOP_LOOP"
        const val EXTRA_NETWORK_NAME = "extra_network_name"
        const val EXTRA_NETWORK_SSID = "extra_network_ssid"
        const val EXTRA_NETWORK_BSSID = "extra_network_bssid"
        const val EXTRA_NETWORK_MODE = "extra_network_mode"

        private const val CHANNEL_ID = "loop_service_channel"
        private const val NOTIFICATION_ID = 1001
        private const val REQUEST_CONTENT = 1002
        private const val REQUEST_STOP = 1003
        private const val CONNECT_TIMEOUT_MS = 15_000L
    }
}
