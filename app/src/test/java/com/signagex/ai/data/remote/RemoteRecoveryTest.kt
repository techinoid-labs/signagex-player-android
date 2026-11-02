package com.signagex.ai.data.remote
import org.junit.Assert.*
import org.junit.Test
class RemoteRecoveryTest {
    @Test fun recoveryNeverClearsPlayerData() {
        for (action in listOf("resume_player", "restart_player", "reboot_device")) {
            val command = RemoteRecovery.command(action)
            assertFalse(command.contains("pm clear")); assertFalse(command.contains("uninstall"))
        }
        assertTrue(RemoteRecovery.command("restart_player").contains("sleep 2; am force-stop com.signagex.ai; am start"))
    }
    @Test(expected = IllegalStateException::class) fun arbitraryShellActionsAreRejected() { RemoteRecovery.command("reboot; rm -rf /") }
}
