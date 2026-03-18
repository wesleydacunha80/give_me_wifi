package com.example.givemewifi

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class LoopServiceState(
    val isRunning: Boolean = false,
    val currentCode: String? = null,
    val successfulCode: String? = null,
    val networkName: String? = null,
    val networkBssid: String? = null,
    val networkMode: String? = null,
    val statusMessage: String = "Service is idle",
    val lastError: String? = null
)

object ServiceStateRepository {

    private val mutableState = MutableStateFlow(LoopServiceState())
    val state: StateFlow<LoopServiceState> = mutableState.asStateFlow()

    fun start(networkName: String?, networkBssid: String?, networkMode: String?) {
        mutableState.value = LoopServiceState(
            isRunning = true,
            currentCode = "00000000",
            successfulCode = null,
            networkName = networkName,
            networkBssid = networkBssid,
            networkMode = networkMode,
            statusMessage = "Service is running",
            lastError = null
        )
    }

    fun updateRunning(code: String, statusMessage: String = "Service is running") {
        mutableState.value = mutableState.value.copy(
            isRunning = true,
            currentCode = code,
            successfulCode = null,
            statusMessage = statusMessage,
            lastError = null
        )
    }

    fun stop(
        lastCode: String?,
        statusMessage: String,
        lastError: String? = null,
        successfulCode: String? = null
    ) {
        mutableState.value = mutableState.value.copy(
            isRunning = false,
            currentCode = lastCode,
            successfulCode = successfulCode,
            statusMessage = statusMessage,
            lastError = lastError
        )
    }
}
