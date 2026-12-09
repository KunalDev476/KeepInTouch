package com.pragmaapps.keepintouch.domain.usecase

import com.pragmaapps.keepintouch.data.diagnostics.Diag
import com.pragmaapps.keepintouch.data.diagnostics.DiagEvent
import com.pragmaapps.keepintouch.data.diagnostics.DiagStage
import com.pragmaapps.keepintouch.data.logging.AppLogger
import com.pragmaapps.keepintouch.data.logging.Breadcrumb
import com.pragmaapps.keepintouch.data.logging.Breadcrumbs
import com.pragmaapps.keepintouch.data.logging.MatchKind
import com.pragmaapps.keepintouch.data.notification.CallNotificationExtras
import com.pragmaapps.keepintouch.data.prefs.DetectionSettingsSource
import com.pragmaapps.keepintouch.domain.model.CallEvent
import com.pragmaapps.keepintouch.domain.model.CallOutcome
import com.pragmaapps.keepintouch.domain.model.PendingMatch
import com.pragmaapps.keepintouch.domain.model.ProcessingState
import com.pragmaapps.keepintouch.domain.repository.CallEventRepository
import com.pragmaapps.keepintouch.domain.repository.PendingMatchRepository
import com.pragmaapps.keepintouch.domain.repository.PostCallConfirmationNotifier
import com.pragmaapps.keepintouch.domain.repository.ScheduleRepository
import com.pragmaapps.keepintouch.domain.util.DialerCallSignals
import com.pragmaapps.keepintouch.domain.util.QualifyingCallRule
import com.pragmaapps.keepintouch.domain.util.RecurrenceEngine
import com.pragmaapps.keepintouch.domain.util.UnconfirmedOutgoingCallRule
import javax.inject.Inject

private const val TAG = "ProcessFinalizedCall"

/** What happened to one finalized call: the state it ends in, and why. Never silent. */
data class ProcessingResult(
    val state: ProcessingState,
    val outcome: CallOutcome,
    val matchedScheduleId: Long? = null
)

/**
 * Implements spec section 4 (match call -> schedule) and section 5 (fulfill), operating purely
 * through repository interfaces. Matching (attaching matchedScheduleId/matchConfidence for
 * Diagnostics) runs for every finalized call. Taking action - auto-fulfilling, or raising a
 * Confirm-screen prompt - only happens for QUALIFYING calls: a non-qualifying call can never
 * fulfill anything, so asking "which contact was this?" about one would be noise.
 *
 * Every path ends in a [ProcessingResult] naming the outcome, so no call disappears without a
 * reason. A repository failure is not swallowed here: it propagates so the caller can mark the
 * event RETRY_REQUIRED. The use case is safe to run again for the same event: completion is
 * unique per call event and the pending-match prompt is only created once.
 */
