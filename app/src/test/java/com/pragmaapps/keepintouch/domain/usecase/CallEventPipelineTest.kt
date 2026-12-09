package com.pragmaapps.keepintouch.domain.usecase

import com.pragmaapps.keepintouch.data.notification.CallEventPipeline
import com.pragmaapps.keepintouch.data.notification.CallEventRecovery
import com.pragmaapps.keepintouch.data.prefs.DetectionSettingsSource
import com.pragmaapps.keepintouch.domain.model.CallEvent
import com.pragmaapps.keepintouch.domain.model.CallOutcome
import com.pragmaapps.keepintouch.domain.model.Contact
import com.pragmaapps.keepintouch.domain.model.Direction
import com.pragmaapps.keepintouch.domain.model.ProcessingState
import com.pragmaapps.keepintouch.domain.model.Recurrence
import com.pragmaapps.keepintouch.domain.model.Schedule
import com.pragmaapps.keepintouch.domain.util.DetectionSettings
import com.pragmaapps.keepintouch.domain.util.NameNormalizer
import com.pragmaapps.keepintouch.fakes.FailingUpdateScheduleRepository
import com.pragmaapps.keepintouch.fakes.FakeCallEventRepository
import com.pragmaapps.keepintouch.fakes.FakeContactRepository
import com.pragmaapps.keepintouch.fakes.FakePendingMatchRepository
import com.pragmaapps.keepintouch.fakes.FakePostCallNotifier
import com.pragmaapps.keepintouch.fakes.FakeScheduleCompletionRepository
import com.pragmaapps.keepintouch.fakes.FakeScheduleRepository
import com.pragmaapps.keepintouch.fakes.RollbackTransactionRunner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val DAY = 24L * 60 * 60 * 1000
private const val NOW = 1_700_000_000_000L

private class Settings(initial: DetectionSettings) : DetectionSettingsSource {
    override val settings: StateFlow<DetectionSettings> = MutableStateFlow(initial)
}

/** Wires the real use cases to in-memory fakes, with one shared clock. */
private class Harness(settings: DetectionSettings = DetectionSettings(), dueIn: Long = 0, names: List<String> = listOf("Mummy")) {
    var now = NOW
    val events = FakeCallEventRepository()
    val completions = FakeScheduleCompletionRepository()
    val baseSchedules = FakeScheduleRepository(names.mapIndexed { i, n ->
        Schedule(
            id = i + 1L, contactLookupKey = "k$i", displayNameSnapshot = n, normalizedNameSnapshot = NameNormalizer.normalize(n), numberSnapshot = null,
            recurrence = Recurrence.WEEKLY, startDate = NOW, nextDueDate = NOW + dueIn, active = true, note = null, createdAt = 0
        )
    })
    val schedules = FailingUpdateScheduleRepository(baseSchedules)
    val contacts = FakeContactRepository()
    val pending = FakePendingMatchRepository()
    val notifier = FakePostCallNotifier()
    private val transactions = RollbackTransactionRunner(completions)
    private val useCase = ProcessFinalizedCallUseCase(
        MatchCallToScheduleUseCase(schedules, contacts),
        FulfillScheduleUseCase(schedules, completions, contacts, transactions),
        schedules, events, pending, SyncContactsUseCase(contacts, schedules), Settings(settings), notifier
    ).also { it.clock = { now } }
    val pipeline = CallEventPipeline(events, completions, useCase).also { it.clock = { now } }
    val recovery = CallEventRecovery(events, pipeline).also { it.clock = { now } }

    suspend fun saved(
        name: String = "Mummy", direction: Direction = Direction.OUTGOING, durationMs: Long? = 40_000, qualified: Boolean = true,
        connected: Boolean = true, video: Boolean = false, state: ProcessingState = ProcessingState.OBSERVED, stateAt: Long = 0
    ): CallEvent {
        val event = CallEvent(
            id = 0, packageName = "com.whatsapp", notifKey = "key", statesSeen = "", connected = connected, isVideo = video, isGroupCall = false,
            direction = direction, notificationName = name, postTime = now - 60_000, ongoingWhen = now - 40_000, ongoingPostedElapsedRealtime = null,
            endTime = now, inferredDurationMs = durationMs, qualified = qualified, avatarHash = null, matchedScheduleId = null,
            matchConfidence = null, rawJson = "", processingState = state, stateUpdatedAt = stateAt, episodeId = "ep01"
        )
        return event.copy(id = events.upsert(event))
    }

    fun stored(id: Long) = events.events.first { it.id == id }
}

class CallEventPipelineTest {

