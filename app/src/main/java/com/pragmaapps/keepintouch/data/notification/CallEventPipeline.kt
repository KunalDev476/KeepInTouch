package com.pragmaapps.keepintouch.data.notification

import com.pragmaapps.keepintouch.data.diagnostics.Anomaly
import com.pragmaapps.keepintouch.data.diagnostics.AnomalyReason
import com.pragmaapps.keepintouch.data.diagnostics.AnomalyReporter
import com.pragmaapps.keepintouch.data.diagnostics.CallDetectionState
import com.pragmaapps.keepintouch.data.diagnostics.Diag
import com.pragmaapps.keepintouch.data.diagnostics.DiagEvent
import com.pragmaapps.keepintouch.data.diagnostics.DiagStage
import com.pragmaapps.keepintouch.data.diagnostics.ProcessingStage
import com.pragmaapps.keepintouch.data.logging.AppLogger
import com.pragmaapps.keepintouch.domain.model.CallEvent
import com.pragmaapps.keepintouch.domain.model.CallOutcome
import com.pragmaapps.keepintouch.domain.model.ProcessingState
import com.pragmaapps.keepintouch.domain.repository.CallEventRepository
import com.pragmaapps.keepintouch.domain.repository.ScheduleCompletionRepository
import com.pragmaapps.keepintouch.domain.usecase.ProcessFinalizedCallUseCase
import com.pragmaapps.keepintouch.domain.usecase.ProcessingResult
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "CallEventPipeline"

/**
 * Runs a finalized call through identity, matching and completion with durable state. The event
 * is marked IN_PROGRESS in the database BEFORE downstream work starts, and only reaches a terminal
 * state (COMPLETED / DISCARDED, each with an outcome) once that work has succeeded - a failure
 * leaves it RETRY_REQUIRED with a backoff, and a process death leaves it IN_PROGRESS for
 * [CallEventRecovery] to pick up. Retries are bounded: after [MAX_ATTEMPTS] it is DISCARDED as
 * RETRY_EXHAUSTED and reported, never retried forever.
 */
