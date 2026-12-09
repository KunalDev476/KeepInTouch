package com.pragmaapps.keepintouch.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.pragmaapps.keepintouch.data.db.entity.CallEventEntity
import com.pragmaapps.keepintouch.domain.model.Direction
import com.pragmaapps.keepintouch.domain.model.ProcessingState
import kotlinx.coroutines.flow.Flow

@Dao
interface CallEventDao {
    @Query("SELECT * FROM call_events ORDER BY postTime DESC")
    fun observeAll(): Flow<List<CallEventEntity>>

    // Only the in-flight (not-yet-finalized) episode for this key, if any - notifKey can be
    // reused across separate, sequential calls, so uniqueness only holds while unfinalized.
    @Query("SELECT * FROM call_events WHERE notifKey = :notifKey AND endTime IS NULL ORDER BY postTime DESC LIMIT 1")
    suspend fun findByNotifKey(notifKey: String): CallEventEntity?

    @Query("SELECT * FROM call_events WHERE notifKey = :notifKey AND endTime IS NOT NULL ORDER BY endTime DESC LIMIT 1")
    suspend fun findLatestFinalizedByNotifKey(notifKey: String): CallEventEntity?

    @Query("SELECT * FROM call_events WHERE postTime BETWEEN :fromMs AND :toMs ORDER BY postTime ASC")
    suspend fun findPostedBetween(fromMs: Long, toMs: Long): List<CallEventEntity>

    /** Episodes still waiting for their end (no end time yet). */
    @Query("SELECT * FROM call_events WHERE endTime IS NULL ORDER BY postTime ASC")
    suspend fun findOpenEpisodes(): List<CallEventEntity>

    @Query("SELECT * FROM call_events WHERE processingState IN (:states) ORDER BY postTime ASC")
    suspend fun findByProcessingStates(states: List<ProcessingState>): List<CallEventEntity>

    @Query("SELECT * FROM call_events WHERE id = :id LIMIT 1")
    suspend fun findById(id: Long): CallEventEntity?

    @Query("SELECT * FROM call_events WHERE matchedScheduleId = :scheduleId ORDER BY postTime DESC")
    fun observeForSchedule(scheduleId: Long): Flow<List<CallEventEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(event: CallEventEntity): Long

    @Update
    suspend fun update(event: CallEventEntity)

    @Query("SELECT COUNT(*) FROM call_events WHERE direction = :direction")
    suspend fun countByDirection(direction: Direction): Int

    @Query("SELECT * FROM call_events WHERE matchedScheduleId = :scheduleId ORDER BY postTime DESC LIMIT 1")
    suspend fun latestForSchedule(scheduleId: Long): CallEventEntity?

    /**
     * Unlinks (rather than deletes) call events from a schedule being deleted - the raw detected
     * call still happened and stays on record even once its match target is
     * gone; only the now-dangling matchedScheduleId reference needs clearing. No FK/CASCADE on this
     * column (see CallEventEntity), so callers must do this explicitly on schedule deletion.
     */
    @Query("UPDATE call_events SET matchedScheduleId = NULL WHERE matchedScheduleId = :scheduleId")
    suspend fun clearScheduleMatch(scheduleId: Long)

    @Query("DELETE FROM call_events")
    suspend fun deleteAll()
}