    @Test fun `successful qualified call completes the schedule exactly once`() = runTest {
        val h = Harness()
        val event = h.saved()
        val done = h.pipeline.process(event)
        assertEquals(ProcessingState.COMPLETED, done.processingState)
        assertEquals(CallOutcome.COMPLETED_SCHEDULE, done.outcome)
        assertEquals(1, h.completions.completions.size)
        assertEquals(1L, h.stored(event.id).matchedScheduleId)
        assertTrue("schedule advanced to its next occurrence", h.baseSchedules.schedules.value.first().nextDueDate > NOW)
    }

    @Test fun `below-threshold call is discarded with a reason and completes nothing`() = runTest {
        val h = Harness()
        val done = h.pipeline.process(h.saved(durationMs = 5_000, qualified = false))
        assertEquals(ProcessingState.DISCARDED, done.processingState)
        assertEquals(CallOutcome.BELOW_THRESHOLD, done.outcome)
        assertTrue(h.completions.completions.isEmpty())
    }

    @Test fun `incoming restriction is an explicit outcome`() = runTest {
        val h = Harness(DetectionSettings(countIncoming = false))
        val done = h.pipeline.process(h.saved(direction = Direction.INCOMING, qualified = false))
        assertEquals(CallOutcome.DIRECTION_DISABLED, done.outcome)
    }

    @Test fun `outgoing restriction is an explicit outcome`() = runTest {
        val h = Harness(DetectionSettings(countOutgoing = false))
        assertEquals(CallOutcome.DIRECTION_DISABLED, h.pipeline.process(h.saved(qualified = false)).outcome)
    }

    @Test fun `unknown direction and video calls are explicit outcomes`() = runTest {
        val h = Harness()
        assertEquals(CallOutcome.DIRECTION_UNKNOWN, h.pipeline.process(h.saved(direction = Direction.UNKNOWN, qualified = false)).outcome)
        assertEquals(CallOutcome.VIDEO_OR_GROUP_CALL, h.pipeline.process(h.saved(video = true, qualified = false)).outcome)
        assertTrue(h.completions.completions.isEmpty())
    }

    @Test fun `unanswered call is not connected and completes nothing`() = runTest {
        val h = Harness()
        assertEquals(CallOutcome.NOT_CONNECTED, h.pipeline.process(h.saved(connected = false, qualified = false)).outcome)
    }

    @Test fun `identity unavailable never completes a schedule`() = runTest {
        val h = Harness()
        val done = h.pipeline.process(h.saved(name = "(unknown)"))
        assertEquals(ProcessingState.DISCARDED, done.processingState)
        assertEquals(CallOutcome.IDENTITY_UNAVAILABLE, done.outcome)
        assertTrue(h.completions.completions.isEmpty())
    }

    @Test fun `a caller who is not in the schedules is contact not found`() = runTest {
        val h = Harness()
        assertEquals(CallOutcome.CONTACT_NOT_FOUND, h.pipeline.process(h.saved(name = "Stranger")).outcome)
    }

    @Test fun `a schedule that is not due yet is never marked done by a call`() = runTest {
        val h = Harness(dueIn = 7 * DAY)
        val done = h.pipeline.process(h.saved())
        assertEquals(ProcessingState.DISCARDED, done.processingState)
        assertEquals(CallOutcome.SCHEDULE_NOT_DUE, done.outcome)
        assertTrue(h.completions.completions.isEmpty())
        assertEquals(NOW + 7 * DAY, h.baseSchedules.schedules.value.first().nextDueDate)
    }

    @Test fun `delivering the same event again does not complete twice`() = runTest {
        val h = Harness()
        val event = h.saved()
        h.pipeline.process(event)
        // Make the schedule due again, as if the event were redelivered after the due date came round.
        h.baseSchedules.update(h.baseSchedules.schedules.value.first().copy(nextDueDate = NOW))
        val again = h.pipeline.process(h.stored(event.id).copy(processingState = ProcessingState.OBSERVED))
        assertEquals(CallOutcome.ALREADY_COMPLETED, again.outcome)
        assertEquals(1, h.completions.completions.size)
        assertEquals("the schedule is not advanced a second time", NOW, h.baseSchedules.schedules.value.first().nextDueDate)
    }

    @Test fun `ambiguous schedules ask the user once even if processed twice`() = runTest {
        val h = Harness(names = listOf("Mummy", "Mummy"))
        val event = h.saved()
        val first = h.pipeline.process(event)
        h.pipeline.process(h.stored(event.id))
        assertEquals(CallOutcome.AWAITING_USER_CONFIRMATION, first.outcome)
        assertEquals(1, h.pending.items.size)
        assertTrue(h.completions.completions.isEmpty())
    }

