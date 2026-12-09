package com.pragmaapps.keepintouch.data.notification

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel

/**
 * An unbounded, single-consumer queue: events are handled one at a time, in exactly the order they
 * were offered. [offer] never blocks and never suspends, so it is safe to call from an Android
 * system callback (a notification listener's onNotificationPosted, a telephony callback) - the
 * actual work happens later in [run]. One failing event is reported to [onError] and the queue
 * moves on; only cancellation or [close] stops it.
 */
class SerialEventQueue<E : Any> {
    private val channel = Channel<E>(Channel.UNLIMITED)

    /** False only if the queue has been closed. */
    fun offer(event: E): Boolean = channel.trySend(event).isSuccess

    fun close() {
        channel.close()
    }

    /** Handles events until the queue is closed (returns) or the caller is cancelled (rethrows). */
    suspend fun run(onError: (E, Throwable) -> Unit = { _, _ -> }, handle: suspend (E) -> Unit) {
        for (event in channel) {
            try {
                handle(event)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                onError(event, t)
            }
        }
    }
}
