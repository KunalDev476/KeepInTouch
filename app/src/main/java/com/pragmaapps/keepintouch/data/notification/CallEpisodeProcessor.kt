package com.pragmaapps.keepintouch.data.notification

import com.pragmaapps.keepintouch.data.logging.EndReason
import com.pragmaapps.keepintouch.data.logging.CallSourceKind
import com.pragmaapps.keepintouch.data.logging.Breadcrumbs
import com.pragmaapps.keepintouch.data.logging.Breadcrumb
import android.content.Context
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import com.pragmaapps.keepintouch.data.logging.AppLogger
import com.pragmaapps.keepintouch.data.diagnostics.Anomaly
import com.pragmaapps.keepintouch.data.diagnostics.AnomalyReason
import com.pragmaapps.keepintouch.data.diagnostics.AnomalyReporter
import com.pragmaapps.keepintouch.data.diagnostics.CallDetectionState
import com.pragmaapps.keepintouch.data.diagnostics.Diag
import com.pragmaapps.keepintouch.data.diagnostics.DiagEvent
import com.pragmaapps.keepintouch.data.diagnostics.DiagStage
import com.pragmaapps.keepintouch.data.diagnostics.ProcessingStage
import com.pragmaapps.keepintouch.data.logging.CallNotificationPostedFailed
import com.pragmaapps.keepintouch.data.logging.CallNotificationRemovedFailed
import com.pragmaapps.keepintouch.data.logging.CallSessionEndFailed
import com.pragmaapps.keepintouch.data.logging.CrashReporter
import com.pragmaapps.keepintouch.data.prefs.DetectionPreferences
import com.pragmaapps.keepintouch.domain.model.CallEvent
import com.pragmaapps.keepintouch.domain.model.Direction
import com.pragmaapps.keepintouch.domain.repository.CallEventRepository
import com.pragmaapps.keepintouch.domain.model.CallOutcome
import com.pragmaapps.keepintouch.domain.model.ProcessingState
import com.pragmaapps.keepintouch.domain.util.CallSession
import com.pragmaapps.keepintouch.domain.util.CellularCallTiming
import com.pragmaapps.keepintouch.domain.util.DialerCallSignals
import com.pragmaapps.keepintouch.domain.util.POST_CALL_REPOST_WINDOW_MS
import com.pragmaapps.keepintouch.domain.util.QualifyingCallRule
import com.pragmaapps.keepintouch.domain.util.SESSION_POST_TIME_GRACE_MS
import com.pragmaapps.keepintouch.notification.isCellularDialerPackage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import com.pragmaapps.keepintouch.notification.WhatsAppCallListenerService
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "CallEpisodeProcessor"

/** Synthetic "packageName" tag for a call only the call state saw - no dialer notification ever named it. */
const val PHONE_STATE_SOURCE = "android.phonestate"

/** Synthetic "packageName" tag for a call named only by the call-screening backup (see CallScreeningBackupService). */
const val CALL_SCREENING_SOURCE = "android.callscreening"

private const val AWAITING_IDLE_MARKER = "REMOVED_AWAITING_IDLE"
private const val STATUS_CLEARED_MARKER = "STATUS_CLEARED_ANSWER"

/**
 * Rebuilds call "episodes" (WhatsApp and regular cellular calls alike) from raw
 * NotificationListenerService callbacks, grouping by notification key. Every public entry point is
 * wrapped so a single malformed/unexpected notification can never crash listener processing or
 * drop the episode silently.
 *
 * Timing comes from notifications. For dialer calls, [PhoneCallStateTracker] (READ_PHONE_STATE)
 * supplies the end (IDLE) and, for a call that never posts a chronometer notification, the answer
 * time too - see handleRemoved, handleSessionEnded and CellularCallTiming. Every entry point runs under one [mutex]: a
 * notification removal and the call-state IDLE for the same call arrive within milliseconds of
 * each other, and both read-modify-write the same row.
 */
