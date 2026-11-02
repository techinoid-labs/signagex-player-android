package com.signagex.ai.data.settings

import android.util.Log
import com.signagex.ai.data.ShellExecutor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Panel sleep for the `display_off` off-hours mode.
 *
 * Needs root (`input keyevent SLEEP/WAKEUP`). Without it the off-hours screen is black at
 * minimum window brightness, which is as close to off as an app can get. Calls are idempotent:
 * only a change of state sends a key event.
 */
object DisplayPower {
    private const val TAG = "DisplayPower"
    private const val KEYCODE_SLEEP = 223
    private const val KEYCODE_WAKEUP = 224

    @Volatile private var asleep = false

    fun sleep(scope: CoroutineScope) {
        if (asleep) return
        asleep = true
        send(scope, KEYCODE_SLEEP)
    }

    fun wake(scope: CoroutineScope) {
        if (!asleep) return
        asleep = false
        send(scope, KEYCODE_WAKEUP)
    }

    private fun send(scope: CoroutineScope, keyCode: Int) {
        scope.launch(Dispatchers.IO) {
            try {
                ShellExecutor.execute("input keyevent $keyCode")
                Log.i(TAG, "display ${if (keyCode == KEYCODE_SLEEP) "off" else "on"}")
            } catch (e: Exception) {
                Log.i(TAG, "no root for display power — staying on a black screen: ${e.message}")
            }
        }
    }
}
