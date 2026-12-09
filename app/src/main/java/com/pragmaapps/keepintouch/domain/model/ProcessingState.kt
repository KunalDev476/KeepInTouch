package com.pragmaapps.keepintouch.domain.model

/**
 * Where a detected call is in the pipeline from observation to schedule completion. Persisted on
 * the call event so unfinished work survives process death and can be picked up again.
 */
enum class ProcessingState {
    /** The episode exists and may still be going on (no end time yet). */
    OBSERVED,
    /** The call ended and downstream processing (identity, match, completion) has started but not finished. A row stuck here means the process died mid-way. */
    IN_PROGRESS,
    /** The caller was resolved to a name or number. */
    IDENTITY_RESOLVED,
    /** A single, due schedule matched and a qualified call is about to complete it. */
    MATCHED,
    /** The schedule's completion was recorded (or the post-call flow took over). */
    COMPLETED,
    /** Downstream processing failed; [CallEvent.nextAttemptAt] says when to try again. */
    RETRY_REQUIRED,
    /** Finished without completing a schedule; [CallEvent.outcome] says why. */
    DISCARDED;

    val isTerminal: Boolean get() = this == COMPLETED || this == DISCARDED
}

/** Why a call did, or did not, complete a schedule. Every non-completion has exactly one of these. */
enum class CallOutcome {
    COMPLETED_SCHEDULE,
    BELOW_THRESHOLD,
    NOT_CONNECTED,
    DIRECTION_DISABLED,
    DIRECTION_UNKNOWN,
    VIDEO_OR_GROUP_CALL,
    IDENTITY_UNAVAILABLE,
    CONTACT_NOT_FOUND,
    NO_MATCHING_SCHEDULE,
    SCHEDULE_NOT_DUE,
    ALREADY_COMPLETED,
    AWAITING_USER_CONFIRMATION,
    UNCONFIRMED_OUTGOING_PROMPTED,
    DATABASE_FAILURE,
    RETRY_EXHAUSTED,
    EPISODE_INCOMPLETE
}
