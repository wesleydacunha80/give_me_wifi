package com.example.givemewifi

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku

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

object ShizukuManager {

    private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    private const val REQUEST_PERMISSION_CODE = 9001
    private const val SHELL_UID = 2000

    private val mutableState = MutableStateFlow(ShizukuState())
    val state: StateFlow<ShizukuState> = mutableState.asStateFlow()

    private var appContext: Context? = null
    private var initialized = false

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        appContext?.let { FileLogger.log(it, "Shizuku", "binder_received") }
        refreshState()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        appContext?.let { FileLogger.log(it, "Shizuku", "binder_dead") }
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
        val backendUid = if (running) runCatching { Shizuku.getUid() }.getOrNull() else null
        val backendLabel = when (backendUid) {
            0 -> "root"
            SHELL_UID -> "adb shell"
            null -> null
            else -> "uid=$backendUid"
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
                !permissionGranted && permissionDenied -> "Shizuku permission was denied"
                !permissionGranted -> "Shizuku permission is required"
                backendUid != SHELL_UID -> "Shizuku must run in adb shell mode"
                else -> "Shizuku is ready"
            }
        )

        FileLogger.log(
            context,
            "Shizuku",
            "state installed=$installed running=$running permissionGranted=$permissionGranted permissionDenied=$permissionDenied backendUid=${backendUid ?: -1} backend=${backendLabel ?: "<null>"}"
        )
    }

    fun requestPermission() {
        if (!state.value.isRunning || state.value.permissionGranted) {
            appContext?.let { FileLogger.log(it, "Shizuku", "request_permission skipped") }
            return
        }
        appContext?.let { FileLogger.log(it, "Shizuku", "request_permission start") }
        Shizuku.requestPermission(REQUEST_PERMISSION_CODE)
    }

    fun hiddenWifiSupportError(context: Context): String? {
        initialize(context)
        val currentState = state.value
        val error = when {
            !currentState.isInstalled -> "Shizuku is not installed"
            !currentState.isRunning -> "Shizuku is not running"
            !currentState.permissionGranted && currentState.permissionDenied -> "Shizuku permission was denied"
            !currentState.permissionGranted -> "Shizuku permission has not been granted"
            currentState.backendUid != SHELL_UID -> "Hidden Wi-Fi APIs currently require Shizuku adb shell mode"
            else -> null
        }
        FileLogger.log(context, "Shizuku", "hidden_wifi_support_error=${error ?: "<none>"}")
        return error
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
}
