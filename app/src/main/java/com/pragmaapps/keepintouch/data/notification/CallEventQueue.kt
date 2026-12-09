package com.pragmaapps.keepintouch.data.notification

import android.service.notification.StatusBarNotification
import com.pragmaapps.keepintouch.data.diagnostics.Diag
import com.pragmaapps.keepintouch.data.diagnostics.DiagEvent
import com.pragmaapps.keepintouch.data.diagnostics.DiagStage
import com.pragmaapps.keepintouch.data.logging.AppLogger
import com.pragmaapps.keepintouch.domain.util.CallSession
import javax.inject.Inject
import javax.inject.Singleton

/** What Android told us, captured the moment it did - before any asynchronous work. */
sealed class QueuedEvent {
    abstract val receivedAtMs: Long
    abstract val receivedAtElapsedMs: Long
    abstract val queueId: String

    class Posted(
        val sbn: StatusBarNotification,
        override val receivedAtMs: Long,
        override val receivedAtElapsedMs: Long,
        override val queueId: String = Diag.newId()
    ) : QueuedEvent()

    class Removed(
        val sbn: StatusBarNotification,
        override val receivedAtMs: Long,
        override val receivedAtElapsedMs: Long,
        override val queueId: String = Diag.newId()
    ) : QueuedEvent()

    class SessionEnded(
        val session: CallSession,
        override val receivedAtMs: Long,
        override val receivedAtElapsedMs: Long,
        override val queueId: String = Diag.newId()
    ) : QueuedEvent()

    /**
     * The listener (re)connected: [activeKeys] are the notifications showing right now, so an open
     * episode whose notification is gone had its removal callback missed.
     */
    class Reconcile(
        val activeKeys: Set<String>?,
        override val receivedAtMs: Long,
        override val receivedAtElapsedMs: Long,
        override val queueId: String = Diag.newId()
    ) : QueuedEvent()

    val kind: String
        get() = when (this) {
            is Posted -> "posted"
            is Removed -> "removed"
            is SessionEnded -> "session_end"
            is Reconcile -> "reconcile"
        }
}

/**
 * The one ordered path from Android's callbacks into [CallEpisodeProcessor]: notification posted,
 * notification removed, call session ended and reconcile requests all go through a single queue and
 * are handled strictly in arrival order, so a removal can never overtake its own post. The queue is
 * owned by the application, not by the notification listener - when Android destroys or rebinds
 * the listener, events already queued are still processed.
 */
@Singleton
class CallEventQueue @Inject constructor(
    private val processor: CallEpisodeProcessor
) {
    private val queue = SerialEventQueue<QueuedEvent>()

    /** Never blocks. False means the queue was closed and the event was not accepted. */
    fun offer(event: QueuedEvent): Boolean {
        val accepted = queue.offer(event)
        Diag.log(
            DiagStage.QUEUE, if (accepted) DiagEvent.QUEUE_ENQUEUED else DiagEvent.QUEUE_REJECTED, event.queueId,
            "kind" to com.pragmaapps.keepintouch.data.diagnostics.Code(event.kind)
        )
        return accepted
    }

    /** Runs for the life of the process (started by KeepInTouchApplication). */
    suspend fun run() {
        queue.run(
            onError = { event, t ->
                AppLogger.e("CallEventQueue", "Handling a ${event.kind} event failed", t)
                Diag.log(DiagStage.QUEUE, DiagEvent.QUEUE_FAILED, event.queueId, "kind" to com.pragmaapps.keepintouch.data.diagnostics.Code(event.kind))
            }
        ) { event ->
            processor.handle(event)
            Diag.log(DiagStage.QUEUE, DiagEvent.QUEUE_PROCESSED, event.queueId, "kind" to com.pragmaapps.keepintouch.data.diagnostics.Code(event.kind))
        }
    }
}
