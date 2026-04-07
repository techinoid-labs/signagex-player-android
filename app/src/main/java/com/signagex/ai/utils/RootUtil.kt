package com.signagex.ai.utils

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataOutputStream
import java.io.IOException

object RootUtil {
    suspend fun requestRoot(): Boolean = withContext(Dispatchers.IO) {
        var process: Process? = null
        var outputStream: DataOutputStream? = null
        try {
            process = Runtime.getRuntime().exec("su")
            outputStream = DataOutputStream(process.outputStream).apply {
                writeBytes("echo hello\n")
                writeBytes("exit\n")
                flush()
            }
            process.waitFor()
            process.exitValue() == 0
        } catch (_: IOException) {
            false
        } catch (_: InterruptedException) {
            false
        } finally {
            try {
                outputStream?.close()
            } catch (_: Exception) {
            }
            try {
                process?.inputStream?.close()
            } catch (_: Exception) {
            }
            try {
                process?.errorStream?.close()
            } catch (_: Exception) {
            }
            try {
                process?.outputStream?.close()
            } catch (_: Exception) {
            }
        }
    }

}
