package com.pragmaapps.keepintouch.data.notification

import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import com.pragmaapps.keepintouch.data.diagnostics.Anomaly
import com.pragmaapps.keepintouch.data.diagnostics.AnomalyReason
import com.pragmaapps.keepintouch.data.diagnostics.AnomalyReporter
import com.pragmaapps.keepintouch.data.diagnostics.CallDetectionState
import com.pragmaapps.keepintouch.data.diagnostics.Diag
import com.pragmaapps.keepintouch.data.diagnostics.DiagEvent
import com.pragmaapps.keepintouch.data.diagnostics.DiagStage
import com.pragmaapps.keepintouch.data.diagnostics.ProcessingStage
import com.pragmaapps.keepintouch.data.diagnostics.TrackerState
import com.pragmaapps.keepintouch.data.logging.AppLogger
import com.pragmaapps.keepintouch.data.logging.CrashReporter
import com.pragmaapps.keepintouch.data.logging.PhoneStateTrackingFailed
import com.pragmaapps.keepintouch.domain.util.CallSession
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "PhoneCallState"

/** Who asked for registration, and why - recorded with every attempt. */
enum class TrackerOwner { APPLICATION, ACTIVITY, LISTENER, SCREENING, SUBSCRIPTION_CHANGE, RETRY, TEST }

enum class TrackerReason {
    PROCESS_START, ACTIVITY_RESUME, LISTENER_CONNECTED, SCREENED_CALL, SUBSCRIPTIONS_CHANGED,
    PERMISSION_GRANTED, PERMISSION_REVOKED, RETRY_FAILED_SUBSCRIPTION, TEST
}

/**
 * Tracks the telephony call state (RINGING / OFFHOOK / IDLE) via READ_PHONE_STATE, purely as a
 * duration fallback for one case: a dialer call kept on the full-screen call screen, whose
 * notifications never say when it was answered or ended (see CallEpisodeProcessor.handleRemoved).
 * Never sees a phone number: the call-state API doesn't expose one.
 *
 * OWNERSHIP. [KeepInTouchApplication] is the one owner: it registers at process start and nothing
 * ever unregisters on a lifecycle event of the notification listener, an Activity or a service.
 * Those components only call [ensureRegistered] - idempotent and safe from any thread - to cover
 * the cases where registration could not happen earlier (READ_PHONE_STATE granted later, a
 * subscription that failed, a SIM inserted). [unregister] exists for the one real end-of-life
 * case, the permission being revoked, and it records an anomaly if a call was active.
 *
 * PER-SUBSCRIPTION. One callback per active SIM subscription, each registered, failed and retried
 * on its own: a failure on one SIM never touches another SIM's working registration. The per-SIM
 * states fold into one aggregate; a [CallSession] is emitted on [sessions] each time it returns to IDLE.
 *
 * SUBSCRIPTION CHANGES (SIM / eSIM inserted or removed, list empty at boot). The gateway's
 * subscription listener triggers [refreshSubscriptions], which adds callbacks only for new
 * subscriptions and removes only obsolete ones. A subscription that disappears during a call has
 * its state dropped and the aggregate recomputed, so a vanished SIM can never pin the call as
 * active forever; subscriptions that remain are untouched, so an active session carries on.
 *
 * Every framework call is wrapped - a misbehaving OEM telephony implementation must never take
 * the app down.
 */
