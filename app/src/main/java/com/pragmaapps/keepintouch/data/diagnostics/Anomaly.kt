package com.pragmaapps.keepintouch.data.diagnostics

import com.pragmaapps.keepintouch.data.logging.AppLogger
import com.pragmaapps.keepintouch.data.logging.CallAnomaly
import com.pragmaapps.keepintouch.data.logging.CrashReporter

/** Situations that mean call detection may have silently lost a call. An ordinary ineligible call is NOT one. */
enum class Anomaly {
    /** A qualified answered call was observed but no call event was persisted for it. */
    NO_EVENT_PERSISTED,
    /** A call episode stayed open far past any real call. */
    EPISODE_OPEN_TOO_LONG,
    /** The telephony tracker was unregistered (or lost) while a call was active. */
    TRACKER_UNREGISTERED_DURING_CALL,
    /** The listener is connected, yet no call notification callback arrived during an observed call. */
    LISTENER_SILENT_DURING_CALL,
    /** A qualified, matched, due call did not end with a recorded completion. */
    QUALIFIED_NOT_COMPLETED,
    /** An event stayed IN_PROGRESS past its expected lifetime. */
    STUCK_IN_PROGRESS,
    /** A completed call session could not be handed to the processor. */
    SESSION_HANDOFF_FAILED,
    /** A processor or lifecycle stage threw. */
    STAGE_EXCEPTION
}

/** Why an anomaly fired - a fixed vocabulary, so it can go to Crashlytics. */
enum class AnomalyReason {
    NOTHING_PERSISTED, OPEN_OVER_LIMIT, CALL_ACTIVE_AT_UNREGISTER, NO_CALLBACKS_SEEN, COMPLETION_ABSENT,
    IN_PROGRESS_OVER_LIMIT, CHANNEL_REJECTED, EXCEPTION_THROWN, RETRIES_EXHAUSTED
}

/**
 * Records an anomaly in the journal every time it happens, and sends a rate-limited non-fatal to
 * Crashlytics carrying the stage, correlation id and a safe reason - see [FailureRateLimiter] for
 * how repeats stay visible without flooding.
 */
object AnomalyReporter {
    private val limiter = FailureRateLimiter(windowMs = 30 * 60 * 1000L)

    fun report(anomaly: Anomaly, reason: AnomalyReason, stage: ProcessingStage, correlationId: String = Diag.NO_CORRELATION, cause: Throwable? = null) {
        Diag.log(
            DiagStage.ANOMALY, DiagEvent.ANOMALY, correlationId,
            "anomaly" to anomaly, "reason" to reason, "at" to stage
        )
        AppLogger.e("Anomaly", "$anomaly ($reason) at $stage corr=$correlationId", cause)
        val decision = limiter.check(anomaly.name)
        if (!decision.allowed) return
        CrashReporter.reportUnthrottled(
            CallAnomaly.of(anomaly, reason, stage, correlationId, decision.suppressedSinceLast, cause)
        )
    }

    internal fun resetForTest() = Unit
}
