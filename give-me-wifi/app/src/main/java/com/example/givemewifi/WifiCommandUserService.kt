package com.example.givemewifi

import android.content.Context
import android.os.Bundle
import androidx.annotation.Keep
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import kotlin.concurrent.thread

class WifiCommandUserService() : IWifiCommandService.Stub() {

    @Keep
    constructor(context: Context) : this()

    override fun destroy() {
        System.exit(0)
    }

    override fun executeConnectNetwork(ssid: String, mode: String, passphrase: String): Bundle {
        return try {
            val process = ProcessBuilder(
                "/system/bin/cmd",
                "wifi",
                "connect-network",
                ssid,
                mode,
                passphrase
            ).start()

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
