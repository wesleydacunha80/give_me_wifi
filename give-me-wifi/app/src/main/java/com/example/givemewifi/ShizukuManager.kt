package com.example.givemewifi

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class ShizukuState(
    val isInstalled: Boolean = false,
    val isRunning: Boolean = false,
    val permissionGranted: Boolean = false,
    val permissionDenied: Boolean = false,
    val backendUid: Int? = null,
    val backendLabel: String? = null,
    val statusMessage: String = "Shizuku is unavailable"
) {
    val isReady: Boolean
        get() = isRunning && permissionGranted
}

data class PrivilegedCommandResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val errorMessage: String?
) {
    val isSuccess: Boolean
        get() = exitCode == 0 && errorMessage.isNullOrBlank()

    val bestMessage: String?
        get() = errorMessage?.takeIf { it.isNotBlank() }
            ?: stderr.takeIf { it.isNotBlank() }
            ?: stdout.takeIf { it.isNotBlank() }
}

object ShizukuManager {

    private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    private const val REQUEST_PERMISSION_CODE = 9001

    private val mutableState = MutableStateFlow(ShizukuState())
    val state: StateFlow<ShizukuState> = mutableState.asStateFlow()

    private var appContext: Context? = null
    private var initialized = false
    private var wifiCommandService: IWifiCommandService? = null
    private var serviceConnection: ServiceConnection? = null

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        appContext?.let { FileLogger.log(it, "Shizuku", "binder_received") }
        refreshState()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        appContext?.let { FileLogger.log(it, "Shizuku", "binder_dead") }
        wifiCommandService = null
        serviceConnection = null
        refreshState()
    }

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, _ ->
        if (requestCode == REQUEST_PERMISSION_CODE) {
            appContext?.let { FileLogger.log(it, "Shizuku", "permission_result received") }
            refreshState()
        }
    }

    fun initialize(context: Context) {
        appContext = context.applicationContext
        if (initialized) {
            FileLogger.log(appContext!!, "Shizuku", "initialize reused")
            refreshState()
            return
        }

        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionListener)
        initialized = true
        FileLogger.log(appContext!!, "Shizuku", "initialize fresh")
        refreshState()
    }

    fun refreshState() {
        val context = appContext ?: return
        val installed = isShizukuInstalled(context)
        val running = installed && runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val permissionGranted = running && runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        val permissionDenied = running && !permissionGranted && runCatching {
            Shizuku.shouldShowRequestPermissionRationale()
        }.getOrDefault(false)
        val backendUid = if (running) {
            runCatching { Shizuku.getUid() }.getOrNull()
        } else {
            null
        }
        val backendLabel = if (running) {
            when (backendUid) {
                0 -> "root"
                2000 -> "adb shell"
                else -> null
            }
        } else {
            null
        }

        mutableState.value = ShizukuState(
            isInstalled = installed,
            isRunning = running,
            permissionGranted = permissionGranted,
            permissionDenied = permissionDenied,
            backendUid = backendUid,
            backendLabel = backendLabel,
            statusMessage = when {
                !installed -> "Shizuku is not installed"
                !running -> "Shizuku is installed but not running"
                permissionGranted -> "Shizuku is ready"
                permissionDenied -> "Shizuku permission was denied"
                else -> "Shizuku permission is required"
            }
        )
        appContext?.let {
            FileLogger.log(
                it,
                "Shizuku",
                "state installed=$installed running=$running permissionGranted=$permissionGranted permissionDenied=$permissionDenied backendUid=${backendUid ?: -1} backend=${backendLabel ?: "<null>"}"
            )
        }
    }

    fun requestPermission() {
        if (!state.value.isRunning || state.value.permissionGranted) {
            appContext?.let { FileLogger.log(it, "Shizuku", "request_permission skipped") }
            return
        }
        appContext?.let { FileLogger.log(it, "Shizuku", "request_permission start") }
        Shizuku.requestPermission(REQUEST_PERMISSION_CODE)
    }

    suspend fun executeConnectNetwork(
        context: Context,
        ssid: String,
        networkMode: String,
        passphrase: String
    ): PrivilegedCommandResult {
        initialize(context)
        val currentState = state.value
        FileLogger.log(
            context,
            "Shizuku",
            "execute_connect ssid=$ssid mode=$networkMode passphrase=$passphrase ready=${currentState.isReady}"
        )
        if (!currentState.isInstalled) {
            return PrivilegedCommandResult(
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorMessage = "Shizuku is not installed"
            )
        }
        if (!currentState.isRunning) {
            return PrivilegedCommandResult(
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorMessage = "Shizuku is not running"
            )
        }
        if (!currentState.permissionGranted) {
            return PrivilegedCommandResult(
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorMessage = if (currentState.permissionDenied) {
                    "Shizuku permission was denied"
                } else {
                    "Shizuku permission has not been granted"
                }
            )
        }

        return try {
            val service = bindUserService(context.applicationContext)
            val bundle = service.executeConnectNetwork(ssid, networkMode, passphrase)
            FileLogger.log(
                context,
                "Shizuku",
                "execute_result exitCode=${bundle.getInt(KEY_EXIT_CODE, -1)} error=${bundle.getString(KEY_ERROR) ?: "<null>"}"
            )
            PrivilegedCommandResult(
                exitCode = bundle.getInt(KEY_EXIT_CODE, -1),
                stdout = bundle.getString(KEY_STDOUT).orEmpty(),
                stderr = bundle.getString(KEY_STDERR).orEmpty(),
                errorMessage = bundle.getString(KEY_ERROR)
            )
        } catch (t: Throwable) {
            FileLogger.log(context, "Shizuku", "execute_exception error=${t.message ?: t.javaClass.simpleName}")
            PrivilegedCommandResult(
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorMessage = t.message ?: t.javaClass.simpleName
            )
        }
    }

    suspend fun executeDisconnect(context: Context): PrivilegedCommandResult {
        initialize(context)
        val currentState = state.value
        FileLogger.log(context, "Shizuku", "execute_disconnect ready=${currentState.isReady}")
        if (!currentState.isInstalled) {
            return PrivilegedCommandResult(-1, "", "", "Shizuku is not installed")
        }
        if (!currentState.isRunning) {
            return PrivilegedCommandResult(-1, "", "", "Shizuku is not running")
        }
        if (!currentState.permissionGranted) {
            return PrivilegedCommandResult(
                -1,
                "",
                "",
                if (currentState.permissionDenied) {
                    "Shizuku permission was denied"
                } else {
                    "Shizuku permission has not been granted"
                }
            )
        }

        return try {
            val service = bindUserService(context.applicationContext)
            val bundle = service.executeDisconnect()
            FileLogger.log(
                context,
                "Shizuku",
                "execute_disconnect_result exitCode=${bundle.getInt(KEY_EXIT_CODE, -1)} error=${bundle.getString(KEY_ERROR) ?: "<null>"}"
            )
            PrivilegedCommandResult(
                exitCode = bundle.getInt(KEY_EXIT_CODE, -1),
                stdout = bundle.getString(KEY_STDOUT).orEmpty(),
                stderr = bundle.getString(KEY_STDERR).orEmpty(),
                errorMessage = bundle.getString(KEY_ERROR)
            )
        } catch (t: Throwable) {
            FileLogger.log(context, "Shizuku", "execute_disconnect_exception error=${t.message ?: t.javaClass.simpleName}")
            PrivilegedCommandResult(-1, "", "", t.message ?: t.javaClass.simpleName)
        }
    }

    fun unbindUserService() {
        val connection = serviceConnection ?: return
        appContext?.let { FileLogger.log(it, "Shizuku", "unbind_user_service") }
        runCatching {
            Shizuku.unbindUserService(createUserServiceArgs(), connection, true)
        }
        wifiCommandService = null
        serviceConnection = null
    }

    private suspend fun bindUserService(context: Context): IWifiCommandService {
        wifiCommandService?.let { return it }

        return withContext(Dispatchers.Main.immediate) {
            wifiCommandService?.let { return@withContext it }

            suspendCancellableCoroutine<IWifiCommandService> { continuation ->
                val connection = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName, service: IBinder) {
                        appContext?.let { FileLogger.log(it, "Shizuku", "user_service_connected component=${name.className}") }
                        val binder = IWifiCommandService.Stub.asInterface(service)
                        wifiCommandService = binder
                        serviceConnection = this
                        if (continuation.isActive) {
                            continuation.resume(binder)
                        }
                    }

                    override fun onServiceDisconnected(name: ComponentName) {
                        appContext?.let { FileLogger.log(it, "Shizuku", "user_service_disconnected component=${name.className}") }
                        wifiCommandService = null
                        serviceConnection = null
                    }
                }

                serviceConnection = connection
                try {
                    appContext?.let { FileLogger.log(it, "Shizuku", "bind_user_service start") }
                    Shizuku.bindUserService(createUserServiceArgs(context), connection)
                } catch (t: Throwable) {
                    appContext?.let { FileLogger.log(it, "Shizuku", "bind_user_service error=${t.message ?: t.javaClass.simpleName}") }
                    if (continuation.isActive) {
                        continuation.resumeWithException(t)
                    }
                }
            }
        }
    }

    private fun createUserServiceArgs(context: Context? = appContext): Shizuku.UserServiceArgs {
        val packageName = context?.packageName ?: "com.example.givemewifi"
        val isDebuggable = context?.applicationInfo?.let {
            (it.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        } ?: false
        return Shizuku.UserServiceArgs(
            ComponentName(packageName, WifiCommandUserService::class.java.name)
        )
            .daemon(false)
            .tag("wifi_command_service")
            .processNameSuffix("wifi_command")
            .debuggable(isDebuggable)
            .version(1)
    }

    private fun isShizukuInstalled(context: Context): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    SHIZUKU_PACKAGE,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            }
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    const val KEY_EXIT_CODE = "exit_code"
    const val KEY_STDOUT = "stdout"
    const val KEY_STDERR = "stderr"
    const val KEY_ERROR = "error"
}
