package com.pragmaapps.keepintouch.data.notification

import com.pragmaapps.keepintouch.data.diagnostics.Anomaly
import com.pragmaapps.keepintouch.data.diagnostics.AnomalyReason
import com.pragmaapps.keepintouch.data.diagnostics.AnomalyReporter
import com.pragmaapps.keepintouch.data.diagnostics.Diag
import com.pragmaapps.keepintouch.data.diagnostics.DiagEvent
import com.pragmaapps.keepintouch.data.diagnostics.DiagStage
import com.pragmaapps.keepintouch.data.diagnostics.ProcessingStage
import com.pragmaapps.keepintouch.domain.model.ProcessingState
import com.pragmaapps.keepintouch.domain.repository.CallEventRepository
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Picks up call events whose downstream processing never finished: IN_PROGRESS rows left by a
 * process that died mid-way, and RETRY_REQUIRED rows whose backoff has elapsed. Runs once at
 * application start (before the live queue starts, so nothing is in flight) and periodically
 * while the process is alive. Every retry goes through [CallEventPipeline], which bounds the
 * attempts; this class only decides which events are due.
 */
@Singleton
class CallEventRecovery @Inject constructor(
    private val callEventRepository: CallEventRepository,
    private val pipeline: CallEventPipeline
) {
    /** Replaced in tests. */
    internal var clock: () -> Long = System::currentTimeMillis

    data class Report(val retried: Int, val stuck: Int)

    /** [atStartup]: every unfinished in-progress row is stuck by definition - the process that owned it is gone. */
    suspend fun recover(atStartup: Boolean): Report {
        val pending = callEventRepository.findByProcessingStates(
            listOf(ProcessingState.IN_PROGRESS, ProcessingState.IDENTITY_RESOLVED, ProcessingState.MATCHED, ProcessingState.RETRY_REQUIRED)
        )
        val now = clock()
        var retried = 0
        var stuck = 0
        for (event in pending) {
            val due = when (event.processingState) {
                ProcessingState.RETRY_REQUIRED -> (event.nextAttemptAt ?: 0L) <= now
                else -> atStartup || now - event.stateUpdatedAt >= STUCK_AFTER_MS
            }
            if (!due) continue
            if (event.processingState != ProcessingState.RETRY_REQUIRED) {
                stuck++
                AnomalyReporter.report(
                    Anomaly.STUCK_IN_PROGRESS, AnomalyReason.IN_PROGRESS_OVER_LIMIT, ProcessingStage.RECOVERY,
                    event.episodeId.ifEmpty { Diag.NO_CORRELATION }
                )
            }
            try {
                pipeline.retry(event)
                retried++
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                // The pipeline already recorded what it could; the row stays retryable until its attempts run out.
                AnomalyReporter.report(
                    Anomaly.STAGE_EXCEPTION, AnomalyReason.EXCEPTION_THROWN, ProcessingStage.RECOVERY,
                    event.episodeId.ifEmpty { Diag.NO_CORRELATION }, t
                )
            }
        }
        Diag.log(DiagStage.RECOVERY, DiagEvent.RECOVERY_RUN, Diag.NO_CORRELATION, "pending" to pending.size, "retried" to retried, "stuck" to stuck, "startup" to atStartup)
        return Report(retried, stuck)
    }

    companion object {
        /** An in-progress event untouched for this long, in a live process, is stuck. */
        const val STUCK_AFTER_MS = 2 * 60 * 1000L
    }
}
