package com.example.givemewifi

import android.annotation.SuppressLint
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel

enum class WifiSecurityMode(val shellValue: String, val label: String) {
    Wpa2("wpa2", "WPA2"),
    Wpa3("wpa3", "WPA3")
}

data class WifiNetwork(
    val rawSsid: String,
    val displayName: String,
    val bssid: String,
    val capabilities: String,
    val level: Int,
    val frequency: Int,
    val securityMode: WifiSecurityMode?
) {
    val signalDescription: String
        get() = when {
            level >= -55 -> "Excellent (${level} dBm)"
            level >= -67 -> "Good (${level} dBm)"
            level >= -75 -> "Fair (${level} dBm)"
            else -> "Weak (${level} dBm)"
        }

    val securityModeLabel: String
        get() = securityMode?.label ?: "Unsupported"

    val supportsServiceLoop: Boolean
        get() = rawSsid.isNotBlank() && securityMode != null
}

data class WifiScanUiState(
    val hasLocationPermission: Boolean = false,
    val isLocationEnabled: Boolean = false,
    val isScanning: Boolean = false,
    val networks: List<WifiNetwork> = emptyList(),
    val statusMessage: String? = null
)

class WifiScanViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val locationManager = appContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    var uiState by mutableStateOf(WifiScanUiState())
        private set

    private val scanResultsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != WifiManager.SCAN_RESULTS_AVAILABLE_ACTION) {
                return
            }

            val updated = intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false)
            publishResults(
                statusMessage = if (updated) {
                    "Updated just now"
                } else {
                    "Showing latest available results"
                }
            )
        }
    }

    init {
        ContextCompat.registerReceiver(
            appContext,
            scanResultsReceiver,
            IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    fun setLocationPermission(granted: Boolean) {
        uiState = uiState.copy(
            hasLocationPermission = granted,
            statusMessage = if (granted) uiState.statusMessage else "Location permission is required to read nearby Wi-Fi networks."
        )
    }

    fun refreshDeviceState(hasFineLocationPermission: Boolean) {
        uiState = uiState.copy(
            hasLocationPermission = hasFineLocationPermission,
            isLocationEnabled = isLocationEnabled(),
            statusMessage = uiState.statusMessage
        )
    }

    fun scanNearby() {
        refreshDeviceState(uiState.hasLocationPermission)

        when {
            !uiState.hasLocationPermission -> {
                uiState = uiState.copy(
                    isScanning = false,
                    statusMessage = "Location permission is required to read nearby Wi-Fi networks."
                )
            }

            !uiState.isLocationEnabled -> {
                uiState = uiState.copy(
                    isScanning = false,
                    statusMessage = "Turn on device location to access Wi-Fi scan results."
                )
            }

            else -> {
                uiState = uiState.copy(
                    isScanning = true,
                    statusMessage = "Requesting a nearby network scan..."
                )

                val scanAccepted = requestScan()
                if (!scanAccepted) {
                    publishResults(
                        statusMessage = "Scan request was throttled. Showing latest available results."
                    )
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun requestScan(): Boolean {
        return wifiManager.startScan()
    }

    private fun publishResults(statusMessage: String?) {
        val networks = wifiManager.scanResults
            .map { it.toWifiNetwork() }
            .sortedByDescending { it.level }

        uiState = uiState.copy(
            isScanning = false,
            networks = networks,
            statusMessage = statusMessage
        )
    }

    @SuppressLint("MissingPermission")
    private fun ScanResult.toWifiNetwork(): WifiNetwork {
        val rawSsid = SSID?.trim().orEmpty()
        return WifiNetwork(
            rawSsid = rawSsid,
            displayName = rawSsid.ifBlank { "(hidden network)" },
            bssid = BSSID ?: "Unknown BSSID",
            capabilities = capabilities.ifBlank { "Open" },
            level = level,
            frequency = frequency,
            securityMode = capabilities.toSecurityMode()
        )
    }

    private fun String.toSecurityMode(): WifiSecurityMode? {
        val normalized = uppercase()
        return when {
            "SAE" in normalized -> WifiSecurityMode.Wpa3
            "PSK" in normalized -> WifiSecurityMode.Wpa2
            else -> null
        }
    }

    private fun isLocationEnabled(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            locationManager.isLocationEnabled
        } else {
            locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }
    }

    override fun onCleared() {
        appContext.unregisterReceiver(scanResultsReceiver)
        super.onCleared()
    }
}
