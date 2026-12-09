package com.pragmaapps.keepintouch.data.logging

import com.pragmaapps.keepintouch.data.diagnostics.Anomaly
import com.pragmaapps.keepintouch.data.diagnostics.AnomalyReason
import com.pragmaapps.keepintouch.data.diagnostics.ProcessingStage
import com.pragmaapps.keepintouch.domain.model.Recurrence

/**
 * Everything sent to Crashlytics. Each kind of failure is its own class, created where it happens,
 * because Crashlytics groups reports by exception type and top stack frame.
 *
 * This is what keeps user data off Crashlytics: a report's message is a fixed string from this
 * file, [details] are built from typed non-personal values, and a cause keeps only its exception
 * type and stack - see [SanitizedCause]. Never add a parameter here that could hold a name, a
 * number, or text from a notification.
 */
sealed class AppFailure(
    description: String,
    cause: Throwable? = null,
    val details: Map<String, String> = emptyMap()
) : Exception(description, cause?.let(SanitizedCause::from))

/**
 * Stands in for a real exception: same type name and stack, without its message. System exception
 * messages can quote whatever they were working on, such as a contact or a query.
 */
class SanitizedCause private constructor(
    originalType: String,
    originalStack: Array<StackTraceElement>,
    cause: Throwable?
) : Exception(originalType, cause) {
    init {
        stackTrace = originalStack
    }

    companion object {
        private const val MAX_DEPTH = 5

        fun from(throwable: Throwable): SanitizedCause = from(throwable, 0)

        private fun from(throwable: Throwable, depth: Int): SanitizedCause {
            val next = throwable.cause?.takeIf { it !== throwable && depth < MAX_DEPTH }
            return SanitizedCause(throwable.javaClass.name, throwable.stackTrace, next?.let { from(it, depth + 1) })
        }
    }
}

private fun reminderDetails(recurrence: Recurrence, isWindow: Boolean, minutesUntilDue: Long) = mapOf(
    "recurrence" to recurrence.name,
    "is_window" to isWindow.toString(),
    "minutes_until_due" to minutesUntilDue.toString()
)

// Reminders
class ExactAlarmNotAllowed(recurrence: Recurrence, isWindow: Boolean, minutesUntilDue: Long) :
    AppFailure("Reminder not set: exact alarms aren't allowed", details = reminderDetails(recurrence, isWindow, minutesUntilDue))
class ReminderArmFailed(recurrence: Recurrence, isWindow: Boolean, minutesUntilDue: Long, cause: Throwable) :
    AppFailure("Reminder could not be set", cause, reminderDetails(recurrence, isWindow, minutesUntilDue))
class ReminderCancelFailed(cause: Throwable) : AppFailure("Reminder could not be cancelled", cause)
class DigestReminderArmFailed(cause: Throwable) : AppFailure("Daily reminder could not be set", cause)
class DigestReminderCancelFailed(cause: Throwable) : AppFailure("Daily reminder could not be cancelled", cause)
class BootRearmFailed(cause: Throwable) : AppFailure("Reminders could not be set again after a restart", cause)
class ExactAlarmRearmFailed(cause: Throwable) : AppFailure("Reminders could not be set after exact alarms were allowed", cause)

// Notifications
class ImportantReminderBlocked(pending: Int) :
    AppFailure("Reminder dropped: notifications aren't allowed", details = mapOf("pending" to pending.toString()))
class DigestReminderBlocked(pending: Int) :
    AppFailure("Daily reminder dropped: notifications aren't allowed", details = mapOf("pending" to pending.toString()))
class PostCallPromptBlocked : AppFailure("Post-call prompt dropped: notifications aren't allowed")
class ImportantReminderPostFailed(cause: Throwable) : AppFailure("Reminder notification could not be shown", cause)
class DigestReminderPostFailed(cause: Throwable) : AppFailure("Daily reminder notification could not be shown", cause)
class PostCallPromptFailed(cause: Throwable) : AppFailure("Post-call prompt could not be shown", cause)
class NotificationChannelsFailed(cause: Throwable) : AppFailure("Notification channels could not be created", cause)

// Call detection
class ListenerLost : AppFailure("Call listener disconnected while notification access is still granted")
class CallNotificationPostedFailed(cause: Throwable) : AppFailure("A call notification could not be processed", cause)
class CallNotificationRemovedFailed(cause: Throwable) : AppFailure("A call notification's removal could not be processed", cause)
class CallSessionEndFailed(cause: Throwable) : AppFailure("The end of a phone call could not be processed", cause)
class PhoneStateTrackingFailed(stage: String, cause: Throwable) :
    AppFailure("Phone call status tracking failed", cause, mapOf("stage" to stage))
