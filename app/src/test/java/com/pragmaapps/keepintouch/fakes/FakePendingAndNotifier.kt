package com.pragmaapps.keepintouch.fakes

import com.pragmaapps.keepintouch.domain.model.CallEvent
import com.pragmaapps.keepintouch.domain.model.PendingMatch
import com.pragmaapps.keepintouch.domain.model.Schedule
import com.pragmaapps.keepintouch.domain.repository.PendingMatchRepository
import com.pragmaapps.keepintouch.domain.repository.PostCallConfirmationNotifier
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

class FakePendingMatchRepository : PendingMatchRepository {
    private val state = MutableStateFlow<List<PendingMatch>>(emptyList())
    val items: List<PendingMatch> get() = state.value
    override fun observeAll(): Flow<List<PendingMatch>> = state
    override fun observeUnresolved(): Flow<List<PendingMatch>> = state
    override suspend fun findById(id: Long) = state.value.find { it.id == id }
    override suspend fun findByCallEventId(callEventId: Long) = state.value.find { it.callEventId == callEventId }
    override suspend fun insert(pendingMatch: PendingMatch): Long {
        val id = state.value.size + 1L
        state.value = state.value + pendingMatch.copy(id = id)
        return id
    }
    override suspend fun update(pendingMatch: PendingMatch) { state.value = state.value.map { if (it.id == pendingMatch.id) pendingMatch else it } }
    override suspend fun clearAll() { state.value = emptyList() }
}

class FakePostCallNotifier : PostCallConfirmationNotifier {
    val shown = mutableListOf<Pair<CallEvent, Schedule>>()
    override fun show(event: CallEvent, schedule: Schedule) { shown += event to schedule }
}