@Singleton
class CallEpisodeProcessor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val callEventRepository: CallEventRepository,
    private val pipeline: CallEventPipeline,
    private val detectionPreferences: DetectionPreferences,
    private val phoneCallStateTracker: PhoneCallStateTracker,
    private val screenedCallStore: ScreenedCallStore,
    private val contactNameLookup: ContactNameLookup
) {
    private val mutex = Mutex()

    /** Dispatches one queued event. Called only by [CallEventQueue], one event at a time, in arrival order. */
    suspend fun handle(event: QueuedEvent) {
        when (event) {
            is QueuedEvent.Posted -> onPosted(event.sbn, event.receivedAtMs, event.receivedAtElapsedMs)
            is QueuedEvent.Removed -> onRemoved(event.sbn, event.receivedAtMs, event.receivedAtElapsedMs)
            is QueuedEvent.SessionEnded -> onCallSessionEnded(event.session)
            is QueuedEvent.Reconcile -> reconcile(event.activeKeys)
        }
    }

    suspend fun onPosted(
        sbn: StatusBarNotification,
        receivedAtMs: Long = System.currentTimeMillis(),
        receivedAtElapsedMs: Long = SystemClock.elapsedRealtime()
    ) {
        try {
            CallDetectionState.processingStage = ProcessingStage.EPISODE
            mutex.withLock { handlePosted(sbn, receivedAtElapsedMs) }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            AppLogger.e(TAG, "onPosted failed; episode processing continues for others", t)
            AnomalyReporter.report(Anomaly.STAGE_EXCEPTION, AnomalyReason.EXCEPTION_THROWN, ProcessingStage.EPISODE, cause = t)
            CrashReporter.report(CallNotificationPostedFailed(t))
        } finally {
            CallDetectionState.processingStage = ProcessingStage.IDLE
        }
    }

    suspend fun onRemoved(
        sbn: StatusBarNotification,
        receivedAtMs: Long = System.currentTimeMillis(),
        receivedAtElapsedMs: Long = SystemClock.elapsedRealtime()
    ) {
        try {
            CallDetectionState.processingStage = ProcessingStage.EPISODE
            mutex.withLock { handleRemoved(sbn, receivedAtMs, receivedAtElapsedMs) }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            AppLogger.e(TAG, "onRemoved failed", t)
            AnomalyReporter.report(Anomaly.STAGE_EXCEPTION, AnomalyReason.EXCEPTION_THROWN, ProcessingStage.EPISODE, cause = t)
            CrashReporter.report(CallNotificationRemovedFailed(t))
        } finally {
            CallDetectionState.processingStage = ProcessingStage.IDLE
        }
    }

    /** Called for every call-state session that ends (IDLE) - see PhoneCallStateTracker.sessions. */
    suspend fun onCallSessionEnded(session: CallSession) {
        try {
            CallDetectionState.processingStage = ProcessingStage.EPISODE
            mutex.withLock { handleSessionEnded(session) }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            AppLogger.e(TAG, "onCallSessionEnded failed", t)
            AnomalyReporter.report(Anomaly.STAGE_EXCEPTION, AnomalyReason.EXCEPTION_THROWN, ProcessingStage.EPISODE, cause = t)
            CrashReporter.report(CallSessionEndFailed(t))
        } finally {
            CallDetectionState.processingStage = ProcessingStage.IDLE
        }
    }

    /**
     * Closes episodes that lost their end signal (see [EpisodeReconciliation]). [activeKeys] are the
     * notifications showing right now when the listener reconnects, or null for the periodic check.
     */
    suspend fun reconcile(activeKeys: Set<String>?) {
        try {
            mutex.withLock {
                val now = System.currentTimeMillis()
                var closed = 0
                for (episode in callEventRepository.findOpenEpisodes()) {
                    val decision = EpisodeReconciliation.decide(
                        episode, now, activeKeys, phoneCallStateTracker.isCallActive, isCellularDialerPackage(episode.packageName)
                    )
                    val correlation = episode.episodeId.ifEmpty { Diag.NO_CORRELATION }
                    when (decision.action) {
                        EpisodeReconciliation.Action.KEEP -> Unit
                        EpisodeReconciliation.Action.REPORT_ONLY ->
                            AnomalyReporter.report(Anomaly.EPISODE_OPEN_TOO_LONG, AnomalyReason.OPEN_OVER_LIMIT, ProcessingStage.EPISODE, correlation)
                        EpisodeReconciliation.Action.CLOSE_INCOMPLETE -> {
                            closeIncomplete(episode, now, decision.why)
                            closed++
                        }
                    }
                }
                Diag.log(DiagStage.EPISODE, DiagEvent.EPISODE_RECONCILED, Diag.NO_CORRELATION, "closed" to closed, "had_active_list" to (activeKeys != null))
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            AppLogger.e(TAG, "reconcile failed", t)
            AnomalyReporter.report(Anomaly.STAGE_EXCEPTION, AnomalyReason.EXCEPTION_THROWN, ProcessingStage.EPISODE, cause = t)
        }
    }

    private suspend fun closeIncomplete(episode: CallEvent, now: Long, why: EpisodeReconciliation.Why) {
        if (episode.endTime != null) return
        val correlation = episode.episodeId.ifEmpty { Diag.NO_CORRELATION }
        if (why == EpisodeReconciliation.Why.ABANDONED) {
            AnomalyReporter.report(Anomaly.EPISODE_OPEN_TOO_LONG, AnomalyReason.OPEN_OVER_LIMIT, ProcessingStage.EPISODE, correlation)
        }
        callEventRepository.update(
            episode.copy(
                statesSeen = "${episode.statesSeen};RECONCILED_${why.name}",
                endTime = now,
                inferredDurationMs = null,
                qualified = false,
                processingState = ProcessingState.DISCARDED,
                outcome = CallOutcome.EPISODE_INCOMPLETE,
                stateUpdatedAt = now
            )
        )
        Diag.log(DiagStage.EPISODE, DiagEvent.EPISODE_RECONCILED, correlation, "why" to why, "connected" to episode.connected)
    }

    private suspend fun handlePosted(sbn: StatusBarNotification, elapsedNow: Long) {
        val parsed = CallNotificationExtras.parse(sbn)
        if (parsed.callType == null) {
            AppLogger.d(
                TAG,
                "Tracking call-shaped notification without android.callType from ${sbn.packageName} " +
                    "- falling back to showChronometer=${parsed.showChronometer}"
            )
        }

        val stateLabel = stateLabelFor(parsed.callType)
        val jsonEntry = CallNotificationExtras.toJson(sbn, parsed, elapsedNow)
        // Only ever returns an in-flight (unfinalized) episode for this key - notifKey can be
        // reused across separate, sequential calls (e.g. a missed call, then a later fresh ring),
        // so a previously-finalized row for the same key must never be merged into; it's history.
        var existing = callEventRepository.findByNotifKey(sbn.key)

        // A dialer re-posts its notification right after hang-up ("Call ended 00:20" - confirmed on
        // ColorOS's com.android.incallui), after handleSessionEnded already finalized the call.
        // That's the same call's leftover, not a new one - starting an episode for it would record
        // and match the call a second time.
        if (existing == null && isPostCallRepost(sbn)) {
            AppLogger.d(TAG, "Ignoring dialer re-post after its call ended")
            Diag.log(DiagStage.EPISODE, DiagEvent.EPISODE_DUPLICATE_IGNORED, Diag.NO_CORRELATION, "why_repost" to true)
            return
        }

        // Some sources (confirmed on a real device: com.android.incallui) reuse the exact same
        // notifKey across entirely separate, unrelated calls WITHOUT ever firing
        // onNotificationRemoved in between - observed two different callers, ~8 minutes apart,
        // sharing one key. A caller's identity can't change mid-call, so a known, resolved name
        // that doesn't match the in-flight episode's already-known name is a reliable "this is
        // actually a different call" signal - finalize the stale episode with whatever data it
        // has rather than silently merging two different people's calls into one row. The one
        // exception is the same call showing its caller as a number and then as a name (or back)
        // - see isSameCallerShownDifferently.
        if (existing != null && parsed.callerName != null &&
            existing.notificationName != DialerCallSignals.UNKNOWN_NAME && parsed.callerName != existing.notificationName &&
            !isSameCallerShownDifferently(existing, parsed.callerName)
        ) {
            AppLogger.d(TAG, "Notification key reused for a different caller - finalizing the stale episode instead of merging into it")
            finalizeEpisode(existing, System.currentTimeMillis(), elapsedNow, reason = "STALE_KEY_REUSE")
            existing = null
        }

        // An episode left waiting for the call-state fallback whose IDLE never arrived (tracking
        // stopped, process killed mid-call) must not absorb a later call that reuses its key - it
        // only merges with a post from the same, still-ongoing call (e.g. "Current call" posted
        // once the user leaves the full-screen call screen).
        if (existing != null && AWAITING_IDLE_MARKER in existing.statesSeen && !belongsToCurrentCall(existing)) {
            finalizeEpisode(existing, System.currentTimeMillis(), elapsedNow, reason = "STALE_AWAITING_IDLE")
            existing = null
        }

        val isGroupHitNow = parsed.groupCallCandidateHits.values.any { it }
        val avatarHashNow by lazy { AvatarHasher.hash(context, parsed.largeIcon ?: parsed.callerIcon) }
        // showChronometer, not android.callType, is the authoritative "connected" signal - it's
        // literally the flag that starts the live call-duration counter, so "true" means the call
        // is actually answered, not just attempted. Confirmed this distinction matters on a real
        // capture: for a WhatsApp OUTGOING call, android.callType flips to ONGOING(2) the moment
        // the *other* phone starts ringing - before anyone has answered - and only showChronometer
        // flips true once someone actually picks up. Treating callType==ONGOING alone as
        // "connected" (the old logic) would anchor the duration timer at ring-start, overcounting
        // by however long it rang. showChronometer isn't CallStyle-specific either - it's present
        // (and reliable) on every source captured so far, WhatsApp and cellular alike.
        val isOngoingNow = parsed.showChronometer

        // The same callback delivered twice (same state at the same post time) changes nothing.
        if (existing != null && "$stateLabel@post=${sbn.postTime}" in existing.statesSeen.split(';')) {
            Diag.log(DiagStage.EPISODE, DiagEvent.EPISODE_DUPLICATE_IGNORED, existing.episodeId.ifEmpty { Diag.NO_CORRELATION })
            return
        }

        if (existing == null) {
            val direction = computeDirection(Direction.UNKNOWN, parsed)
            val event = CallEvent(
                id = 0,
                packageName = sbn.packageName,
                notifKey = sbn.key,
                statesSeen = "$stateLabel@post=${sbn.postTime}",
                connected = isOngoingNow,
                isVideo = parsed.isVideo,
                isGroupCall = isGroupHitNow,
                direction = direction,
                notificationName = parsed.callerName ?: "(unknown)",
                postTime = sbn.postTime,
                ongoingWhen = if (isOngoingNow) parsed.notificationWhen else null,
                ongoingPostedElapsedRealtime = if (isOngoingNow) elapsedNow else null,
                endTime = null,
                inferredDurationMs = null,
                qualified = false,
                avatarHash = avatarHashNow,
                matchedScheduleId = null,
                matchConfidence = null,
                rawJson = CallNotificationExtras.mergeJsonArray(null, jsonEntry),
                episodeId = Diag.newId(),
                stateUpdatedAt = System.currentTimeMillis()
            )
            callEventRepository.upsert(event)
            Diag.log(
                DiagStage.EPISODE, DiagEvent.EPISODE_OPENED, event.episodeId,
                "source" to CallSourceKind.of(sbn.packageName, isCellularDialerPackage(sbn.packageName)),
                "direction" to direction, "connected" to isOngoingNow,
                "session" to com.pragmaapps.keepintouch.data.diagnostics.Code(phoneCallStateTracker.currentSessionCorrelationId)
            )
        } else {
            val direction = computeDirection(existing.direction, parsed)
            // An outgoing dialer call that never shows a chronometer: its status text clearing
            // after "Calling"/"Waiting…" is the only sign of answer (see DialerCallSignals). Timed
            // from now to the call state's IDLE in handleSessionEnded.
            val answeredByStatus = !existing.connected && !isOngoingNow &&
                direction == Direction.OUTGOING &&
                isCellularDialerPackage(sbn.packageName) &&
                phoneCallStateTracker.isTracking && phoneCallStateTracker.isCallActive &&
                DialerCallSignals.isOutgoingAnswerTransition(CallNotificationExtras.lastStatusText(existing.rawJson), parsed.statusText)
            if (answeredByStatus) {
                AppLogger.d(TAG, "Outgoing dialer call answered - status text cleared")
            }
            val updated = existing.copy(
                statesSeen = "${existing.statesSeen};$stateLabel@post=${sbn.postTime}" +
                    if (answeredByStatus) ";$STATUS_CLEARED_MARKER" else "",
                connected = existing.connected || isOngoingNow || answeredByStatus,
                isVideo = existing.isVideo || parsed.isVideo,
                isGroupCall = existing.isGroupCall || isGroupHitNow,
                direction = direction,
                notificationName = DialerCallSignals.preferredName(existing.notificationName, parsed.callerName),
                ongoingWhen = existing.ongoingWhen ?: when {
                    isOngoingNow -> parsed.notificationWhen
                    answeredByStatus -> System.currentTimeMillis()
                    else -> null
                },
                ongoingPostedElapsedRealtime = existing.ongoingPostedElapsedRealtime
                    ?: if (isOngoingNow || answeredByStatus) elapsedNow else null,
                avatarHash = existing.avatarHash ?: avatarHashNow,
                rawJson = CallNotificationExtras.mergeJsonArray(existing.rawJson, jsonEntry)
            )
            callEventRepository.update(updated)
            Diag.log(
                DiagStage.EPISODE, DiagEvent.EPISODE_UPDATED, existing.episodeId.ifEmpty { Diag.NO_CORRELATION },
                "direction" to direction, "connected" to updated.connected
            )
        }
    }

    private suspend fun handleRemoved(sbn: StatusBarNotification, receivedAtMs: Long, receivedAtElapsedMs: Long) {
        val existing = callEventRepository.findByNotifKey(sbn.key) ?: run {
            AppLogger.d(TAG, "onNotificationRemoved for a notification with no open episode")
            Diag.log(DiagStage.EPISODE, DiagEvent.EPISODE_UNKNOWN_REMOVAL, Diag.NO_CORRELATION)
            return
        }
        if (existing.endTime != null) { // already finalized (duplicate removal callback)
            Diag.log(DiagStage.EPISODE, DiagEvent.EPISODE_DUPLICATE_IGNORED, existing.episodeId.ifEmpty { Diag.NO_CORRELATION }, "why_removal" to true)
            return
        }

        // Fallback for one case only: a dialer call answered and kept on the full-screen call
        // screen. There (confirmed on a real device: ColorOS's com.android.incallui) the ringing
        // notification is removed at ANSWER and no "Current call" notification with a chronometer
        // is ever posted, so this removal isn't the end of the call and nothing here says when it
        // will end. The removal even lands ~50ms before the call state goes OFFHOOK, so nothing can
        // be decided yet: wait for the call state's IDLE (handleSessionEnded) instead.
        //
        // Everything else stays notification-only: WhatsApp, a dialer call whose notification
        // already showed a chronometer (connected), and any removal once the phone is idle again.
        if (isAwaitingCallStateFallback(existing)) {
            if (AWAITING_IDLE_MARKER !in existing.statesSeen) {
                callEventRepository.update(
                    existing.copy(statesSeen = "${existing.statesSeen};$AWAITING_IDLE_MARKER@elapsed=$receivedAtElapsedMs")
                )
            }
            AppLogger.d(TAG, "Dialer notification removed mid-call; waiting for call-state IDLE")
            return
        }
        finalizeEpisode(existing, receivedAtMs, receivedAtElapsedMs, reason = "REMOVED")
    }

    private fun belongsToCurrentCall(episode: CallEvent): Boolean =
        phoneCallStateTracker.currentSessionStartedAtMs?.let { episode.postTime >= it - SESSION_POST_TIME_GRACE_MS } ?: false

    /**
     * The number <-> name flip only counts as the same caller within one call session (or when the
     * call state isn't tracked, so there's nothing to tell sessions apart) - a key reused by a
     * later call from someone else must still split off.
     */
    private fun isSameCallerShownDifferently(existing: CallEvent, callerName: String): Boolean =
        DialerCallSignals.isNumberNameVariant(existing.notificationName, callerName) &&
            (!phoneCallStateTracker.isTracking || belongsToCurrentCall(existing))

    private suspend fun isPostCallRepost(sbn: StatusBarNotification): Boolean {
        if (!isCellularDialerPackage(sbn.packageName)) return false
        if (!phoneCallStateTracker.isTracking || phoneCallStateTracker.isCallActive) return false
        val endTime = callEventRepository.findLatestFinalizedByNotifKey(sbn.key)?.endTime ?: return false
        return System.currentTimeMillis() - endTime in 0..POST_CALL_REPOST_WINDOW_MS
    }

    /**
     * A dialer notification removed mid-call isn't the end of the call (see handleRemoved) - with
     * no chronometer it's the ringing notification removed at answer, and even a connected
     * episode is better ended by the call state's IDLE than by whenever the notification goes away.
     */
    private fun isAwaitingCallStateFallback(existing: CallEvent): Boolean =
        isCellularDialerPackage(existing.packageName) &&
            phoneCallStateTracker.isTracking &&
            phoneCallStateTracker.isCallActive

    /**
     * Finalizes every still-open dialer episode of this call at IDLE - the moment the call actually
     * ended - whether or not its notification is still showing (an answered incoming call's
     * notification can stay up until after hang-up; confirmed on ColorOS). An episode the
     * notifications already timed (chronometer, or an outgoing call's status text clearing) ends
     * at IDLE with that timing; any other one gets its timing from the call state.
     */
    private suspend fun handleSessionEnded(session: CallSession) {
        val sessionDialerEpisodes = callEventRepository.findPostedBetween(session.startedAtMs - SESSION_POST_TIME_GRACE_MS, session.idleAtMs)
            .filter { isCellularDialerPackage(it.packageName) && session.covers(it.postTime) }
        if (sessionDialerEpisodes.isEmpty()) {
            checkListenerSilence(session)
            recordUnnamedCall(session)
            verifyPersisted(session)
            return
        }
        // If some notification for this call did show a chronometer (e.g. the in-call UI used a
        // separate key for "Current call"), the notifications already timed it - the fallback
        // would only double-count the same call.
        val notificationsTimedIt = sessionDialerEpisodes.any { it.connected }
        val idleElapsed = SystemClock.elapsedRealtime() - (System.currentTimeMillis() - session.idleAtMs).coerceAtLeast(0)
        sessionDialerEpisodes
            .filter { it.endTime == null }
            .map { if (session.beganRinging) it.copy(direction = Direction.INCOMING) else it }
            .forEach { episode ->
                if (episode.connected || notificationsTimedIt) {
                    finalizeEpisode(episode, session.idleAtMs, idleElapsed, reason = "PHONE_IDLE")
                } else {
                    finalizeWithSession(episode, session, reason = "PHONE_IDLE_FALLBACK")
                }
            }
    }

    /**
     * An answered call the phone reported, while the listener claims to be connected, yet no call
     * notification callback of any dialer or WhatsApp kind arrived around it: Android never
     * delivered one (or the listener is silently unbound). Journaled and rate-limit reported.
     */
    private fun checkListenerSilence(session: CallSession) {
        if (CellularCallTiming.offhookDurationMs(session) == null) return
        if (!WhatsAppCallListenerService.isConnected) return
        if (CallDetectionState.lastRelevantCallbackAtMs >= session.startedAtMs - SESSION_POST_TIME_GRACE_MS) return
        AnomalyReporter.report(Anomaly.LISTENER_SILENT_DURING_CALL, AnomalyReason.NO_CALLBACKS_SEEN, ProcessingStage.EPISODE, phoneCallStateTracker.currentSessionCorrelationId)
    }

    /** A call long enough to qualify must leave a saved event behind - if nothing was persisted, say so. */
    private suspend fun verifyPersisted(session: CallSession) {
        val offhook = CellularCallTiming.offhookDurationMs(session) ?: return
        if (offhook < detectionPreferences.settings.value.minDurationMs) return
        val persisted = callEventRepository.findPostedBetween(session.startedAtMs - SESSION_POST_TIME_GRACE_MS, session.idleAtMs)
        if (persisted.isEmpty()) {
            AnomalyReporter.report(Anomaly.NO_EVENT_PERSISTED, AnomalyReason.NOTHING_PERSISTED, ProcessingStage.EPISODE)
        }
    }

    /** Finalizes a dialer episode with its call-state session supplying the timing. */
    private suspend fun finalizeWithSession(existing: CallEvent, session: CallSession, reason: String) {
        val timing = CellularCallTiming.compute(session)
        finalize(
            existing = existing.copy(
                connected = timing.connected,
                ongoingWhen = timing.startMs,
                rawJson = CallNotificationExtras.mergeJsonArray(existing.rawJson, sessionJson(session))
            ),
            endTime = timing.endMs,
            inferredDuration = timing.durationMs,
            stateTrace = "${phoneStateTrace(session)};$reason",
            reason = reason
        )
    }

    /**
     * A call the call state saw end with no dialer notification ever posted for it - typically an
     * outgoing call that stayed on the full-screen call screen until hang-up. If the call-screening
     * backup saw the call start, its number names the call, and it's finalized like any other
     * call (qualified by the same duration rule, matched by number). Otherwise there's no name to
     * match, so it's recorded but never qualified, never matched.
     */
    private suspend fun recordUnnamedCall(session: CallSession) {
        if (CellularCallTiming.offhookDurationMs(session) == null) return // rang and stopped - nothing worth recording
        val screened = screenedCallStore.findBetween(session.startedAtMs, session.idleAtMs)
        if (screened != null) {
            recordScreenedCall(session, screened)
            return
        }
        val offhookDuration = CellularCallTiming.offhookDurationMs(session) ?: return // rang and stopped - nothing worth recording
        val event = CallEvent(
            id = 0,
            packageName = PHONE_STATE_SOURCE,
            notifKey = "phonestate:${session.startedAtMs}",
            statesSeen = "${phoneStateTrace(session)};PHONE_STATE_ONLY(no call notification - caller unknown)",
            connected = true,
            isVideo = false,
            isGroupCall = false,
            direction = Direction.UNKNOWN,
            notificationName = "(unknown)",
            postTime = session.startedAtMs,
            ongoingWhen = session.offhookAtMs,
            ongoingPostedElapsedRealtime = null,
            endTime = session.idleAtMs,
            inferredDurationMs = offhookDuration,
            qualified = false,
            avatarHash = null,
            matchedScheduleId = null,
            matchConfidence = null,
            rawJson = CallNotificationExtras.mergeJsonArray(null, sessionJson(session)),
            processingState = ProcessingState.DISCARDED,
            outcome = CallOutcome.IDENTITY_UNAVAILABLE,
            episodeId = Diag.newId(),
            stateUpdatedAt = System.currentTimeMillis()
        )
        callEventRepository.upsert(event)
        Breadcrumbs.log(
            Breadcrumb.CALL_EPISODE_ENDED,
            "source" to CallSourceKind.PHONE_STATE,
            "reason" to EndReason.OTHER,
            "duration_s" to offhookDuration / 1000,
            "qualified" to false,
            "named" to false
        )
        AppLogger.i(TAG, "Call seen only via call state (no notification): offhook duration=${offhookDuration}ms - recorded for diagnostics only")
        Diag.log(DiagStage.EPISODE, DiagEvent.EPISODE_FINALIZED, event.episodeId, "source" to CallSourceKind.PHONE_STATE, "named" to false)
    }

    /** A notification-less call named by the call-screening backup and timed by the call state. */
    private suspend fun recordScreenedCall(session: CallSession, screened: ScreenedCall) {
        val timing = CellularCallTiming.compute(session)
        val direction = when {
            screened.direction != Direction.UNKNOWN -> screened.direction
            session.beganRinging -> Direction.INCOMING
            else -> Direction.OUTGOING
        }
        val draft = CallEvent(
            id = 0,
            packageName = CALL_SCREENING_SOURCE,
            notifKey = "callscreening:${session.startedAtMs}",
            statesSeen = "SCREENED_${screened.direction}@${screened.atMs}",
            connected = timing.connected,
            isVideo = false,
            isGroupCall = false,
            direction = direction,
            notificationName = contactNameLookup.displayNameFor(screened.number) ?: screened.number,
            postTime = session.startedAtMs,
            ongoingWhen = timing.startMs,
            ongoingPostedElapsedRealtime = null,
            endTime = null,
            inferredDurationMs = null,
            qualified = false,
            avatarHash = null,
            matchedScheduleId = null,
            matchConfidence = null,
            rawJson = CallNotificationExtras.mergeJsonArray(
                CallNotificationExtras.mergeJsonArray(null, screenedJson(screened)),
                sessionJson(session)
            ),
            episodeId = Diag.newId(),
            stateUpdatedAt = System.currentTimeMillis()
        )
        val id = callEventRepository.upsert(draft)
        AppLogger.i(TAG, "Call seen via call state with no notification - named by call screening")
        finalize(
            existing = draft.copy(id = id),
            endTime = timing.endMs,
            inferredDuration = timing.durationMs,
            stateTrace = "${phoneStateTrace(session)};CALL_SCREENING_FALLBACK",
            reason = "CALL_SCREENING_FALLBACK"
        )
    }

    /**
     * Fills in what a dialer episode's notifications left out - the caller's number, and the
     * direction if it's still unknown - from a call the screening backup saw start around the same
     * time. Never replaces anything the notification did provide; anything that isn't a dialer
     * call (WhatsApp etc.) is never screened, so it's left alone.
     */
    private fun withScreenedDetails(event: CallEvent, endTime: Long): CallEvent {
        if (!isCellularDialerPackage(event.packageName)) return event
        if (CallNotificationExtras.lastCallerNumber(event.rawJson) != null && event.direction != Direction.UNKNOWN) return event
        val screened = screenedCallStore.findBetween(event.postTime, endTime) ?: return event
        var enriched = event
        if (CallNotificationExtras.lastCallerNumber(event.rawJson) == null) {
            enriched = enriched.copy(
                rawJson = CallNotificationExtras.mergeJsonArray(enriched.rawJson, screenedJson(screened)),
                statesSeen = "${enriched.statesSeen};SCREENED_NUMBER_ADDED"
            )
        }
        if (enriched.direction == Direction.UNKNOWN && screened.direction != Direction.UNKNOWN) {
            enriched = enriched.copy(direction = screened.direction)
        }
        return enriched
    }

    private fun screenedJson(screened: ScreenedCall): JSONObject = JSONObject().apply {
        put("source", CALL_SCREENING_SOURCE)
        put("callerNumber", screened.number)
        put("screenedDirection", screened.direction.name)
        put("screenedAt", screened.atMs)
    }

    private fun phoneStateTrace(session: CallSession): String =
        "PHONE_RINGING@${session.ringingAtMs};PHONE_OFFHOOK@${session.offhookAtMs};PHONE_IDLE@${session.idleAtMs}"

    private fun sessionJson(session: CallSession): JSONObject = JSONObject().apply {
        put("source", PHONE_STATE_SOURCE)
        put("sessionStartedAt", session.startedAtMs)
        put("ringingAt", session.ringingAtMs)
        put("offhookAt", session.offhookAtMs)
        put("idleAt", session.idleAtMs)
    }

    /** Shared by a real onNotificationRemoved callback and the stale-key-reuse override above. */
    private suspend fun finalizeEpisode(existing: CallEvent, endTime: Long, elapsedNow: Long, reason: String) {
        finalize(
            existing = existing,
            endTime = endTime,
            inferredDuration = computeDurationMs(existing, endTime, elapsedNow),
            stateTrace = "$reason@elapsed=$elapsedNow",
            reason = reason
        )
    }

    private suspend fun finalize(existing: CallEvent, endTime: Long, inferredDuration: Long?, stateTrace: String, reason: String) {
        val enriched = withScreenedDetails(existing, endTime)
        val qualified = QualifyingCallRule.isQualified(
            QualifyingCallRule.Signals(
                connected = enriched.connected,
                direction = enriched.direction,
                isGroupCall = enriched.isGroupCall,
                isVideo = enriched.isVideo,
                inferredDurationMs = inferredDuration
            ),
            detectionPreferences.settings.value
        )

        val finalized = enriched.copy(
            episodeId = enriched.episodeId.ifEmpty { Diag.newId() },
            statesSeen = "${enriched.statesSeen};$stateTrace",
            endTime = endTime,
            inferredDurationMs = inferredDuration,
            qualified = qualified
        )
        Breadcrumbs.log(
            Breadcrumb.CALL_EPISODE_ENDED,
            "source" to CallSourceKind.of(finalized.packageName, isCellularDialerPackage(finalized.packageName)),
            "reason" to EndReason.of(reason),
            "direction" to finalized.direction,
            "connected" to finalized.connected,
            "duration_s" to inferredDuration?.div(1000),
            "qualified" to qualified,
            "named" to (finalized.notificationName != DialerCallSignals.UNKNOWN_NAME)
        )
        Diag.log(
            DiagStage.EPISODE, DiagEvent.EPISODE_FINALIZED, finalized.episodeId.ifEmpty { Diag.NO_CORRELATION },
            "source" to CallSourceKind.of(finalized.packageName, isCellularDialerPackage(finalized.packageName)),
            "reason" to EndReason.of(reason), "direction" to finalized.direction, "connected" to finalized.connected,
            "duration_s" to inferredDuration?.div(1000), "qualified" to qualified
        )
        AppLogger.i(
            TAG,
            "Call finalized ($reason) from ${finalized.packageName}, direction=${finalized.direction}, " +
                "durationMs=$inferredDuration, qualified=$qualified"
        )
        // Marked IN_PROGRESS before any downstream work, and only terminal once it succeeded.
        CallDetectionState.processingStage = ProcessingStage.FINALIZE
        pipeline.process(finalized)
    }

    private fun computeDurationMs(event: CallEvent, endTime: Long, endElapsed: Long): Long? {
        val ongoingWhen = event.ongoingWhen
        if (ongoingWhen != null) {
            return (endTime - ongoingWhen).coerceAtLeast(0)
        }
        val ongoingElapsed = event.ongoingPostedElapsedRealtime
        if (ongoingElapsed != null) {
            return (endElapsed - ongoingElapsed).coerceAtLeast(0)
        }
        return null // never reached ONGOING - no basis for a duration, so it cannot qualify.
    }

    /**
     * Prefers the documented android.callType extra. When that's absent (e.g. com.android.incallui),
     * falls back to two signals, checked in order:
     *  1. actionCount - structural, locale-independent: a ringing call conventionally offers two
     *     actions (Answer + Decline), a connected/dialing one offers one (Hang up). This is the
     *     primary fallback specifically so direction doesn't depend on guessing an exact English
     *     string that may not exist on other OEMs/locales.
     *  2. statusText - free text, confirmed only against one English-locale capture ("Incoming
     *     call" / "Current call"), kept as a secondary cue for whichever case actionCount can't
     *     distinguish (e.g. it's already >=2 actions but doesn't scream "ringing").
     * A miss on both just leaves direction UNKNOWN (never qualifies) - it can't cause a false
     * qualification either way.
     */
    private fun computeDirection(previous: Direction, parsed: CallNotificationExtras.Parsed): Direction {
        if (previous != Direction.UNKNOWN) return previous
        parsed.callType?.let {
            return when (it) {
                CALL_TYPE_INCOMING -> Direction.INCOMING
                // ONGOING observed with NO prior state at all for this key: tentatively OUTGOING.
                CALL_TYPE_ONGOING -> Direction.OUTGOING
                else -> Direction.UNKNOWN
            }
        }

        // The call state saw this call ring first - incoming, whatever the notification looks like
        // (confirmed on ColorOS: an incoming call's notification showed only "India" as its text).
        if (phoneCallStateTracker.currentSessionBeganRinging) return Direction.INCOMING

        val text = parsed.statusText?.lowercase()
        val looksLikeRinging = parsed.actionCount >= 2 || text?.contains("incoming") == true
        if (looksLikeRinging) return Direction.INCOMING

        // Not ringing (fewer than two actions, and the text doesn't say "incoming" either) with
        // no prior state at all for this key: a call already past the ringing stage that was
        // never seen ringing has to have been placed by the user - tentatively OUTGOING, whether
        // or not the text happens to confirm it ("outgoing"/"current"/"dialing"/"calling").
        return Direction.OUTGOING
    }

    private fun stateLabelFor(callType: Int?): String = when (callType) {
        CALL_TYPE_INCOMING -> "INCOMING"
        CALL_TYPE_ONGOING -> "ONGOING"
        CALL_TYPE_SCREENING -> "SCREENING"
        null -> "UNKNOWN(no android.callType extra)"
        else -> "UNKNOWN($callType)"
    }

    companion object {
        const val CALL_TYPE_INCOMING = 1
        const val CALL_TYPE_ONGOING = 2
        const val CALL_TYPE_SCREENING = 3
    }
}