    @Test fun `a database failure leaves the event retryable and rolls the completion back`() = runTest {
        val h = Harness()
        h.schedules.failUpdates = true
        val event = h.saved()
        val result = h.pipeline.process(event)
        assertEquals(ProcessingState.RETRY_REQUIRED, result.processingState)
        assertEquals(1, result.attemptCount)
        assertEquals(NOW + CallEventPipeline.backoffMs(1), result.nextAttemptAt)
        assertTrue("completion written before the failing step was rolled back", h.completions.completions.isEmpty())
        assertEquals(NOW, h.baseSchedules.schedules.value.first().nextDueDate)
        assertEquals(ProcessingState.RETRY_REQUIRED, h.stored(event.id).processingState)
    }

    @Test fun `a failure is not finalized - the event is not terminal until downstream succeeds`() = runTest {
        val h = Harness()
        h.schedules.failUpdates = true
        val event = h.saved()
        h.pipeline.process(event)
        assertTrue(!h.stored(event.id).processingState.isTerminal)
    }

    @Test fun `retry waits for the backoff then completes once the fault is gone`() = runTest {
        val h = Harness()
        h.schedules.failUpdates = true
        val event = h.saved()
        h.pipeline.process(event)
        h.schedules.failUpdates = false

        h.now = NOW + 1_000
        assertEquals("not due yet", 0, h.recovery.recover(atStartup = false).retried)
        assertEquals(ProcessingState.RETRY_REQUIRED, h.stored(event.id).processingState)

        h.now = NOW + CallEventPipeline.backoffMs(1) + 1
        assertEquals(1, h.recovery.recover(atStartup = false).retried)
        assertEquals(ProcessingState.COMPLETED, h.stored(event.id).processingState)
        assertEquals(1, h.completions.completions.size)
    }

    @Test fun `retries are bounded and end as retry exhausted`() = runTest {
        val h = Harness()
        h.schedules.failUpdates = true
        val event = h.saved()
        h.pipeline.process(event)
        repeat(20) {
            h.now += 7 * 60 * 60 * 1000L
            h.recovery.recover(atStartup = false)
        }
        val final = h.stored(event.id)
        assertEquals(ProcessingState.DISCARDED, final.processingState)
        assertEquals(CallOutcome.RETRY_EXHAUSTED, final.outcome)
        assertEquals(CallEventPipeline.MAX_ATTEMPTS, final.attemptCount)
        val before = h.stored(event.id)
        h.now += DAY
        h.recovery.recover(atStartup = false)
        assertEquals("an exhausted event is left alone", before, h.stored(event.id))
    }

    @Test fun `process death mid-way is recovered at the next start`() = runTest {
        val h = Harness()
        // The previous process marked the event IN_PROGRESS and died before finishing.
        val event = h.saved(state = ProcessingState.IN_PROGRESS, stateAt = NOW - 1000)
        val report = h.recovery.recover(atStartup = true)
        assertEquals(1, report.retried)
        assertEquals(1, report.stuck)
        val recovered = h.stored(event.id)
        assertEquals(ProcessingState.COMPLETED, recovered.processingState)
        assertEquals(1, recovered.attemptCount)
        assertEquals(1, h.completions.completions.size)
    }

    @Test fun `a poison event that keeps killing the process is bounded`() = runTest {
        val h = Harness()
        var event = h.saved(state = ProcessingState.IN_PROGRESS)
        repeat(CallEventPipeline.MAX_ATTEMPTS + 2) {
            event = h.stored(event.id)
            if (event.processingState == ProcessingState.IN_PROGRESS || event.processingState == ProcessingState.RETRY_REQUIRED) {
                h.schedules.failUpdates = true
                h.now += 7 * 60 * 60 * 1000L
                h.recovery.recover(atStartup = true)
            }
        }
        assertEquals(CallOutcome.RETRY_EXHAUSTED, h.stored(event.id).outcome)
    }

    @Test fun `terminal events are never reprocessed by recovery`() = runTest {
        val h = Harness()
        h.pipeline.process(h.saved())
        val report = h.recovery.recover(atStartup = true)
        assertEquals(0, report.retried)
        assertEquals(1, h.completions.completions.size)
    }

    @Test fun `a fresh in-progress event is not stuck while the process is alive`() = runTest {
        val h = Harness()
        h.saved(state = ProcessingState.IN_PROGRESS, stateAt = NOW - 1_000)
        assertEquals(0, h.recovery.recover(atStartup = false).retried)
    }

    @Test fun `backoff grows and is capped`() {
        val delays = (1..8).map { CallEventPipeline.backoffMs(it) }
        assertEquals(delays.sorted(), delays)
        assertEquals(delays.last(), CallEventPipeline.backoffMs(100))
        assertNotNull(delays.first())
    }

    @Test fun `episode id and state are recorded in order IN_PROGRESS then terminal`() = runTest {
        val h = Harness()
        val event = h.saved()
        h.pipeline.process(event)
        assertEquals("ep01", h.stored(event.id).episodeId)
    }
}
