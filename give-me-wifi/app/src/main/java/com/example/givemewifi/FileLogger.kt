package com.example.givemewifi

import android.content.Context
import java.io.File
import java.time.Instant

object FileLogger {

    private const val LOG_DIR = "logs"
    private const val LOG_FILE = "give-me-wifi.log"
    private val lock = Any()

    fun reset(context: Context, sessionHeader: String) {
        synchronized(lock) {
            val file = logFile(context)
            file.parentFile?.mkdirs()
            file.writeText("")
            appendLine(file, "[Logger] new_session $sessionHeader")
        }
    }

    fun log(context: Context, tag: String, message: String) {
        synchronized(lock) {
            val file = logFile(context)
            file.parentFile?.mkdirs()
            appendLine(file, "[$tag] $message")
        }
    }

    fun logPath(context: Context): String {
        return logFile(context).absolutePath
    }

    private fun logFile(context: Context): File {
        return File(context.getExternalFilesDir(null), "$LOG_DIR/$LOG_FILE")
    }

    private fun appendLine(file: File, message: String) {
        val line = "${Instant.now()} $message\n"
        file.appendText(line)
    }
}
