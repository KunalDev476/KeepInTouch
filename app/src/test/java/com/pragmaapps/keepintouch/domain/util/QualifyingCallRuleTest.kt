package com.pragmaapps.keepintouch.domain.util

import com.pragmaapps.keepintouch.domain.model.Direction
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QualifyingCallRuleTest {

    private fun signals(
        connected: Boolean = true,
        direction: Direction = Direction.INCOMING,
        isGroupCall: Boolean = false,
        isVideo: Boolean = false,
        inferredDurationMs: Long? = 16_000L
    ) = QualifyingCallRule.Signals(connected, direction, isGroupCall, isVideo, inferredDurationMs)

    @Test
    fun `a connected incoming call over the duration threshold qualifies`() {
        assertTrue(QualifyingCallRule.isQualified(signals()))
    }

    @Test
    fun `a connected outgoing call over the duration threshold qualifies`() {
        assertTrue(QualifyingCallRule.isQualified(signals(direction = Direction.OUTGOING)))
    }

    @Test
    fun `never connected does not qualify`() {
        assertFalse(QualifyingCallRule.isQualified(signals(connected = false)))
    }

    @Test
    fun `unknown direction never qualifies`() {
        assertFalse(QualifyingCallRule.isQualified(signals(direction = Direction.UNKNOWN)))
    }

    @Test
    fun `group call never qualifies even if everything else is fine`() {
        assertFalse(QualifyingCallRule.isQualified(signals(isGroupCall = true)))
    }

    @Test
    fun `duration under the 15s default threshold does not qualify`() {
        assertFalse(QualifyingCallRule.isQualified(signals(inferredDurationMs = 14_999L)))
    }

    @Test
    fun `duration exactly at the threshold qualifies (boundary is inclusive)`() {
        assertTrue(QualifyingCallRule.isQualified(signals(inferredDurationMs = 15_000L)))
    }

    @Test
    fun `null duration (no basis) never qualifies`() {
        assertFalse(QualifyingCallRule.isQualified(signals(inferredDurationMs = null)))
    }

    @Test
    fun `custom minimum duration setting is respected`() {
        val settings = DetectionSettings(minDurationMs = 10_000L)
        assertFalse(QualifyingCallRule.isQualified(signals(inferredDurationMs = 6_000L), settings))
        assertTrue(QualifyingCallRule.isQualified(signals(inferredDurationMs = 10_000L), settings))
    }

    @Test
    fun `excluding incoming calls in settings disqualifies an incoming call`() {
        val settings = DetectionSettings(countIncoming = false)
        assertFalse(QualifyingCallRule.isQualified(signals(direction = Direction.INCOMING), settings))
        assertTrue(QualifyingCallRule.isQualified(signals(direction = Direction.OUTGOING), settings))
    }

    @Test
    fun `excluding outgoing calls in settings disqualifies an outgoing call`() {
        val settings = DetectionSettings(countOutgoing = false)
        assertFalse(QualifyingCallRule.isQualified(signals(direction = Direction.OUTGOING), settings))
        assertTrue(QualifyingCallRule.isQualified(signals(direction = Direction.INCOMING), settings))
    }

    @Test
    fun `video calls never qualify`() {
        assertFalse(QualifyingCallRule.isQualified(signals(isVideo = true)))
        assertTrue(QualifyingCallRule.isQualified(signals(isVideo = false)))
    }
}

class DisqualificationReasonTest {
    private fun s(connected: Boolean = true, d: com.pragmaapps.keepintouch.domain.model.Direction = com.pragmaapps.keepintouch.domain.model.Direction.OUTGOING,
              group: Boolean = false, video: Boolean = false, ms: Long? = 30_000) =
        QualifyingCallRule.Signals(connected, d, group, video, ms)

    private fun why(signals: QualifyingCallRule.Signals, settings: DetectionSettings = DetectionSettings()) = QualifyingCallRule.disqualification(signals, settings)

    @org.junit.Test fun `qualifying call has no reason`() = org.junit.Assert.assertNull(why(s()))
    @org.junit.Test fun `not connected`() = org.junit.Assert.assertEquals(com.pragmaapps.keepintouch.domain.model.CallOutcome.NOT_CONNECTED, why(s(connected = false)))
    @org.junit.Test fun `video or group`() {
        org.junit.Assert.assertEquals(com.pragmaapps.keepintouch.domain.model.CallOutcome.VIDEO_OR_GROUP_CALL, why(s(video = true)))
        org.junit.Assert.assertEquals(com.pragmaapps.keepintouch.domain.model.CallOutcome.VIDEO_OR_GROUP_CALL, why(s(group = true)))
    }
    @org.junit.Test fun `unknown direction`() = org.junit.Assert.assertEquals(com.pragmaapps.keepintouch.domain.model.CallOutcome.DIRECTION_UNKNOWN, why(s(d = com.pragmaapps.keepintouch.domain.model.Direction.UNKNOWN)))
    @org.junit.Test fun `direction switched off`() {
        org.junit.Assert.assertEquals(com.pragmaapps.keepintouch.domain.model.CallOutcome.DIRECTION_DISABLED, why(s(d = com.pragmaapps.keepintouch.domain.model.Direction.INCOMING), DetectionSettings(countIncoming = false)))
        org.junit.Assert.assertEquals(com.pragmaapps.keepintouch.domain.model.CallOutcome.DIRECTION_DISABLED, why(s(), DetectionSettings(countOutgoing = false)))
    }
    @org.junit.Test fun `too short or unknown duration`() {
        org.junit.Assert.assertEquals(com.pragmaapps.keepintouch.domain.model.CallOutcome.BELOW_THRESHOLD, why(s(ms = 5_000)))
        org.junit.Assert.assertEquals(com.pragmaapps.keepintouch.domain.model.CallOutcome.BELOW_THRESHOLD, why(s(ms = null)))
    }
    @org.junit.Test fun `isQualified agrees with disqualification`() {
        listOf(s(), s(connected = false), s(ms = 1), s(video = true)).forEach {
            org.junit.Assert.assertEquals(why(it) == null, QualifyingCallRule.isQualified(it))
        }
    }
}