class DialerLookupFailed(cause: Throwable) : AppFailure("The default dialer could not be found", cause)
class CallScreeningFailed(cause: Throwable) : AppFailure("A screened call could not be recorded", cause)
class AvatarHashFailed(cause: Throwable) : AppFailure("A caller's avatar could not be read", cause)

// Schedules and contacts
class ScheduleCompleteFailed(cause: Throwable) : AppFailure("A schedule could not be completed from the post-call prompt", cause)
class ContactSyncFailed(cause: Throwable) : AppFailure("Contacts could not be synced", cause)
class ContactLookupFailed(cause: Throwable) : AppFailure("A contact's current key could not be found", cause)
class ContactRenameFailed(cause: Throwable? = null) : AppFailure("A contact could not be renamed", cause)
class ContactsObserverFailed(stage: String, cause: Throwable) :
    AppFailure("Watching for contact changes failed", cause, mapOf("stage" to stage))

/**
 * A call-detection anomaly (see Anomaly). One class per kind, because Crashlytics groups reports
 * by exception type and top stack frame - a shared class would merge unrelated anomalies.
 */
sealed class CallAnomaly(
    description: String,
    stage: ProcessingStage,
    reason: AnomalyReason,
    correlationId: String,
    suppressed: Int,
    cause: Throwable?
) : AppFailure(
    description,
    cause,
    mapOf(
        "stage" to stage.name.lowercase(),
        "reason" to reason.name.lowercase(),
        "correlation_id" to correlationId,
        "suppressed_since_last" to suppressed.toString()
    )
) {
    companion object {
        fun of(kind: Anomaly, reason: AnomalyReason, stage: ProcessingStage, corr: String, suppressed: Int, cause: Throwable?): CallAnomaly = when (kind) {
            Anomaly.NO_EVENT_PERSISTED -> AnomalyNoEventPersisted(stage, reason, corr, suppressed, cause)
            Anomaly.EPISODE_OPEN_TOO_LONG -> AnomalyEpisodeOpenTooLong(stage, reason, corr, suppressed, cause)
            Anomaly.TRACKER_UNREGISTERED_DURING_CALL -> AnomalyTrackerUnregisteredDuringCall(stage, reason, corr, suppressed, cause)
            Anomaly.LISTENER_SILENT_DURING_CALL -> AnomalyListenerSilentDuringCall(stage, reason, corr, suppressed, cause)
            Anomaly.QUALIFIED_NOT_COMPLETED -> AnomalyQualifiedNotCompleted(stage, reason, corr, suppressed, cause)
            Anomaly.STUCK_IN_PROGRESS -> AnomalyStuckInProgress(stage, reason, corr, suppressed, cause)
            Anomaly.SESSION_HANDOFF_FAILED -> AnomalySessionHandoffFailed(stage, reason, corr, suppressed, cause)
            Anomaly.STAGE_EXCEPTION -> AnomalyStageException(stage, reason, corr, suppressed, cause)
        }
    }
}

class AnomalyNoEventPersisted(s: ProcessingStage, r: AnomalyReason, c: String, n: Int, t: Throwable?) :
    CallAnomaly("A qualified call was seen but no call event was saved", s, r, c, n, t)
class AnomalyEpisodeOpenTooLong(s: ProcessingStage, r: AnomalyReason, c: String, n: Int, t: Throwable?) :
    CallAnomaly("A call episode stayed open far longer than a call", s, r, c, n, t)
class AnomalyTrackerUnregisteredDuringCall(s: ProcessingStage, r: AnomalyReason, c: String, n: Int, t: Throwable?) :
    CallAnomaly("Call tracking was unregistered while a call was active", s, r, c, n, t)
class AnomalyListenerSilentDuringCall(s: ProcessingStage, r: AnomalyReason, c: String, n: Int, t: Throwable?) :
    CallAnomaly("The notification listener was connected but saw no call notification during a call", s, r, c, n, t)
class AnomalyQualifiedNotCompleted(s: ProcessingStage, r: AnomalyReason, c: String, n: Int, t: Throwable?) :
    CallAnomaly("A qualified, matched call did not complete its schedule", s, r, c, n, t)
class AnomalyStuckInProgress(s: ProcessingStage, r: AnomalyReason, c: String, n: Int, t: Throwable?) :
    CallAnomaly("A call event stayed in progress", s, r, c, n, t)
class AnomalySessionHandoffFailed(s: ProcessingStage, r: AnomalyReason, c: String, n: Int, t: Throwable?) :
    CallAnomaly("A finished call session could not be handed to the processor", s, r, c, n, t)
class AnomalyStageException(s: ProcessingStage, r: AnomalyReason, c: String, n: Int, t: Throwable?) :
    CallAnomaly("A call-detection stage threw an exception", s, r, c, n, t)
