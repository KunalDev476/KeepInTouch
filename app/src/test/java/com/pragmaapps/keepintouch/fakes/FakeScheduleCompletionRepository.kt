package com.pragmaapps.keepintouch.fakes

import com.pragmaapps.keepintouch.domain.model.MatchConfidence
import com.pragmaapps.keepintouch.domain.model.ScheduleCompletion
import com.pragmaapps.keepintouch.domain.repository.ScheduleCompletionRepository
import com.pragmaapps.keepintouch.domain.repository.ScheduleRepository
import com.pragmaapps.keepintouch.domain.repository.TransactionRunner
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** Completions with the same uniqueness the real table has: one per non-null call event id. */
class FakeScheduleCompletionRepository : ScheduleCompletionRepository {
    private val state = MutableStateFlow<List<ScheduleCompletion>>(emptyList())
    private var nextId = 1L
    val completions: List<ScheduleCompletion> get() = state.value

    fun snapshot() = state.value
    fun restore(saved: List<ScheduleCompletion>) { state.value = saved }

    override fun observeAll(): Flow<List<ScheduleCompletion>> = state
    override fun observeForSchedule(scheduleId: Long) = state.map { l -> l.filter { it.scheduleId == scheduleId } }
    override fun observeForSchedules(scheduleIds: List<Long>) = state.map { l -> l.filter { it.scheduleId in scheduleIds } }

    override suspend fun record(scheduleId: Long, dueDate: Long, completedAt: Long, callEventId: Long?, matchConfidence: MatchConfidence, matchMethod: String): Long {
        if (callEventId != null && state.value.any { it.callEventId == callEventId }) return -1L
        val id = nextId++
        state.value = state.value + ScheduleCompletion(id, scheduleId, dueDate, completedAt, callEventId, matchConfidence, matchMethod)
        return id
    }

    override suspend fun countForCallEvent(callEventId: Long) = state.value.count { it.callEventId == callEventId }
}

/** Fails [ScheduleRepository.update] on demand, to prove a transaction rolls back the completion written before it. */
class FailingUpdateScheduleRepository(private val delegate: FakeScheduleRepository) : ScheduleRepository by delegate {
    var failUpdates = false
    override suspend fun update(schedule: com.pragmaapps.keepintouch.domain.model.Schedule) {
        if (failUpdates) throw IllegalStateException("injected schedule update failure")
        delegate.update(schedule)
    }
}

/** All-or-nothing: if the block throws, the completions written inside it are restored. */
class RollbackTransactionRunner(private val completions: FakeScheduleCompletionRepository) : TransactionRunner {
    override suspend fun <T> run(block: suspend () -> T): T {
        val saved = completions.snapshot()
        return try {
            block()
        } catch (t: Throwable) {
            completions.restore(saved)
            throw t
        }
    }
}