@Singleton
class CallEventPipeline @Inject constructor(
    private val callEventRepository: CallEventRepository,
    private val completionRepository: ScheduleCompletionRepository,
    private val processFinalizedCall: ProcessFinalizedCallUseCase
) {
    /** Replaced in tests. */
    internal var clock: () -> Long = System::currentTimeMillis

    /** First processing of a freshly finalized call. Throws only if even the IN_PROGRESS marker can't be saved. */
    suspend fun process(finalized: CallEvent): CallEvent {
        val inProgress = finalized.copy(processingState = ProcessingState.IN_PROGRESS, stateUpdatedAt = clock(), nextAttemptAt = null)
        callEventRepository.update(inProgress)
        logState(inProgress)
        return runDownstream(inProgress)
    }

    /**
     * Another attempt for an event that was IN_PROGRESS when the process died (that attempt counts
     * as failed), or RETRY_REQUIRED and due. [CallEvent.attemptCount] is the number of failed
     * attempts so far.
     */
    suspend fun retry(event: CallEvent): CallEvent {
        val failedSoFar = event.attemptCount + if (event.processingState == ProcessingState.RETRY_REQUIRED) 0 else 1
        Diag.log(DiagStage.RECOVERY, DiagEvent.RECOVERY_RETRY, event.episodeId.ifEmpty { Diag.NO_CORRELATION }, "failed_so_far" to failedSoFar)
        if (failedSoFar >= MAX_ATTEMPTS) return exhaust(event.copy(attemptCount = failedSoFar), null)
        val inProgress = event.copy(
            processingState = ProcessingState.IN_PROGRESS, attemptCount = failedSoFar, stateUpdatedAt = clock(), nextAttemptAt = null
        )
        callEventRepository.update(inProgress)
        logState(inProgress)
        return runDownstream(inProgress)
    }

    private suspend fun runDownstream(event: CallEvent): CallEvent {
        CallDetectionState.processingStage = ProcessingStage.IDENTITY
        val result: ProcessingResult = try {
            processFinalizedCall(event) { stage ->
                CallDetectionState.processingStage =
                    if (stage == ProcessingState.MATCHED) ProcessingStage.COMPLETE else ProcessingStage.MATCH
                persistState(event, stage)
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            return failed(event, t)
        } finally {
            CallDetectionState.processingStage = ProcessingStage.IDLE
        }
        return try {
            val finished = persistResult(event, result)
            verifyCompletion(finished, result)
            finished
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            failed(event, t)
        }
    }

    private suspend fun persistState(event: CallEvent, state: ProcessingState) {
        val latest = callEventRepository.findById(event.id) ?: event
        val updated = latest.copy(processingState = state, stateUpdatedAt = clock())
        callEventRepository.update(updated)
        logState(updated)
    }

    private suspend fun persistResult(event: CallEvent, result: ProcessingResult): CallEvent {
        // Re-read: the use case may have attached the matched schedule to the stored row.
        val latest = callEventRepository.findById(event.id) ?: event
        val finished = latest.copy(
            processingState = result.state,
            outcome = result.outcome,
            matchedScheduleId = result.matchedScheduleId ?: latest.matchedScheduleId,
            nextAttemptAt = null,
            stateUpdatedAt = clock()
        )
        callEventRepository.update(finished)
        logState(finished)
        return finished
    }

    /** A qualified call that reports itself completed must really have a completion row. */
    private suspend fun verifyCompletion(finished: CallEvent, result: ProcessingResult) {
        val claimsCompletion = result.outcome == CallOutcome.COMPLETED_SCHEDULE || result.outcome == CallOutcome.ALREADY_COMPLETED
        if (finished.qualified && claimsCompletion && completionRepository.countForCallEvent(finished.id) == 0) {
            AnomalyReporter.report(
                Anomaly.QUALIFIED_NOT_COMPLETED, AnomalyReason.COMPLETION_ABSENT, ProcessingStage.COMPLETE,
                finished.episodeId.ifEmpty { Diag.NO_CORRELATION }
            )
        }
    }

    private suspend fun failed(event: CallEvent, cause: Throwable): CallEvent {
        val correlation = event.episodeId.ifEmpty { Diag.NO_CORRELATION }
        AppLogger.e(TAG, "Downstream processing failed (attempt ${event.attemptCount + 1})", cause)
        AnomalyReporter.report(Anomaly.STAGE_EXCEPTION, AnomalyReason.EXCEPTION_THROWN, ProcessingStage.FINALIZE, correlation, cause)
        val attempt = event.attemptCount + 1
        if (attempt >= MAX_ATTEMPTS) return exhaust(event.copy(attemptCount = attempt), cause)
        val retrying = event.copy(
            processingState = ProcessingState.RETRY_REQUIRED,
            attemptCount = attempt,
            nextAttemptAt = clock() + backoffMs(attempt),
            outcome = CallOutcome.DATABASE_FAILURE,
            stateUpdatedAt = clock()
        )
        // If even this can't be saved the row stays IN_PROGRESS, and startup recovery retries it.
        runCatching { callEventRepository.update(retrying) }
        logState(retrying)
        return retrying
    }

    private suspend fun exhaust(event: CallEvent, cause: Throwable?): CallEvent {
        val correlation = event.episodeId.ifEmpty { Diag.NO_CORRELATION }
        val discarded = event.copy(
            processingState = ProcessingState.DISCARDED,
            outcome = CallOutcome.RETRY_EXHAUSTED,
            nextAttemptAt = null,
            stateUpdatedAt = clock()
        )
        runCatching { callEventRepository.update(discarded) }
        Diag.log(DiagStage.RECOVERY, DiagEvent.RECOVERY_EXHAUSTED, correlation, "attempts" to event.attemptCount, "qualified" to event.qualified)
        AnomalyReporter.report(
            if (event.qualified) Anomaly.QUALIFIED_NOT_COMPLETED else Anomaly.STAGE_EXCEPTION,
            AnomalyReason.RETRIES_EXHAUSTED, ProcessingStage.RECOVERY, correlation, cause
        )
        return discarded
    }

    private fun logState(event: CallEvent) {
        Diag.log(
            DiagStage.COMPLETION, DiagEvent.PROCESSING_STATE, event.episodeId.ifEmpty { Diag.NO_CORRELATION },
            "state" to event.processingState, "outcome" to event.outcome, "attempt" to event.attemptCount
        )
    }

    companion object {
        const val MAX_ATTEMPTS = 5
        private val BACKOFF_MS = longArrayOf(30_000L, 2 * 60_000L, 10 * 60_000L, 60 * 60_000L, 6 * 60 * 60_000L)

        /** Delay before attempt number [attempt] + 1 (attempt counts the failures so far, from 1). */
        fun backoffMs(attempt: Int): Long = BACKOFF_MS[(attempt - 1).coerceIn(0, BACKOFF_MS.lastIndex)]
    }
}
