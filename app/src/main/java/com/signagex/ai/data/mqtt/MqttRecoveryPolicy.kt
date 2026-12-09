package com.signagex.ai.data.mqtt

/**
 * When a player that cannot get its MQTT connection back restarts itself: the presence
 * watchdog's last resort (Linux af48df6, December player contract C1).
 *
 * After the 29 Nov network outage one Linux screen never reconnected and another took 9 hours,
 * although the network came back within minutes. A player that has been disconnected for
 * [RESTART_AFTER_MS] while the backend answers over HTTPS is stuck, not offline: a fresh process
 * connects in seconds. It restarts at most once per [MIN_GAP_MS] (the time is kept across
 * restarts), so a real broker outage never turns into a restart loop.
 */
object MqttRecoveryPolicy {

    const val RESTART_AFTER_MS = 5 * 60_000L
    const val MIN_GAP_MS = 30 * 60_000L

    /** A connect attempt that has not finished in this long is stuck: stop waiting for it. */
    const val STUCK_CONNECT_MS = 3 * 60_000L

    /** How often the watchdog looks. */
    const val TICK_MS = 30_000L

    /**
     * @param downForMs how long MQTT has been down (null while connected)
     * @param msSinceLastRestart wall-clock time since the last recovery restart (null: never).
     *        A negative value (the clock went back) counts by its size, so a clock that was
     *        wrong when the time was saved can neither block recovery for good nor loop it.
     */
    fun shouldRestart(downForMs: Long?, msSinceLastRestart: Long?, serverReachable: Boolean): Boolean {
        if (downForMs == null || downForMs < RESTART_AFTER_MS || !serverReachable) return false
        return msSinceLastRestart == null || Math.abs(msSinceLastRestart) >= MIN_GAP_MS
    }

    /** Whether it is worth asking the server at all (the cheap checks of [shouldRestart]). */
    fun restartDue(downForMs: Long?, msSinceLastRestart: Long?): Boolean =
        shouldRestart(downForMs, msSinceLastRestart, serverReachable = true)

    fun connectIsStuck(nowMs: Long, connectingSinceMs: Long?): Boolean =
        connectingSinceMs != null && nowMs - connectingSinceMs >= STUCK_CONNECT_MS
}
