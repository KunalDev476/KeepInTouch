package com.pragmaapps.keepintouch.data.notification

import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager.CALL_STATE_IDLE
import android.telephony.TelephonyManager.CALL_STATE_OFFHOOK
import android.telephony.TelephonyManager.CALL_STATE_RINGING
import com.pragmaapps.keepintouch.data.diagnostics.Diag
import com.pragmaapps.keepintouch.data.diagnostics.DiagEvent
import com.pragmaapps.keepintouch.data.diagnostics.DiagSink
import com.pragmaapps.keepintouch.data.diagnostics.DiagStage
import com.pragmaapps.keepintouch.data.diagnostics.RecordingSink
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private const val NO_SUB = SubscriptionManager.INVALID_SUBSCRIPTION_ID

class FakeTelephonyGateway : TelephonyGateway {
    var permission = true
    var subscriptions = mutableListOf(1)
    var listFails = false
    val failRegistrationFor = mutableSetOf<Int>()
    val live = LinkedHashMap<Int, (Int) -> Unit>()
    val registerCalls = mutableListOf<Int>()
    val closedSubscriptions = mutableListOf<Int>()
    var changeListener: (() -> Unit)? = null
    var observerRegistrations = 0

    override fun hasPermission() = permission
    override fun activeSubscriptionIds(): List<Int> { if (listFails) error("list unavailable"); return subscriptions.toList() }
    override fun registerCallState(subscriptionId: Int, onState: (Int) -> Unit): TelephonyRegistration {
        registerCalls += subscriptionId
        if (subscriptionId in failRegistrationFor) throw SecurityException("register failed")
        live[subscriptionId] = onState
        return TelephonyRegistration { live.remove(subscriptionId); closedSubscriptions += subscriptionId }
    }
    override fun observeSubscriptionChanges(onChange: () -> Unit): TelephonyRegistration? {
        observerRegistrations++
        changeListener = onChange
        return TelephonyRegistration { changeListener = null }
    }
    fun emit(subscriptionId: Int, state: Int) = checkNotNull(live[subscriptionId]) { "no callback for $subscriptionId" }(state)
    fun simulateSubscriptionChange() = changeListener?.invoke()
}

class PhoneCallStateTrackerTest {
    private lateinit var gateway: FakeTelephonyGateway
    private lateinit var sink: RecordingSink
    private var now = 1_000L
    private lateinit var tracker: PhoneCallStateTracker

    @Before fun setUp() {
        gateway = FakeTelephonyGateway()
        sink = RecordingSink().also { Diag.sink = it }
        tracker = PhoneCallStateTracker(gateway) { now }
    }

    @After fun tearDown() { Diag.sink = object : DiagSink { override fun record(stage: DiagStage, event: DiagEvent, correlationId: String, details: String) = Unit } }

    private fun ensure(owner: TrackerOwner = TrackerOwner.APPLICATION, reason: TrackerReason = TrackerReason.PROCESS_START) = tracker.ensureRegistered(owner, reason)

    @Test fun `repeated registration registers each subscription once`() {
        gateway.subscriptions = mutableListOf(1, 2)
        repeat(5) { ensure() }
        assertEquals(listOf(1, 2), gateway.registerCalls)
        assertEquals(setOf(1, 2), tracker.registeredSubscriptionIds)
        assertEquals(1, gateway.observerRegistrations)
    }

    @Test fun `repeated unregistration is safe and idempotent`() {
        ensure()
        tracker.unregister(TrackerOwner.APPLICATION, TrackerReason.PERMISSION_REVOKED)
        tracker.unregister(TrackerOwner.APPLICATION, TrackerReason.PERMISSION_REVOKED)
        assertFalse(tracker.isTracking)
        assertEquals(listOf(1), gateway.closedSubscriptions)
    }

