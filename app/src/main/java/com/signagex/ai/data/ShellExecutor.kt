package com.signagex.ai.data

import java.io.DataOutputStream

object ShellExecutor {
    fun execute(command: String) {
        val process = Runtime.getRuntime().exec("su")
        DataOutputStream(process.outputStream).use { outputStream ->
            outputStream.writeBytes("$command\n")
            outputStream.writeBytes("exit\n")
            outputStream.flush()
        }
        process.waitFor()
    }
}