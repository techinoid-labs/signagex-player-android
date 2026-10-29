package com.signagex.ai.data.appsdk

/**
 * Limits the web app SDK bridge enforces on everything a page sends.
 *
 * Kept free of Android and org.json types so it runs in plain JVM unit tests. The SDK in the
 * page already validates before sending, but pages can come from the shared public library,
 * so every value is checked again here and anything outside the rules is dropped.
 */
object AppSdkRules {

    // ---- Player attributes (guide §9) ----

    const val MAX_ATTRIBUTES = 100
    const val MAX_ATTRIBUTE_STRING_LENGTH = 500
    private val ATTRIBUTE_KEY = Regex("^[a-z][a-z0-9_]{0,63}$")

    fun isValidAttributeKey(key: String): Boolean = ATTRIBUTE_KEY.matches(key)

    /**
     * Returns the value to store, or null when [value] breaks the rules.
     *
     * Allowed: a string up to [MAX_ATTRIBUTE_STRING_LENGTH] characters, a finite number, a
     * boolean, or a list holding only strings or only numbers. Numbers are widened to Double
     * or Long so an Int and a Long with the same value compare equal once stored.
     */
    fun normalizeAttributeValue(value: Any?): Any? = when (value) {
        is String -> value.takeIf { it.length <= MAX_ATTRIBUTE_STRING_LENGTH }
        is Boolean -> value
        is Number -> normalizeNumber(value)
        is List<*> -> normalizeList(value)
        else -> null
    }

    private fun normalizeNumber(value: Number): Number? = when (value) {
        is Int, is Long, is Short, is Byte -> value.toLong()
        else -> value.toDouble().takeIf { it.isFinite() }
    }

    private fun normalizeList(list: List<*>): List<Any>? {
        if (list.isEmpty()) return emptyList()
        return when {
            list.all { it is String } -> {
                val strings = list.map { it as String }
                strings.takeIf { all -> all.all { it.length <= MAX_ATTRIBUTE_STRING_LENGTH } }
            }
            list.all { it is Number } -> {
                val numbers = list.map { normalizeNumber(it as Number) }
                if (numbers.any { it == null }) null else numbers.map { it!! }
            }
            else -> null
        }
    }

    // ---- app_event (guide §8) ----

    val EVENT_LEVELS = setOf("debug", "info", "warning", "error", "fatal")
    const val MAX_EVENT_CODE_LENGTH = 128
    const val MAX_EVENT_MESSAGE_LENGTH = 1024
    const val MAX_EVENT_EXTRA_LENGTH = 16 * 1024
    const val MAX_EVENTS_PER_HOUR = 200
    private val EVENT_CODE = Regex("^[_a-zA-Z][-_0-9a-zA-Z]*$")

    fun isValidEventLevel(level: String): Boolean = level in EVENT_LEVELS

    fun isValidEventCode(code: String): Boolean =
        code.length <= MAX_EVENT_CODE_LENGTH && EVENT_CODE.matches(code)

    fun isValidEventMessage(message: String): Boolean = message.length <= MAX_EVENT_MESSAGE_LENGTH

    /**
     * [extraJson] is the serialised `extra` object; null means it was left out. Measured in
     * characters, as the SDK in the page does (`JSON.stringify(extra).length`), so an event the
     * page accepted is never dropped here for using non-ASCII text.
     */
    fun isValidEventExtra(extraJson: String?): Boolean =
        extraJson == null || extraJson.length <= MAX_EVENT_EXTRA_LENGTH
}

/**
 * Accepts at most [limit] events in any [windowMs] span. Not thread-safe; callers lock.
 *
 * The backend drops anything past 200 app events per player per hour, so the player applies
 * the same limit before queuing rather than spending an offline queue slot on an event that
 * would be thrown away on arrival.
 */
class SlidingWindowLimiter(
    private val limit: Int,
    private val windowMs: Long,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val accepted = ArrayDeque<Long>()

    fun tryAcquire(): Boolean {
        val now = clock()
        while (accepted.isNotEmpty() && now - accepted.first() >= windowMs) accepted.removeFirst()
        if (accepted.size >= limit) return false
        accepted.addLast(now)
        return true
    }
}
