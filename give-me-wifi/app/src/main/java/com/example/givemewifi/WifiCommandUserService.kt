package com.example.givemewifi

import android.content.Context
import android.os.Bundle
import androidx.annotation.Keep
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import kotlin.concurrent.thread

class WifiCommandUserService() : IWifiCommandService.Stub() {

    private var serviceContext: Context? = null

    @Keep
    constructor(context: Context) : this() {
        serviceContext = context
    }

    override fun destroy() {
        serviceContext?.let { FileLogger.log(it, "WifiUserService", "destroy") }
        System.exit(0)
    }

    override fun executeDisconnect(): Bundle {
        serviceContext?.let {
            FileLogger.log(it, "WifiUserService", "execute_disconnect")
        }
        return executeCommand(
            command = listOf("/system/bin/cmd", "wifi", "disconnect"),
            logPrefix = "disconnect"
        )
    }

    override fun executeConnectNetwork(ssid: String, mode: String, passphrase: String): Bundle {
        serviceContext?.let {
            FileLogger.log(
                it,
                "WifiUserService",
                "execute_connect ssid=$ssid mode=$mode passphrase=$passphrase"
            )
        }
        return executeCommand(
            command = listOf("/system/bin/cmd", "wifi", "connect-network", ssid, mode, passphrase),
            logPrefix = "connect"
        )
    }

    private fun executeCommand(command: List<String>, logPrefix: String): Bundle {
        return try {
            val process = ProcessBuilder(command).start()

            val stdoutCollector = StreamCollector(process.inputStream)
            val stderrCollector = StreamCollector(process.errorStream)
            stdoutCollector.start()
            stderrCollector.start()

            val exitCode = process.waitFor()
            stdoutCollector.join()
            stderrCollector.join()

            Bundle().apply {
                putInt(ShizukuManager.KEY_EXIT_CODE, exitCode)
                putString(ShizukuManager.KEY_STDOUT, stdoutCollector.output)
                putString(ShizukuManager.KEY_STDERR, stderrCollector.output)
                serviceContext?.let {
                    FileLogger.log(
                        it,
                        "WifiUserService",
                        "${logPrefix}_result exitCode=$exitCode stdout=${stdoutCollector.output.replace('\n', '|')} stderr=${stderrCollector.output.replace('\n', '|')}"
                    )
                }
                if (exitCode != 0) {
                    putString(
                        ShizukuManager.KEY_ERROR,
                        stderrCollector.output.ifBlank {
                            stdoutCollector.output.ifBlank { "Command failed with exit code $exitCode" }
                        }
                    )
                }
            }
        } catch (t: Throwable) {
            serviceContext?.let {
                FileLogger.log(
                    it,
                    "WifiUserService",
                    "${logPrefix}_exception error=${t.message ?: t.javaClass.simpleName}"
                )
            }
            Bundle().apply {
                putInt(ShizukuManager.KEY_EXIT_CODE, -1)
                putString(ShizukuManager.KEY_STDOUT, "")
                putString(ShizukuManager.KEY_STDERR, "")
                putString(ShizukuManager.KEY_ERROR, t.message ?: t.javaClass.simpleName)
            }
        }
    }

    private class StreamCollector(inputStream: InputStream) {
        private val reader = BufferedReader(InputStreamReader(inputStream))
        @Volatile
        var output: String = ""
            private set

        private val worker = thread(start = false) {
            output = reader.use { it.readText().trim() }
        }

        fun start() {
            worker.start()
        }

        fun join() {
            worker.join()
        }
    }
}