    @Test fun `multiple callers share one registration and the owner is recorded for each attempt`() {
        ensure(TrackerOwner.APPLICATION, TrackerReason.PROCESS_START)
        ensure(TrackerOwner.ACTIVITY, TrackerReason.ACTIVITY_RESUME)
        ensure(TrackerOwner.LISTENER, TrackerReason.LISTENER_CONNECTED)
        ensure(TrackerOwner.SCREENING, TrackerReason.SCREENED_CALL)
        assertEquals(listOf(1), gateway.registerCalls)
        val attempts = sink.entries.filter { it.event == DiagEvent.TRACKER_REGISTER_ATTEMPT }
        assertEquals(4, attempts.size)
        assertTrue(attempts.any { "owner=listener" in it.details && "reason=listener_connected" in it.details })
        assertTrue(attempts.any { "owner=activity" in it.details })
    }

    @Test fun `listener disconnect during a call does not end or lose the session`() = runTest {
        ensure(TrackerOwner.APPLICATION, TrackerReason.PROCESS_START)
        now = 2_000; gateway.emit(1, CALL_STATE_RINGING)
        now = 3_000; gateway.emit(1, CALL_STATE_OFFHOOK)
        // The notification listener disconnects and later reconnects: it only ever calls ensureRegistered.
        ensure(TrackerOwner.LISTENER, TrackerReason.LISTENER_CONNECTED)
        assertTrue(tracker.isTracking)
        assertTrue(tracker.isCallActive)
        assertEquals(2_000L, tracker.currentSessionStartedAtMs)
        now = 9_000; gateway.emit(1, CALL_STATE_IDLE)
        val session = tracker.sessions.first()
        assertEquals(2_000L, session.startedAtMs); assertEquals(3_000L, session.offhookAtMs); assertEquals(9_000L, session.idleAtMs)
        assertTrue(session.beganRinging)
        assertTrue(sink.events().none { it == DiagEvent.TRACKER_UNREGISTER })
    }

    @Test fun `one SIM failing does not unregister the working one and is retried later`() {
        gateway.subscriptions = mutableListOf(1, 2)
        gateway.failRegistrationFor += 2
        ensure()
        assertEquals(setOf(1), tracker.registeredSubscriptionIds)
        assertTrue(tracker.isTracking)
        assertTrue(gateway.closedSubscriptions.isEmpty())
        assertTrue(sink.events().contains(DiagEvent.TRACKER_SUB_FAILED))
        gateway.emit(1, CALL_STATE_OFFHOOK) // SIM 1 still works
        assertTrue(tracker.isCallActive)
        gateway.emit(1, CALL_STATE_IDLE)

        gateway.failRegistrationFor.clear()
        ensure(TrackerOwner.RETRY, TrackerReason.RETRY_FAILED_SUBSCRIPTION)
        assertEquals(setOf(1, 2), tracker.registeredSubscriptionIds)
        assertEquals("SIM 1 must not be registered a second time", 1, gateway.registerCalls.count { it == 1 })
    }

    @Test fun `subscription changes add new SIMs and remove only obsolete ones`() {
        ensure()
        gateway.subscriptions = mutableListOf(1, 2)
        gateway.simulateSubscriptionChange()
        assertEquals(setOf(1, 2), tracker.registeredSubscriptionIds)
        gateway.subscriptions = mutableListOf(2)
        gateway.simulateSubscriptionChange()
        assertEquals(setOf(2), tracker.registeredSubscriptionIds)
        assertEquals("only the obsolete SIM was closed", listOf(1), gateway.closedSubscriptions)
        assertEquals("the valid SIM was never re-registered", 1, gateway.registerCalls.count { it == 2 })
    }

    @Test fun `an empty subscription list falls back to the default registration then upgrades`() {
        gateway.subscriptions = mutableListOf()
        ensure()
        assertEquals(setOf(NO_SUB), tracker.registeredSubscriptionIds)
        gateway.subscriptions = mutableListOf(7)
        gateway.simulateSubscriptionChange()
        assertEquals(setOf(7), tracker.registeredSubscriptionIds)
        assertEquals(listOf(NO_SUB), gateway.closedSubscriptions)
    }