@Singleton
class PhoneCallStateTracker internal constructor(
    private val gateway: TelephonyGateway,
    private val clock: () -> Long
) {
    @Inject
    constructor(gateway: TelephonyGateway) : this(gateway, System::currentTimeMillis)

    private val sessionChannel = Channel<CallSession>(Channel.UNLIMITED)

    /** Ended call sessions, each delivered exactly once to the single collector (KeepInTouchApplication). Never dropped. */
    val sessions: Flow<CallSession> = sessionChannel.receiveAsFlow()

    private val registrations = LinkedHashMap<Int, TelephonyRegistration>()
    private var subscriptionObserver: TelephonyRegistration? = null
    private val stateBySubscription = HashMap<Int, Int>()
    private var aggregateState = TelephonyManager.CALL_STATE_IDLE
    private var observingSubscriptions = false

    private var sessionStartedAtMs: Long? = null
    private var ringingAtMs: Long? = null
    private var offhookAtMs: Long? = null
    private var sessionCorrelationId: String = Diag.NO_CORRELATION

    /** True while at least one call-state callback is registered - only then can a dialer episode wait for IDLE. */
    val isTracking: Boolean
        get() = synchronized(this) { registrations.isNotEmpty() }

    /** When the current (not yet IDLE) call session started, or null while the phone is idle. */
    val currentSessionStartedAtMs: Long?
        get() = synchronized(this) { sessionStartedAtMs }

    /** True when the current (not yet IDLE) call session started by ringing - an incoming call. */
    val currentSessionBeganRinging: Boolean
        get() = synchronized(this) {
            val ringing = ringingAtMs
            val offhook = offhookAtMs
            ringing != null && (offhook == null || ringing <= offhook)
        }

    /** True while any call is ringing or in progress. */
    val isCallActive: Boolean
        get() = synchronized(this) { aggregateState != TelephonyManager.CALL_STATE_IDLE }

    /** Subscription ids that currently have a live callback. */
    val registeredSubscriptionIds: Set<Int>
        get() = synchronized(this) { registrations.keys.toSet() }

    fun isPermissionGranted(): Boolean = try {
        gateway.hasPermission()
    } catch (t: Throwable) {
        false
    }

    /**
     * Makes sure every active subscription has a callback. Idempotent: calling it again changes
     * nothing that already works. The initiating component and reason are recorded every time.
     */
    fun ensureRegistered(owner: TrackerOwner, reason: TrackerReason) {
        try {
            Diag.log(DiagStage.TRACKER, DiagEvent.TRACKER_REGISTER_ATTEMPT, Diag.NO_CORRELATION, "owner" to owner, "reason" to reason)
            refreshSubscriptions(owner)
        } catch (t: Throwable) {
            AppLogger.e(TAG, "Failed to register call-state tracking - dialer call durations fall back to notifications only", t)
            CallDetectionState.trackerState = TrackerState.FAILED
            CrashReporter.report(PhoneStateTrackingFailed("register", t))
        }
    }

    @Synchronized
    private fun refreshSubscriptions(owner: TrackerOwner) {
        if (!isPermissionGranted()) {
            CallDetectionState.trackerState = if (registrations.isEmpty()) TrackerState.PERMISSION_MISSING else CallDetectionState.trackerState
            Diag.log(DiagStage.TRACKER, DiagEvent.TRACKER_REGISTER_SKIPPED, Diag.NO_CORRELATION, "owner" to owner, "why_permission_missing" to true)
            return
        }
        observeSubscriptionChangesOnce()

        val wanted: Set<Int> = try {
            gateway.activeSubscriptionIds().toSet().ifEmpty { setOf(SubscriptionManager.INVALID_SUBSCRIPTION_ID) }
        } catch (t: Throwable) {
            // Can't read the list: keep what already works, and make sure at least the default registration exists.
            Diag.log(DiagStage.SUBSCRIPTION, DiagEvent.TRACKER_SUB_FAILED, Diag.NO_CORRELATION, "stage_list" to true)
            CrashReporter.report(PhoneStateTrackingFailed("subscription_list", t))
            if (registrations.isEmpty()) setOf(SubscriptionManager.INVALID_SUBSCRIPTION_ID) else registrations.keys.toSet()
        }

        // Obsolete callbacks go; valid ones stay untouched.
        (registrations.keys - wanted).forEach { removeSubscription(it) }

        val failed = mutableSetOf<Int>()
        (wanted - registrations.keys).forEach { subId ->
            try {
                registrations[subId] = gateway.registerCallState(subId) { state -> onSubscriptionState(subId, state) }
                Diag.log(DiagStage.SUBSCRIPTION, DiagEvent.TRACKER_SUB_REGISTERED, Diag.NO_CORRELATION, "sub" to subId, "owner" to owner)
            } catch (t: Throwable) {
                failed += subId
                AppLogger.e(TAG, "Failed to register call-state callback for subscription $subId", t)
                Diag.log(DiagStage.SUBSCRIPTION, DiagEvent.TRACKER_SUB_FAILED, Diag.NO_CORRELATION, "sub" to subId, "owner" to owner)
                CrashReporter.report(PhoneStateTrackingFailed("register_subscription", t))
            }
        }
        CallDetectionState.trackerState = when {
            registrations.isEmpty() -> TrackerState.FAILED
            failed.isNotEmpty() -> TrackerState.PARTIAL
            else -> TrackerState.REGISTERED
        }
        Diag.log(
            DiagStage.TRACKER, DiagEvent.TRACKER_REGISTER_DONE, Diag.NO_CORRELATION,
            "registered" to registrations.size, "failed" to failed.size, "owner" to owner
        )
    }

    private fun observeSubscriptionChangesOnce() {
        if (subscriptionObserver != null || observingSubscriptions) return
        observingSubscriptions = true // a gateway may call back synchronously while registering
        subscriptionObserver = try {
            gateway.observeSubscriptionChanges {
                Diag.log(DiagStage.SUBSCRIPTION, DiagEvent.TRACKER_SUBSCRIPTIONS_CHANGED)
                ensureRegistered(TrackerOwner.SUBSCRIPTION_CHANGE, TrackerReason.SUBSCRIPTIONS_CHANGED)
            }
        } catch (t: Throwable) {
            CrashReporter.report(PhoneStateTrackingFailed("subscription_listener", t))
            null
        }
        if (subscriptionObserver == null) observingSubscriptions = false
    }

    private fun removeSubscription(subscriptionId: Int) {
        val registration = registrations.remove(subscriptionId) ?: return
        try {
            registration.close()
        } catch (t: Throwable) {
            AppLogger.e(TAG, "Failed to unregister call-state callback", t)
            CrashReporter.report(PhoneStateTrackingFailed("unregister", t))
        }
        Diag.log(DiagStage.SUBSCRIPTION, DiagEvent.TRACKER_SUB_REMOVED, Diag.NO_CORRELATION, "sub" to subscriptionId)
        // A vanished SIM must not pin the aggregate at "in a call" forever.
        if (stateBySubscription.remove(subscriptionId) != null) recomputeAggregate(clock())
    }

    /**
     * Removes every callback. Only for the permission being revoked - no lifecycle event of any
     * other component may call this. Anything in progress is kept, not cleared: if the callbacks
     * come back, the call's IDLE still ends the session; and if a call was active, that is
     * reported as an anomaly because its end can no longer be observed here.
     */
    fun unregister(owner: TrackerOwner, reason: TrackerReason) {
        synchronized(this) {
            val callActive = aggregateState != TelephonyManager.CALL_STATE_IDLE
            Diag.log(
                DiagStage.TRACKER, DiagEvent.TRACKER_UNREGISTER, sessionCorrelationId,
                "owner" to owner, "reason" to reason, "call_active" to callActive, "subscriptions" to registrations.size
            )
            if (callActive) {
                AnomalyReporter.report(
                    Anomaly.TRACKER_UNREGISTERED_DURING_CALL, AnomalyReason.CALL_ACTIVE_AT_UNREGISTER,
                    ProcessingStage.IDLE, sessionCorrelationId
                )
            }
            registrations.keys.toList().forEach { subId ->
                val registration = registrations.remove(subId)
                try {
                    registration?.close()
                } catch (t: Throwable) {
                    AppLogger.e(TAG, "Failed to unregister call-state callback", t)
                    CrashReporter.report(PhoneStateTrackingFailed("unregister", t))
                }
            }
            try {
                subscriptionObserver?.close()
            } catch (t: Throwable) {
                AppLogger.e(TAG, "Failed to stop watching subscriptions", t)
            }
            subscriptionObserver = null
            observingSubscriptions = false
            CallDetectionState.trackerState = TrackerState.UNREGISTERED
        }
    }

    @Synchronized
    private fun onSubscriptionState(subscriptionId: Int, state: Int) {
        try {
            stateBySubscription[subscriptionId] = state
            recomputeAggregate(clock())
        } catch (t: Throwable) {
            AppLogger.e(TAG, "Failed to handle call state $state", t)
            CrashReporter.report(PhoneStateTrackingFailed("handle_state", t))
        }
    }

    private fun recomputeAggregate(now: Long) {
        val states = stateBySubscription.values
        val aggregate = when {
            TelephonyManager.CALL_STATE_RINGING in states -> TelephonyManager.CALL_STATE_RINGING
            TelephonyManager.CALL_STATE_OFFHOOK in states -> TelephonyManager.CALL_STATE_OFFHOOK
            else -> TelephonyManager.CALL_STATE_IDLE
        }
        if (aggregate == aggregateState) return
        aggregateState = aggregate

        AppLogger.d(TAG, "Call state -> ${labelFor(aggregate)} at $now")
        Diag.log(DiagStage.SESSION, DiagEvent.PHONE_STATE, sessionCorrelationId, "state" to com.pragmaapps.keepintouch.data.logging.PhoneStateKind.valueOf(labelFor(aggregate)))
        when (aggregate) {
            TelephonyManager.CALL_STATE_RINGING -> {
                beginSessionIfNeeded(now)
                if (ringingAtMs == null) ringingAtMs = now
            }
            TelephonyManager.CALL_STATE_OFFHOOK -> {
                beginSessionIfNeeded(now)
                if (offhookAtMs == null) offhookAtMs = now
            }
            else -> {
                val started = sessionStartedAtMs ?: return
                val session = CallSession(started, ringingAtMs, offhookAtMs, idleAtMs = now)
                val correlation = sessionCorrelationId
                resetSession()
                AppLogger.i(TAG, "Call session ended: ringing=${session.ringingAtMs} offhook=${session.offhookAtMs} idle=${session.idleAtMs}")
                Diag.log(DiagStage.SESSION, DiagEvent.SESSION_ENDED, correlation, "had_offhook" to (session.offhookAtMs != null), "began_ringing" to session.beganRinging)
                val sent = sessionChannel.trySend(session)
                if (sent.isFailure) {
                    Diag.log(DiagStage.SESSION, DiagEvent.SESSION_EMIT_FAILED, correlation)
                    AnomalyReporter.report(Anomaly.SESSION_HANDOFF_FAILED, AnomalyReason.CHANNEL_REJECTED, ProcessingStage.QUEUE, correlation)
                }
            }
        }
    }

    private fun beginSessionIfNeeded(now: Long) {
        if (sessionStartedAtMs != null) return
        sessionStartedAtMs = now
        sessionCorrelationId = Diag.newId()
        Diag.log(DiagStage.SESSION, DiagEvent.SESSION_STARTED, sessionCorrelationId)
    }

    private fun resetSession() {
        sessionStartedAtMs = null
        ringingAtMs = null
        offhookAtMs = null
        sessionCorrelationId = Diag.NO_CORRELATION
    }

    /** Correlation id of the session in progress (or "-"), for tying a notification episode to it. */
    val currentSessionCorrelationId: String
        get() = synchronized(this) { sessionCorrelationId }

    private fun labelFor(state: Int): String = when (state) {
        TelephonyManager.CALL_STATE_RINGING -> "RINGING"
        TelephonyManager.CALL_STATE_OFFHOOK -> "OFFHOOK"
        else -> "IDLE"
    }
}
