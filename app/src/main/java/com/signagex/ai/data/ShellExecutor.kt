package com.signagex.ai.data

import java.io.DataOutputStream

/**
 * Runs shell commands as root.
 *
 * The command is written to su's stdin rather than passed as `su -c <cmd>`: AOSP's userdebug
 * `su` (RK3588 and similar boxes) takes `su [uid] [cmd]` and rejects `-c` with
 * "invalid uid/gid '-c'", while every su accepts commands on stdin.
 */
object ShellExecutor {
    fun execute(command: String) {
        run(command)
    }

    /** True when su exists and [command] exited 0. Never throws. */
    fun run(command: String): Boolean = try {
        val process = Runtime.getRuntime().exec("su")
        DataOutputStream(process.outputStream).use { outputStream ->
            outputStream.writeBytes("$command\n")
            outputStream.writeBytes("exit\n")
            outputStream.flush()
        }
        process.waitFor() == 0
    } catch (_: Exception) {
        false
    }
}