    @Test fun `missing permission registers nothing and is recovered once granted`() {
        gateway.permission = false
        ensure()
        assertFalse(tracker.isTracking)
        assertTrue(gateway.registerCalls.isEmpty())
        assertTrue(sink.events().contains(DiagEvent.TRACKER_REGISTER_SKIPPED))
        gateway.permission = true
        ensure(TrackerOwner.ACTIVITY, TrackerReason.PERMISSION_GRANTED)
        assertTrue(tracker.isTracking)
    }

    @Test fun `a subscription refresh during an active call keeps the session`() = runTest {
        ensure()
        now = 2_000; gateway.emit(1, CALL_STATE_OFFHOOK)
        gateway.subscriptions = mutableListOf(1, 2)
        gateway.simulateSubscriptionChange()
        assertTrue(tracker.isCallActive)
        assertEquals(2_000L, tracker.currentSessionStartedAtMs)
        now = 8_000; gateway.emit(1, CALL_STATE_IDLE)
        assertEquals(8_000L, tracker.sessions.first().idleAtMs)
    }

    @Test fun `a SIM vanishing mid-call cannot pin the call active forever`() = runTest {
        gateway.subscriptions = mutableListOf(1, 2)
        ensure()
        now = 2_000; gateway.emit(2, CALL_STATE_OFFHOOK)
        gateway.subscriptions = mutableListOf(1)
        now = 6_000; gateway.simulateSubscriptionChange()
        assertFalse(tracker.isCallActive)
        assertEquals(6_000L, tracker.sessions.first().idleAtMs)
    }

    @Test fun `unregistering during a call is reported and keeps the session data`() {
        ensure()
        now = 2_000; gateway.emit(1, CALL_STATE_OFFHOOK)
        tracker.unregister(TrackerOwner.APPLICATION, TrackerReason.PERMISSION_REVOKED)
        assertNotNull("the in-flight session is not silently cleared", tracker.currentSessionStartedAtMs)
        assertTrue(sink.entries.any { it.event == DiagEvent.ANOMALY && "anomaly=tracker_unregistered_during_call" in it.details })
    }

    @Test fun `an idle unregister is not an anomaly`() {
        ensure()
        tracker.unregister(TrackerOwner.APPLICATION, TrackerReason.PERMISSION_REVOKED)
        assertTrue(sink.entries.none { it.event == DiagEvent.ANOMALY })
        assertNull(tracker.currentSessionStartedAtMs)
    }

    @Test fun `unreadable subscription list keeps working registrations`() {
        ensure()
        gateway.listFails = true
        ensure(TrackerOwner.RETRY, TrackerReason.RETRY_FAILED_SUBSCRIPTION)
        assertEquals(setOf(1), tracker.registeredSubscriptionIds)
    }

    @Test fun `every ended session is delivered exactly once and none is dropped`() = runTest {
        ensure()
        repeat(20) { i ->
            now = 1_000L * (2 * i + 2); gateway.emit(1, CALL_STATE_OFFHOOK)
            now = 1_000L * (2 * i + 3); gateway.emit(1, CALL_STATE_IDLE)
        }
        val starts = (1..20).map { tracker.sessions.first().startedAtMs }
        assertEquals((0 until 20).map { 1_000L * (2 * it + 2) }, starts)
    }

    @Test fun `a gateway that calls back synchronously while observing does not recurse`() {
        gateway.subscriptions = mutableListOf(1)
        val syncGateway = object : TelephonyGateway by gateway {
            override fun observeSubscriptionChanges(onChange: () -> Unit): TelephonyRegistration? {
                onChange() // some framework versions deliver the current state immediately
                return TelephonyRegistration { }
            }
        }
        val t = PhoneCallStateTracker(syncGateway) { now }
        t.ensureRegistered(TrackerOwner.APPLICATION, TrackerReason.PROCESS_START)
        assertTrue(t.isTracking)
    }
}
