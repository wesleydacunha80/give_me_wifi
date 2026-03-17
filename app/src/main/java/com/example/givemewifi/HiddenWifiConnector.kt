package com.example.givemewifi

import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.annotation.VisibleForTesting

data class HiddenWifiActionResult(
    val success: Boolean,
    val stage: String,
    val details: String,
    val callbackCode: Int? = null,
    val callbackDetails: String? = null
)

class HiddenWifiConnector(
    private val context: Context,
    private val reflector: HiddenWifiReflector = HiddenWifiReflector(context)
) {

    fun logEnvironment() {
        FileLogger.log(
            context,
            "HiddenWifi",
            "environment manufacturer=${Build.MANUFACTURER} model=${Build.MODEL} sdk=${Build.VERSION.SDK_INT} fingerprint=${Build.FINGERPRINT} shizukuUid=${ShizukuManager.state.value.backendUid}"
        )
        reflector.logDiagnostics()
    }

    fun connect(
        ssid: String,
        bssid: String?,
        securityMode: String,
        passphrase: String
    ): HiddenWifiActionResult {
        return runCatching {
            val wifiConfiguration = reflector.buildWifiConfiguration(
                ssid = ssid,
                bssid = bssid,
                securityMode = securityMode,
                passphrase = passphrase
            )
            reflector.connect(
                wifiConfiguration = wifiConfiguration,
                packageName = SHELL_PACKAGE_NAME,
                extras = Bundle.EMPTY
            )
        }.getOrElse { throwable ->
            HiddenWifiActionResult(
                success = false,
                stage = "connect_exception",
                details = throwable.message ?: throwable.javaClass.simpleName
            )
        }
    }

    fun disconnectBestEffort(): HiddenWifiActionResult {
        return runCatching {
            reflector.disconnect(SHELL_PACKAGE_NAME)
        }.getOrElse { throwable ->
            HiddenWifiActionResult(
                success = false,
                stage = "disconnect_exception",
                details = throwable.message ?: throwable.javaClass.simpleName
            )
        }
    }

    companion object {
        @VisibleForTesting
        const val SHELL_PACKAGE_NAME = "com.android.shell"
    }
}