class ProcessFinalizedCallUseCase @Inject constructor(
    private val matchCallToSchedule: MatchCallToScheduleUseCase,
    private val fulfillSchedule: FulfillScheduleUseCase,
    private val scheduleRepository: ScheduleRepository,
    private val callEventRepository: CallEventRepository,
    private val pendingMatchRepository: PendingMatchRepository,
    private val syncContacts: SyncContactsUseCase,
    private val detectionPreferences: DetectionSettingsSource,
    private val postCallConfirmationNotifier: PostCallConfirmationNotifier
) {
    /** Replaced in tests. */
    internal var clock: () -> Long = System::currentTimeMillis

    /**
     * [onStage] lets the caller persist the intermediate IDENTITY_RESOLVED / MATCHED states as
     * they're reached.
     */
    suspend operator fun invoke(
        event: CallEvent,
        onStage: suspend (ProcessingState) -> Unit = {}
    ): ProcessingResult {
        val correlation = event.episodeId.ifEmpty { Diag.NO_CORRELATION }
        // The caller's number, when the dialer's notification carried one in its caller Person -
        // trusted over the name (see MatchCallToScheduleUseCase).
        val callerNumber = CallNotificationExtras.lastCallerNumber(event.rawJson)
        val identityKnown = event.notificationName != DialerCallSignals.UNKNOWN_NAME || callerNumber != null
        Diag.log(
            DiagStage.IDENTITY, if (identityKnown) DiagEvent.IDENTITY_RESOLVED else DiagEvent.IDENTITY_UNAVAILABLE, correlation,
            "has_number" to (callerNumber != null), "named" to (event.notificationName != DialerCallSignals.UNKNOWN_NAME)
        )
        if (identityKnown) onStage(ProcessingState.IDENTITY_RESOLVED)

        var outcome = matchCallToSchedule(event.notificationName, callerNumber)
        // The contact may have been renamed moments ago, before the contacts observer's sync
        // refreshed the schedule's name snapshot - sync once and retry before giving up. Only for
        // qualifying calls, since only those can act on a match.
        if (event.qualified && (outcome == MatchOutcome.NoMatch || outcome is MatchOutcome.ContactWithoutSchedule)) {
            syncContacts()
            outcome = matchCallToSchedule(event.notificationName, callerNumber)
        }
        val matchKind = when (outcome) {
            is MatchOutcome.UniqueSchedule -> MatchKind.UNIQUE_SCHEDULE
            is MatchOutcome.DuplicateSchedules -> MatchKind.DUPLICATE_SCHEDULES
            is MatchOutcome.ContactWithoutSchedule -> MatchKind.CONTACT_WITHOUT_SCHEDULE
            MatchOutcome.NoMatch -> MatchKind.NO_MATCH
        }
        // Names and numbers never go to the log or to Crashlytics - only the outcome type and whether there was a number.
        AppLogger.i(TAG, "Match outcome: $matchKind (number=${if (callerNumber != null) "yes" else "none"})")
        Diag.log(DiagStage.MATCH, DiagEvent.MATCH_RESULT, correlation, "match" to matchKind, "qualified" to event.qualified)
        Breadcrumbs.log(
            Breadcrumb.CALL_MATCH_RESULT,
            "outcome" to matchKind,
            "confidence" to (outcome as? MatchOutcome.UniqueSchedule)?.confidence,
            "had_number" to (callerNumber != null),
            "qualified" to event.qualified
        )

        val matchedScheduleId = (outcome as? MatchOutcome.UniqueSchedule)?.scheduleId
        // Always record the best-effort match attempt, even when not qualified, purely for Diagnostics.
        if (outcome is MatchOutcome.UniqueSchedule) {
            callEventRepository.update(event.copy(matchedScheduleId = outcome.scheduleId, matchConfidence = outcome.confidence))
        }

        if (!event.qualified) {
            // Never act on a non-qualifying call - except an unconfirmed outgoing one.
            val unconfirmed = handleUnconfirmedOutgoing(event, outcome)
            if (unconfirmed != null) return unconfirmed.copy(matchedScheduleId = matchedScheduleId)
            val reason = QualifyingCallRule.disqualification(
                QualifyingCallRule.Signals(event.connected, event.direction, event.isGroupCall, event.isVideo, event.inferredDurationMs),
                detectionPreferences.settings.value
            ) ?: CallOutcome.NOT_CONNECTED
            return ProcessingResult(ProcessingState.DISCARDED, reason, matchedScheduleId)
        }

        return when (outcome) {
            is MatchOutcome.UniqueSchedule -> tryFulfill(event, outcome, onStage)
            // The call matched a synced contact with no active schedule at all - no schedule to
            // confirm against, so there's nothing to ask the user.
            is MatchOutcome.ContactWithoutSchedule ->
                ProcessingResult(ProcessingState.DISCARDED, CallOutcome.NO_MATCHING_SCHEDULE)
            is MatchOutcome.DuplicateSchedules -> {
                insertPendingOnce(event, outcome.scheduleIds, outcome.explanation)
                ProcessingResult(ProcessingState.COMPLETED, CallOutcome.AWAITING_USER_CONFIRMATION)
            }
            MatchOutcome.NoMatch ->
                ProcessingResult(
                    ProcessingState.DISCARDED,
                    if (identityKnown) CallOutcome.CONTACT_NOT_FOUND else CallOutcome.IDENTITY_UNAVAILABLE
                )
        }
    }

    private suspend fun insertPendingOnce(event: CallEvent, scheduleIds: List<Long>, reason: String) {
        if (pendingMatchRepository.findByCallEventId(event.id) != null) return // a retry must not ask twice
        pendingMatchRepository.insert(
            PendingMatch(
                id = 0,
                callEventId = event.id,
                candidateScheduleIds = scheduleIds,
                candidateContactIds = emptyList(),
                reason = reason,
                createdAt = clock(),
                resolvedAt = null,
                resolvedScheduleId = null
            )
        )
    }

    /**
     * An outgoing dialer call whose answer couldn't be detected (see UnconfirmedOutgoingCallRule):
     * under 30s the user is asked with a post-call notification, 30s or more completes the schedule.
     * Only a single, currently-due schedule - several matches are already a Confirm-screen prompt.
     * Returns null when this rule doesn't apply.
     */
    private suspend fun handleUnconfirmedOutgoing(event: CallEvent, outcome: MatchOutcome): ProcessingResult? {
        val decision = UnconfirmedOutgoingCallRule.decide(event, detectionPreferences.settings.value.countOutgoing)
        if (decision == UnconfirmedOutgoingCallRule.Decision.NONE) return null
        if (outcome !is MatchOutcome.UniqueSchedule) return null
        val schedule = scheduleRepository.findById(outcome.scheduleId) ?: return null
        if (!RecurrenceEngine.isDue(schedule, clock())) {
            AppLogger.d(TAG, "Unconfirmed outgoing call (event id=${event.id}) matched a schedule that isn't due - nothing to do")
            return ProcessingResult(ProcessingState.DISCARDED, CallOutcome.SCHEDULE_NOT_DUE)
        }
        val durationSec = UnconfirmedOutgoingCallRule.dialToHangUpMs(event.statesSeen)?.div(1000)
        return when (decision) {
            UnconfirmedOutgoingCallRule.Decision.ASK_USER -> {
                postCallConfirmationNotifier.show(event, schedule)
                ProcessingResult(ProcessingState.COMPLETED, CallOutcome.UNCONFIRMED_OUTGOING_PROMPTED)
            }
            UnconfirmedOutgoingCallRule.Decision.AUTO_COMPLETE -> {
                val result = fulfillSchedule(
                    schedule,
                    event.id,
                    outcome.confidence,
                    "Outgoing call of ${durationSec}s with no answer signal - 30s or longer counts as completed",
                    completedAt = event.endTime ?: clock()
                )
                AppLogger.i(TAG, "Unconfirmed outgoing call (event id=${event.id}, ${durationSec}s) -> $result")
                ProcessingResult(
                    ProcessingState.COMPLETED,
                    if (result == FulfillResult.COMPLETED) CallOutcome.COMPLETED_SCHEDULE else CallOutcome.ALREADY_COMPLETED,
                    schedule.id
                )
            }
            UnconfirmedOutgoingCallRule.Decision.NONE -> null
        }
    }

    private suspend fun tryFulfill(
        event: CallEvent,
        outcome: MatchOutcome.UniqueSchedule,
        onStage: suspend (ProcessingState) -> Unit
    ): ProcessingResult {
        val schedule = scheduleRepository.findById(outcome.scheduleId)
            ?: return ProcessingResult(ProcessingState.DISCARDED, CallOutcome.NO_MATCHING_SCHEDULE, outcome.scheduleId)
        if (!RecurrenceEngine.isDue(schedule, clock())) {
            // Matched, but not currently due: never marked Done just because a call happened.
            Diag.log(DiagStage.COMPLETION, DiagEvent.COMPLETION_SKIPPED, event.episodeId.ifEmpty { Diag.NO_CORRELATION })
            return ProcessingResult(ProcessingState.DISCARDED, CallOutcome.SCHEDULE_NOT_DUE, schedule.id)
        }
        onStage(ProcessingState.MATCHED)
        val result = fulfillSchedule(schedule, event.id, outcome.confidence, outcome.explanation, avatarHashToLearn = event.avatarHash)
        Diag.log(
            DiagStage.COMPLETION,
            if (result == FulfillResult.COMPLETED) DiagEvent.COMPLETION_RECORDED else DiagEvent.COMPLETION_SKIPPED,
            event.episodeId.ifEmpty { Diag.NO_CORRELATION }
        )
        return ProcessingResult(
            ProcessingState.COMPLETED,
            if (result == FulfillResult.COMPLETED) CallOutcome.COMPLETED_SCHEDULE else CallOutcome.ALREADY_COMPLETED,
            schedule.id
        )
    }
}
