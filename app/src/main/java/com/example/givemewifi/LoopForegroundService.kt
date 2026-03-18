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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

class LoopForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loopJob: Job? = null
    private val wifiManager by lazy {
        applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    }
    private val hiddenWifiConnector by lazy {
        HiddenWifiConnector(applicationContext)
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
            FileLogger.log(applicationContext, "LoopService", "start_ignored already_running currentCode=${ServiceStateRepository.state.value.currentCode}")
            updateNotification(ServiceStateRepository.state.value.currentCode)
            return
        }

        val networkName = intent?.getStringExtra(EXTRA_NETWORK_NAME)
        val networkSsid = intent?.getStringExtra(EXTRA_NETWORK_SSID)
        val networkBssid = intent?.getStringExtra(EXTRA_NETWORK_BSSID)
        val networkMode = intent?.getStringExtra(EXTRA_NETWORK_MODE)

        FileLogger.reset(
            applicationContext,
            "ssid=${networkSsid ?: "<null>"} bssid=${networkBssid ?: "<null>"} mode=${networkMode ?: "<null>"} logPath=${FileLogger.logPath(applicationContext)}"
        )
        FileLogger.log(
            applicationContext,
            "LoopService",
            "start intentReceived=true ssid=${networkSsid ?: "<null>"} bssid=${networkBssid ?: "<null>"} mode=${networkMode ?: "<null>"}"
        )
        hiddenWifiConnector.logEnvironment()

        ShizukuManager.hiddenWifiSupportError(applicationContext)?.let { supportError ->
            FileLogger.log(applicationContext, "LoopService", "start_failed hidden_wifi_support_error=$supportError")
            ServiceStateRepository.stop(
                lastCode = null,
                statusMessage = "Service could not start.",
                lastError = supportError
            )
            stopSelf()
            return
        }

        if (networkSsid.isNullOrBlank() || networkMode.isNullOrBlank()) {
            FileLogger.log(applicationContext, "LoopService", "start_failed missing_ssid_or_mode")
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
            buildNotification(currentCode = "00000000"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )

        ServiceStateRepository.start(
            networkName = networkName,
            networkBssid = networkBssid,
            networkMode = networkMode
        )

        normalizeWifiAtRunStart()

        loopJob = serviceScope.launch {
            try {
                for (value in 0..99_999_999) {
                    if (!isActive) break

                    val code = value.toString().padStart(8, '0')
                    FileLogger.log(applicationContext, "LoopService", "trying code=$code ssid=$networkSsid mode=$networkMode")
                    ServiceStateRepository.updateRunning(code)
                    updateNotification(code)
                    when (val attemptResult = runConnectAttempt(networkSsid, networkBssid, networkMode, code)) {
                        ConnectionAttemptResult.Connected -> {
                            FileLogger.log(applicationContext, "LoopService", "connected code=$code ssid=$networkSsid result=success")
                            completeLoop(
                                statusMessage = "Connected successfully to ${networkName ?: networkSsid}",
                                lastCode = code,
                                successfulCode = code
                            )
                            return@launch
                        }

                        ConnectionAttemptResult.AuthenticationFailed -> {
                            FileLogger.log(applicationContext, "LoopService", "auth_failed code=$code ssid=$networkSsid result=continue")
                            ServiceStateRepository.updateRunning(
                                code = code,
                                statusMessage = "Authentication failed for $code, trying next code"
                            )
                            updateNotification(code)
                        }

                        is ConnectionAttemptResult.Fatal -> {
                            FileLogger.log(applicationContext, "LoopService", "fatal_result code=$code ssid=$networkSsid error=${attemptResult.message}")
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
                FileLogger.log(applicationContext, "LoopService", "cancelled currentCode=${ServiceStateRepository.state.value.currentCode}")
                throw cancelled
            } catch (t: Throwable) {
                val errorMessage = t.message?.takeIf { it.isNotBlank() }
                    ?: "Unknown hidden Wi-Fi failure"
                FileLogger.log(applicationContext, "LoopService", "command_failure currentCode=${ServiceStateRepository.state.value.currentCode} error=$errorMessage")
                ServiceStateRepository.stop(
                    lastCode = ServiceStateRepository.state.value.currentCode,
                    statusMessage = "Service stopped after a hidden Wi-Fi failure.",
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
            "Finished iterating through 99999999"
        }

        FileLogger.log(
            applicationContext,
            "LoopService",
            "stop requestedByUser=$userStopped currentCode=${ServiceStateRepository.state.value.currentCode}"
        )

        completeLoop(
            statusMessage = statusMessage,
            lastCode = ServiceStateRepository.state.value.currentCode
        )
    }

    private fun completeLoop(
        statusMessage: String,
        lastCode: String?,
        lastError: String? = null,
        successfulCode: String? = null
    ) {
        loopJob?.cancel()
        loopJob = null
        FileLogger.log(
            applicationContext,
            "LoopService",
            "complete statusMessage=${statusMessage.replace(' ', '_')} lastCode=${lastCode ?: "<null>"} successfulCode=${successfulCode ?: "<none>"} lastError=${lastError ?: "<none>"}"
        )
        ServiceStateRepository.stop(
            lastCode = lastCode,
            statusMessage = statusMessage,
            lastError = lastError,
            successfulCode = successfulCode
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

    private fun runDisconnectCommand(reason: String) {
        FileLogger.log(applicationContext, "LoopService", "disconnect_dispatch")
        val result = hiddenWifiConnector.disconnectBestEffort()
        FileLogger.log(
            applicationContext,
            "LoopService",
            "disconnect_result reason=$reason success=${result.success} stage=${result.stage} details=${sanitize(result.details)} callbackCode=${result.callbackCode ?: -1} callbackDetails=${sanitize(result.callbackDetails)}"
        )
        if (!result.success) {
            FileLogger.log(applicationContext, "LoopService", "disconnect_failed_continue=true reason=$reason")
        }
    }

    private fun normalizeWifiAtRunStart() {
        val connectedSsid = currentConnectedSsid()
        FileLogger.log(
            applicationContext,
            "LoopService",
            "normalize_start connectedSsid=${connectedSsid ?: "<none>"}"
        )
        if (connectedSsid != null) {
            runDisconnectCommand(reason = "run_start")
        } else {
            FileLogger.log(applicationContext, "LoopService", "normalize_skip already_disconnected=true")
        }
    }

    private suspend fun runConnectAttempt(
        ssid: String,
        bssid: String?,
        networkMode: String,
        code: String
    ): ConnectionAttemptResult {
        FileLogger.log(applicationContext, "LoopService", "attempt_start code=$code ssid=$ssid mode=$networkMode")
        return awaitConnectionResult(ssid, code) {
            runHiddenWifiConnect(ssid, bssid, networkMode, code)
        }
    }

    private fun runHiddenWifiConnect(ssid: String, bssid: String?, networkMode: String, code: String) {
        FileLogger.log(applicationContext, "LoopService", "hidden_connect_dispatch code=$code ssid=$ssid mode=$networkMode bssid=${bssid ?: "<null>"}")
        val result = hiddenWifiConnector.connect(
            ssid = ssid,
            bssid = bssid,
            securityMode = networkMode,
            passphrase = code
        )
        FileLogger.log(
            applicationContext,
            "LoopService",
            "hidden_connect_result code=$code success=${result.success} stage=${result.stage} details=${sanitize(result.details)} callbackCode=${result.callbackCode ?: -1} callbackDetails=${sanitize(result.callbackDetails)}"
        )
        if (!result.success) {
            throw IllegalStateException(result.details)
        }
    }

    private suspend fun awaitConnectionResult(
        ssid: String,
        code: String,
        onListening: () -> Unit
    ): ConnectionAttemptResult {
        val normalizedTargetSsid = normalizeSsid(ssid)
        FileLogger.log(applicationContext, "LoopService", "await_connection code=$code targetSsid=${normalizedTargetSsid ?: "<null>"}")

        val result = withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
            suspendCancellableCoroutine<ConnectionAttemptResult> { continuation ->
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(context: Context?, intent: Intent?) {
                        FileLogger.log(
                            applicationContext,
                            "LoopService",
                            "broadcast action=${intent?.action ?: "<null>"} code=$code ssid=$ssid"
                        )
                        when (intent?.action) {
                            WifiManager.SUPPLICANT_STATE_CHANGED_ACTION -> {
                                val supplicantError = intent.getIntExtra(
                                    WifiManager.EXTRA_SUPPLICANT_ERROR,
                                    -1
                                )
                                FileLogger.log(
                                    applicationContext,
                                    "LoopService",
                                    "supplicant_state code=$code error=$supplicantError"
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
                                FileLogger.log(
                                    applicationContext,
                                    "LoopService",
                                    "network_state code=$code connected=${networkInfo?.isConnected} connectedSsid=${connectedSsid ?: "<null>"}"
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
                                FileLogger.log(
                                    applicationContext,
                                    "LoopService",
                                    "wifi_state code=$code wifiState=$wifiState"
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
                FileLogger.log(applicationContext, "LoopService", "listener_registered code=$code")

                try {
                    onListening()
                } catch (t: Throwable) {
                    FileLogger.log(applicationContext, "LoopService", "listener_command_error code=$code error=${t.message ?: t.javaClass.simpleName}")
                    finishReceiver(
                        continuation,
                        receiver,
                        ConnectionAttemptResult.Fatal(t.message ?: t.javaClass.simpleName)
                    )
                }

                continuation.invokeOnCancellation {
                    FileLogger.log(applicationContext, "LoopService", "await_cancelled code=$code")
                    unregisterLoopReceiver(receiver, code, "cancellation")
                }
            }
        }

        val finalResult = result ?: ConnectionAttemptResult.Fatal(
            "Timed out waiting for Wi-Fi to connect using passphrase $code"
        )
        FileLogger.log(applicationContext, "LoopService", "await_result code=$code result=${finalResult.logValue()}")
        return finalResult
    }

    private fun finishReceiver(
        continuation: CancellableContinuation<ConnectionAttemptResult>,
        receiver: BroadcastReceiver,
        result: ConnectionAttemptResult
    ) {
        unregisterLoopReceiver(receiver, null, "finish")
        if (continuation.isActive) {
            continuation.resume(result)
        }
    }

    private fun unregisterLoopReceiver(
        receiver: BroadcastReceiver,
        code: String?,
        reason: String
    ) {
        runCatching {
            applicationContext.unregisterReceiver(receiver)
        }.onSuccess {
            FileLogger.log(
                applicationContext,
                "LoopService",
                "listener_unregistered reason=$reason code=${code ?: "<unknown>"}"
            )
        }.onFailure {
            FileLogger.log(
                applicationContext,
                "LoopService",
                "listener_unregister_failed reason=$reason code=${code ?: "<unknown>"} error=${it.message ?: it.javaClass.simpleName}"
            )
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
        FileLogger.log(applicationContext, "LoopService", "onDestroy")
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun sanitize(value: String?): String {
        return value?.replace('\n', '|')?.ifBlank { "<blank>" } ?: "<null>"
    }

    private fun ConnectionAttemptResult.logValue(): String {
        return when (this) {
            ConnectionAttemptResult.Connected -> "connected"
            ConnectionAttemptResult.AuthenticationFailed -> "authentication_failed"
            is ConnectionAttemptResult.Fatal -> "fatal:${message.replace(' ', '_')}"
        }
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
