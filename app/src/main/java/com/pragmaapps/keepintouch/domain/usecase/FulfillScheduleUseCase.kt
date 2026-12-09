package com.pragmaapps.keepintouch.domain.usecase

import com.pragmaapps.keepintouch.data.logging.AppAnalytics
import com.pragmaapps.keepintouch.domain.model.MatchConfidence
import com.pragmaapps.keepintouch.domain.model.Schedule
import com.pragmaapps.keepintouch.domain.repository.ContactRepository
import com.pragmaapps.keepintouch.domain.repository.ScheduleCompletionRepository
import com.pragmaapps.keepintouch.domain.repository.ScheduleRepository
import com.pragmaapps.keepintouch.domain.repository.TransactionRunner
import com.pragmaapps.keepintouch.domain.util.RecurrenceEngine
import javax.inject.Inject

enum class FulfillResult {
    /** The completion was recorded and the schedule advanced. */
    COMPLETED,
    /** This call event already completed a schedule (duplicate delivery or retry); nothing was changed. */
    ALREADY_COMPLETED
}

/**
 * Records a completion and advances recurrence. Shared by auto-match, Confirm-screen resolution,
 * and manual mark-done. When [avatarHashToLearn] is provided (a confidently-matched call has one),
 * it's learned onto the matched contact for future disambiguation - never seeded from the
 * address-book photo, only ever from a past call notification's own icon.
 *
 * The completion row, the schedule's advance and the avatar learning are one transaction: either
 * all of them happen or none do. A call event can complete at most once - the completions table is
 * unique on its call event id - so a duplicate or retried delivery returns [FulfillResult.ALREADY_COMPLETED]
 * and changes nothing, instead of completing (and advancing) the schedule twice.
 */
class FulfillScheduleUseCase @Inject constructor(
    private val scheduleRepository: ScheduleRepository,
    private val completionRepository: ScheduleCompletionRepository,
    private val contactRepository: ContactRepository,
    private val transactions: TransactionRunner
) {
    suspend operator fun invoke(
        schedule: Schedule,
        callEventId: Long?,
        confidence: MatchConfidence,
        matchMethod: String,
        avatarHashToLearn: String? = null,
        completedAt: Long = System.currentTimeMillis()
    ): FulfillResult {
        val result = transactions.run {
            val completionId = completionRepository.record(
                scheduleId = schedule.id,
                dueDate = schedule.nextDueDate,
                completedAt = completedAt,
                callEventId = callEventId,
                matchConfidence = confidence,
                matchMethod = matchMethod
            )
            if (completionId == -1L) return@run FulfillResult.ALREADY_COMPLETED
            scheduleRepository.update(RecurrenceEngine.advanceAfterCompletion(schedule, completedAt))
            if (avatarHashToLearn != null) {
                contactRepository.findByLookupKey(schedule.contactLookupKey)?.let { contact ->
                    contactRepository.learnAvatarHash(contact.id, avatarHashToLearn)
                }
            }
            FulfillResult.COMPLETED
        }
        if (result == FulfillResult.COMPLETED) AppAnalytics.logScheduleFulfilled(schedule.recurrence.name, confidence.name, matchMethod)
        return result
    }
}
