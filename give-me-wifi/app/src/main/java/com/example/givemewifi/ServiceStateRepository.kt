package com.example.givemewifi

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class LoopServiceState(
    val isRunning: Boolean = false,
    val currentCode: String? = null,
    val networkName: String? = null,
    val networkBssid: String? = null,
    val statusMessage: String = "Service is idle"
)

object ServiceStateRepository {

    private val mutableState = MutableStateFlow(LoopServiceState())
    val state: StateFlow<LoopServiceState> = mutableState.asStateFlow()

    fun start(networkName: String?, networkBssid: String?) {
        mutableState.value = LoopServiceState(
            isRunning = true,
            currentCode = "0000",
            networkName = networkName,
            networkBssid = networkBssid,
            statusMessage = "Service is running"
        )
    }

    fun updateRunning(code: String) {
        mutableState.value = mutableState.value.copy(
            isRunning = true,
            currentCode = code,
            statusMessage = "Service is running"
        )
    }

    fun stop(lastCode: String?, statusMessage: String) {
        mutableState.value = mutableState.value.copy(
            isRunning = false,
            currentCode = lastCode,
            statusMessage = statusMessage
        )
    }
}
