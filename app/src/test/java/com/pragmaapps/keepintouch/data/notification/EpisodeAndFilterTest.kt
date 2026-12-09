package com.pragmaapps.keepintouch.data.notification

import com.pragmaapps.keepintouch.data.notification.EpisodeReconciliation.Action
import com.pragmaapps.keepintouch.data.notification.EpisodeReconciliation.Why
import com.pragmaapps.keepintouch.domain.model.CallEvent
import com.pragmaapps.keepintouch.domain.model.Direction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private fun open(postTime: Long, key: String = "k", end: Long? = null) = CallEvent(
    id = 1, packageName = "com.whatsapp", notifKey = key, statesSeen = "", connected = true, isVideo = false, isGroupCall = false,
    direction = Direction.OUTGOING, notificationName = "x", postTime = postTime, ongoingWhen = null, ongoingPostedElapsedRealtime = null,
    endTime = end, inferredDurationMs = null, qualified = false, avatarHash = null, matchedScheduleId = null, matchConfidence = null, rawJson = ""
)

class EpisodeReconciliationTest {
    private val now = 10L * 60 * 60 * 1000

    @Test fun `a fresh open episode is kept`() =
        assertEquals(Action.KEEP, EpisodeReconciliation.decide(open(now - 1000), now, setOf("k"), false, false).action)

    @Test fun `an already finished episode is never touched`() =
        assertEquals(Action.KEEP, EpisodeReconciliation.decide(open(0, end = 5), now, emptySet(), false, false).action)

    @Test fun `open past the report limit is reported not closed`() {
        val d = EpisodeReconciliation.decide(open(now - EpisodeReconciliation.REPORT_AFTER_MS - 1), now, null, false, false)
        assertEquals(Action.REPORT_ONLY, d.action); assertEquals(Why.OPEN_TOO_LONG, d.why)
    }

    @Test fun `open past the close limit is closed as incomplete`() {
        val d = EpisodeReconciliation.decide(open(now - EpisodeReconciliation.CLOSE_AFTER_MS - 1), now, setOf("k"), true, true)
        assertEquals(Action.CLOSE_INCOMPLETE, d.action); assertEquals(Why.ABANDONED, d.why)
    }

    @Test fun `notification gone from the active list means the removal was missed`() {
        val d = EpisodeReconciliation.decide(open(now - 120_000), now, setOf("other"), false, false)
        assertEquals(Action.CLOSE_INCOMPLETE, d.action); assertEquals(Why.REMOVAL_MISSED, d.why)
    }

    @Test fun `notification still showing keeps the episode`() =
        assertEquals(Action.KEEP, EpisodeReconciliation.decide(open(now - 120_000), now, setOf("k"), false, false).action)

    @Test fun `a just-posted episode is not judged against a possibly older active list`() =
        assertEquals(Action.KEEP, EpisodeReconciliation.decide(open(now - 5_000), now, emptySet(), false, false).action)

    @Test fun `a dialer episode waits for the call to end while a call is in progress`() =
        assertEquals(Action.KEEP, EpisodeReconciliation.decide(open(now - 120_000), now, emptySet(), callInProgress = true, isDialer = true).action)

    @Test fun `without an active list only age matters`() =
        assertEquals(Action.KEEP, EpisodeReconciliation.decide(open(now - 120_000), now, null, false, false).action)
}

class NotificationFilterTest {
    private fun shape(
        own: Boolean = false, has: Boolean = true, missed: Boolean = false, cat: Boolean = false, type: Boolean = false,
        dialer: Boolean = false, chrono: Boolean = false, fsi: Boolean = false
    ) = NotificationShape(own, has, missed, cat, type, dialer, chrono, fsi)

    @Test fun `own app is never a call`() = assertEquals(FilterReason.OWN_APP, NotificationFilter.classify(shape(own = true, cat = true)))
    @Test fun `no notification object`() = assertEquals(FilterReason.NO_NOTIFICATION, NotificationFilter.classify(shape(has = false)))
    @Test fun `missed call is never a call in progress`() = assertEquals(FilterReason.MISSED_CALL, NotificationFilter.classify(shape(missed = true, cat = true)))
    @Test fun `call category accepted from any package`() = assertEquals(FilterReason.CALL_CATEGORY, NotificationFilter.classify(shape(cat = true)))
    @Test fun `call type extra accepted from any package`() = assertEquals(FilterReason.CALL_TYPE_EXTRA, NotificationFilter.classify(shape(type = true)))
    @Test fun `dialer with chronometer accepted`() = assertEquals(FilterReason.DIALER_CHRONOMETER, NotificationFilter.classify(shape(dialer = true, chrono = true)))
    @Test fun `dialer with full screen intent accepted`() = assertEquals(FilterReason.DIALER_FULL_SCREEN, NotificationFilter.classify(shape(dialer = true, fsi = true)))
    @Test fun `dialer with no call signal is rejected with its own reason`() = assertEquals(FilterReason.DIALER_WITHOUT_CALL_SIGNAL, NotificationFilter.classify(shape(dialer = true)))
    @Test fun `a non-dialer timer notification is never a call`() = assertEquals(FilterReason.NO_CALL_SIGNAL, NotificationFilter.classify(shape(chrono = true, fsi = true)))

    @Test fun `every reason says whether it accepts`() {
        assertTrue(FilterReason.entries.filter { it.accepted }.all { it.name.startsWith("CALL_") || it.name.startsWith("DIALER_") && it != FilterReason.DIALER_WITHOUT_CALL_SIGNAL })
        assertFalse(FilterReason.DIALER_WITHOUT_CALL_SIGNAL.accepted)
    }

    @Test fun `package classes`() {
        assertEquals(PackageClass.OWN, NotificationFilter.packageClass("me", "me", false, false, false))
        assertEquals(PackageClass.WHATSAPP, NotificationFilter.packageClass("com.whatsapp", "me", true, false, false))
        assertEquals(PackageClass.KNOWN_DIALER, NotificationFilter.packageClass("d", "me", false, true, false))
        assertEquals(PackageClass.DEFAULT_DIALER, NotificationFilter.packageClass("d", "me", false, false, true))
        assertEquals(PackageClass.OTHER, NotificationFilter.packageClass("x", "me", false, false, false))
    }
}
