package com.pragmaapps.keepintouch.data.diagnostics

import java.util.concurrent.ConcurrentHashMap

/**
 * Rate-limits reports per key without hiding that a failure keeps happening: the first
 * occurrence is allowed, repeats inside [windowMs] are suppressed but counted, and the next
 * allowed report carries that count. A recurring failure therefore always surfaces again each
 * window (and again in every new process), instead of going quiet for hours.
 */
class FailureRateLimiter(
    private val windowMs: Long,
    private val clock: () -> Long = System::currentTimeMillis
) {
    data class Decision(val allowed: Boolean, val suppressedSinceLast: Int)

    private class Entry(var lastAllowedAt: Long, var suppressed: Int)

    private val entries = ConcurrentHashMap<String, Entry>()

    fun check(key: String): Decision {
        val now = clock()
        val entry = entries.computeIfAbsent(key) { Entry(Long.MIN_VALUE, 0) }
        synchronized(entry) {
            if (entry.lastAllowedAt != Long.MIN_VALUE && now - entry.lastAllowedAt < windowMs) {
                entry.suppressed++
                return Decision(false, entry.suppressed)
            }
            val carried = entry.suppressed
            entry.lastAllowedAt = now
            entry.suppressed = 0
            return Decision(true, carried)
        }
    }
}
