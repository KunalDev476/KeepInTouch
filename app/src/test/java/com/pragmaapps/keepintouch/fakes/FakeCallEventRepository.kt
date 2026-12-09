package com.pragmaapps.keepintouch.fakes

import com.pragmaapps.keepintouch.domain.model.CallEvent
import com.pragmaapps.keepintouch.domain.model.Direction
import com.pragmaapps.keepintouch.domain.model.ProcessingState
import com.pragmaapps.keepintouch.domain.repository.CallEventRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** In-memory call events. [failUpdatesWhen] injects a database failure on chosen updates. */
class FakeCallEventRepository : CallEventRepository {
    private val state = MutableStateFlow<List<CallEvent>>(emptyList())
    private var nextId = 1L
    var failUpdatesWhen: (CallEvent) -> Boolean = { false }
    val events: List<CallEvent> get() = state.value

    override fun observeAll(): Flow<List<CallEvent>> = state
    override fun observeForSchedule(scheduleId: Long): Flow<List<CallEvent>> = state.map { l -> l.filter { it.matchedScheduleId == scheduleId } }
    override suspend fun findByNotifKey(notifKey: String) = state.value.lastOrNull { it.notifKey == notifKey && it.endTime == null }
    override suspend fun findLatestFinalizedByNotifKey(notifKey: String) = state.value.lastOrNull { it.notifKey == notifKey && it.endTime != null }
    override suspend fun findPostedBetween(fromMs: Long, toMs: Long) = state.value.filter { it.postTime in fromMs..toMs }
    override suspend fun findOpenEpisodes() = state.value.filter { it.endTime == null }
    override suspend fun findByProcessingStates(states: List<ProcessingState>) = state.value.filter { it.processingState in states }
    override suspend fun findById(id: Long) = state.value.find { it.id == id }

    override suspend fun upsert(event: CallEvent): Long {
        val id = if (event.id == 0L) nextId++ else event.id
        state.value = state.value.filter { it.id != id } + event.copy(id = id)
        return id
    }

    override suspend fun update(event: CallEvent) {
        if (failUpdatesWhen(event)) throw IllegalStateException("injected database failure")
        state.value = state.value.map { if (it.id == event.id) event else it }
    }

    override suspend fun countByDirection(direction: Direction) = state.value.count { it.direction == direction }
    override suspend fun clearAll() { state.value = emptyList() }
}
