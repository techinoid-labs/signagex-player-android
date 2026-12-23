package com.signagex.ai.data.pop

/**
 * When to tell the CMS that this screen lost its proof-of-play key (the CMS answers 409
 * `key_exists` while nothing is stored locally). The key request repeats every 10 minutes, so
 * without this the warning would flood Device Events.
 *
 * Warn on the first detection, then at most once per [repeatMs] while it lasts. Once a key is
 * obtained again, [onKeyObtained] says whether to announce the recovery (only after a warning).
 * [lastWarnedAtMs] is persisted by [PopKeyStore], so an app restart between the warning and the
 * reset neither re-warns early nor loses the "restored" line.
 * Not thread-safe on its own: [PopKeyStore] calls it under its own lock.
 */
class MissingKeyAlert(
    initialLastWarnedAtMs: Long? = null,
    private val repeatMs: Long = DAY_MS,
) {
    var lastWarnedAtMs: Long? = initialLastWarnedAtMs
        private set

    fun shouldWarn(nowMs: Long): Boolean {
        val last = lastWarnedAtMs
        if (last != null && nowMs - last < repeatMs && nowMs >= last) return false
        lastWarnedAtMs = nowMs
        return true
    }

    fun onKeyObtained(): Boolean {
        val warned = lastWarnedAtMs != null
        lastWarnedAtMs = null
        return warned
    }

    companion object {
        const val DAY_MS = 24 * 60 * 60_000L
    }
}
