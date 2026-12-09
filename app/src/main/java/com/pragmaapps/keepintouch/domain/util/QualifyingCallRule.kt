package com.pragmaapps.keepintouch.domain.util

import com.pragmaapps.keepintouch.domain.model.CallOutcome
import com.pragmaapps.keepintouch.domain.model.Direction

/**
 * User-configurable detection knobs (Settings screen). Network "stability" is deliberately not a
 * field here and never can be: WhatsApp's call notification exposes no signal/quality/reconnection
 * data, so a sustained ONGOING state is only ever a proxy for a real conversation, never proof of
 * a stable connection.
 */
data class DetectionSettings(
    val minDurationMs: Long = QualifyingCallRule.DEFAULT_MIN_DURATION_MS,
    val countIncoming: Boolean = true,
    val countOutgoing: Boolean = true
)

/**
 * The one rule that decides whether a detected call is allowed to fulfill a schedule. Pure -
 * never touches Android framework types or the database directly - so it's fully unit-testable.
 */
object QualifyingCallRule {
    const val DEFAULT_MIN_DURATION_MS = 15_000L

    data class Signals(
        val connected: Boolean,
        val direction: Direction,
        val isGroupCall: Boolean,
        val isVideo: Boolean,
        val inferredDurationMs: Long?
    )

    fun isQualified(signals: Signals, settings: DetectionSettings = DetectionSettings()): Boolean =
        disqualification(signals, settings) == null

    /** Why a call can't complete a schedule, or null when it qualifies. Checked in a fixed order. */
    fun disqualification(signals: Signals, settings: DetectionSettings = DetectionSettings()): CallOutcome? = when {
        !signals.connected -> CallOutcome.NOT_CONNECTED
        signals.isGroupCall || signals.isVideo -> CallOutcome.VIDEO_OR_GROUP_CALL
        signals.direction == Direction.UNKNOWN -> CallOutcome.DIRECTION_UNKNOWN
        !directionAllowed(signals.direction, settings) -> CallOutcome.DIRECTION_DISABLED
        signals.inferredDurationMs == null || signals.inferredDurationMs < settings.minDurationMs -> CallOutcome.BELOW_THRESHOLD
        else -> null
    }

    private fun directionAllowed(direction: Direction, settings: DetectionSettings): Boolean = when (direction) {
        Direction.INCOMING -> settings.countIncoming
        Direction.OUTGOING -> settings.countOutgoing
        Direction.UNKNOWN -> false
    }
}
