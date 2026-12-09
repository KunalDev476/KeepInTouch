package com.pragmaapps.keepintouch.data.notification

import com.pragmaapps.keepintouch.domain.model.CallEvent

/**
 * Decides what to do with an episode that has no end yet. Pure, so every rule is unit-tested.
 *
 * An episode that has gone on far longer than any call, or whose notification is gone while the
 * call is not still in progress, lost its end signal. Its real duration is unknowable, so it is
 * closed as incomplete and never qualifies: marking a schedule Done on a guessed duration is worse
 * than leaving it for the user.
 */
object EpisodeReconciliation {
    enum class Action { KEEP, REPORT_ONLY, CLOSE_INCOMPLETE }
    enum class Why { NONE, OPEN_TOO_LONG, ABANDONED, REMOVAL_MISSED }

    data class Decision(val action: Action, val why: Why)

    /** Past this, an open episode is reported. No real call is this long. */
    const val REPORT_AFTER_MS = 2L * 60 * 60 * 1000

    /** Past this, an open episode is closed as incomplete. */
    const val CLOSE_AFTER_MS = 6L * 60 * 60 * 1000

    /** A just-posted episode isn't compared with the active notifications yet - the listing may predate it. */
    const val MISSED_REMOVAL_GRACE_MS = 60_000L

    /**
     * @param activeKeys notification keys showing right now, or null when unknown (don't use them).
     * @param callInProgress whether a phone call is currently ringing or active (only dialer episodes wait on it).
     */
    fun decide(event: CallEvent, nowMs: Long, activeKeys: Set<String>?, callInProgress: Boolean, isDialer: Boolean): Decision {
        if (event.endTime != null) return Decision(Action.KEEP, Why.NONE)
        val age = nowMs - event.postTime
        return when {
            age >= CLOSE_AFTER_MS -> Decision(Action.CLOSE_INCOMPLETE, Why.ABANDONED)
            activeKeys != null && event.notifKey !in activeKeys && age >= MISSED_REMOVAL_GRACE_MS && !(isDialer && callInProgress) ->
                Decision(Action.CLOSE_INCOMPLETE, Why.REMOVAL_MISSED)
            age >= REPORT_AFTER_MS -> Decision(Action.REPORT_ONLY, Why.OPEN_TOO_LONG)
            else -> Decision(Action.KEEP, Why.NONE)
        }
    }
}
