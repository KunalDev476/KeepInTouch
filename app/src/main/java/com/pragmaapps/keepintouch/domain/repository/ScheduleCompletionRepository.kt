package com.pragmaapps.keepintouch.domain.repository

import com.pragmaapps.keepintouch.domain.model.MatchConfidence
import com.pragmaapps.keepintouch.domain.model.ScheduleCompletion
import kotlinx.coroutines.flow.Flow

interface ScheduleCompletionRepository {
    fun observeAll(): Flow<List<ScheduleCompletion>>
    fun observeForSchedule(scheduleId: Long): Flow<List<ScheduleCompletion>>
    fun observeForSchedules(scheduleIds: List<Long>): Flow<List<ScheduleCompletion>>

    /** Returns the new completion id, or -1 if this call event already has a completion (nothing is written). */
    suspend fun record(
        scheduleId: Long,
        dueDate: Long,
        completedAt: Long,
        callEventId: Long?,
        matchConfidence: MatchConfidence,
        matchMethod: String
    ): Long

    suspend fun countForCallEvent(callEventId: Long): Int
}
