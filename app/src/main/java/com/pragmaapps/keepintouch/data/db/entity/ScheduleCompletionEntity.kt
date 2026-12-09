package com.pragmaapps.keepintouch.data.db.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.pragmaapps.keepintouch.domain.model.MatchConfidence

/**
 * callEventId is unique: one detected call can complete a schedule at most once, however many times
 * its event is delivered or retried. Manual completions have a null callEventId, and SQLite
 * treats NULLs as distinct in a unique index, so any number of those are fine.
 */
@Entity(
    tableName = "schedule_completions",
    indices = [Index(value = ["scheduleId"]), Index(value = ["callEventId"], unique = true)]
)
data class ScheduleCompletionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val scheduleId: Long,
    val dueDate: Long,
    val completedAt: Long,
    /** Null for a manual completion (Today's swipe-to-mark-done) - there's no detected call to point to. */
    val callEventId: Long?,
    val matchConfidence: MatchConfidence,
    val matchMethod: String
)
