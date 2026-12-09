package com.pragmaapps.keepintouch.notification

import android.app.Notification
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.pragmaapps.keepintouch.data.diagnostics.CallDetectionState
import com.pragmaapps.keepintouch.data.diagnostics.Diag
import com.pragmaapps.keepintouch.data.diagnostics.DiagEvent
import com.pragmaapps.keepintouch.data.diagnostics.DiagStage
import com.pragmaapps.keepintouch.data.logging.AppLogger
import com.pragmaapps.keepintouch.data.logging.Breadcrumb
import com.pragmaapps.keepintouch.data.logging.Breadcrumbs
import com.pragmaapps.keepintouch.data.logging.CallSourceKind
import com.pragmaapps.keepintouch.data.logging.CrashReporter
import com.pragmaapps.keepintouch.data.logging.ListenerLost
import com.pragmaapps.keepintouch.data.notification.CallEventQueue
import com.pragmaapps.keepintouch.data.notification.ContactsChangeObserver
import com.pragmaapps.keepintouch.data.notification.DialerPackageResolver
import com.pragmaapps.keepintouch.data.notification.FilterReason
import com.pragmaapps.keepintouch.data.notification.NotificationFilter
import com.pragmaapps.keepintouch.data.notification.NotificationShape
import com.pragmaapps.keepintouch.data.notification.PackageClass
import com.pragmaapps.keepintouch.data.notification.PhoneCallStateTracker
import com.pragmaapps.keepintouch.data.notification.QueuedEvent
import com.pragmaapps.keepintouch.data.notification.TrackerOwner
import com.pragmaapps.keepintouch.data.notification.TrackerReason
import com.pragmaapps.keepintouch.data.permissions.AppPermission
import com.pragmaapps.keepintouch.data.permissions.AppPermissions
import dagger.hilt.android.AndroidEntryPoint
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject

private const val TAG = "WACallListener"

/** WhatsApp's two known packages. */
val WHATSAPP_PACKAGES = setOf("com.whatsapp", "com.whatsapp.w4b")

/**
 * Known OEM dialer / in-call UI packages that post the notification for a regular cellular call.
 * The package that posts it isn't necessarily the default dialer role holder - confirmed on a real
 * device: com.android.incallui posts it while the default dialer is a different package - so the
 * resolved default dialer is checked in addition to this list, not instead of it.
 */
val KNOWN_DIALER_PACKAGES = setOf(
    "com.android.incallui",
    "com.google.android.dialer",
    "com.samsung.android.incallui",
    "com.samsung.android.dialer",
    "com.android.dialer",
    "com.android.phone",
    "com.oplus.dialer"
)

/** A package that posts regular cellular call notifications: a known OEM in-call UI, or the resolved default dialer. */
fun isCellularDialerPackage(packageName: String): Boolean =
    packageName in KNOWN_DIALER_PACKAGES || packageName == WhatsAppCallListenerService.resolvedDialerPackage

/**
 * Detects both WhatsApp and regular cellular calls from call notifications - there is no call log
 * access. Android delivers every app's notifications to a connected NotificationListenerService,
 * so the filter ([NotificationFilter]) is what keeps this narrow: only call-shaped notifications
 * are ever processed, everything else (message notifications, missed-call notifications, this
 * app's own) is ignored without being read.
 *
 * This service is deliberately thin. Each callback is classified, journaled (so it is knowable
 * afterwards whether Android delivered it and whether the filter rejected it), and handed to the
 * application-owned [CallEventQueue] with its arrival time. Nothing slow runs in the callback, and
 * nothing here owns call-state tracking: [PhoneCallStateTracker] belongs to the application, so
 * this service being disconnected or destroyed by Android can never stop it.
 *
 * On some OEMs the dialer posts nothing while its full-screen call screen is in the foreground
 * (confirmed on a real device: ColorOS's com.android.incallui removes the ringing notification at
 * answer and posts no ongoing-call notification until the call screen is backgrounded). A dialer
 * call's timing therefore also comes from [PhoneCallStateTracker] when READ_PHONE_STATE is granted.
 * An outgoing call that never posts any notification still can't be named, only timed.
 *
 * The class keeps its original name on purpose: the user's notification access grant is tied to
 * this component name, so renaming it would silently revoke access on update.
 */
@AndroidEntryPoint
class WhatsAppCallListenerService : NotificationListenerService() {

    @Inject lateinit var callEventQueue: CallEventQueue
    @Inject lateinit var contactsChangeObserver: ContactsChangeObserver
    @Inject lateinit var phoneCallStateTracker: PhoneCallStateTracker

    private val otherRejected = AtomicInteger()

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnected = true
        DialerPackageResolver.refresh(this, DialerPackageResolver.Why.LISTENER_CONNECTED)
        AppLogger.i(TAG, "Notification listener connected; default dialer resolved=${resolvedDialerPackage != null}")
        Diag.log(DiagStage.LISTENER, DiagEvent.LISTENER_CONNECTED, Diag.NO_CORRELATION, "dialer_resolved" to (resolvedDialerPackage != null))
        Breadcrumbs.log(Breadcrumb.LISTENER_CONNECTED, "dialer_resolved" to (resolvedDialerPackage != null))
        contactsChangeObserver.register()
        // Only makes sure tracking exists (idempotent) - the application owns it.
        phoneCallStateTracker.ensureRegistered(TrackerOwner.LISTENER, TrackerReason.LISTENER_CONNECTED)
        // Any removal callback missed while we were away shows up as an open episode whose notification is gone.
        val activeKeys = try {
            activeNotifications?.map { it.key }?.toSet()
        } catch (t: Throwable) {
            AppLogger.e(TAG, "Could not read active notifications", t)
            null
        }
        callEventQueue.offer(QueuedEvent.Reconcile(activeKeys, System.currentTimeMillis(), SystemClock.elapsedRealtime()))
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        isConnected = false
        val granted = AppPermissions.isGranted(this, AppPermission.NOTIFICATION_ACCESS)
        AppLogger.i(TAG, "Notification listener disconnected")
        flushTally()
        Diag.log(DiagStage.LISTENER, DiagEvent.LISTENER_DISCONNECTED, Diag.NO_CORRELATION, "access_granted" to granted)
        Breadcrumbs.log(Breadcrumb.LISTENER_DISCONNECTED, "access_granted" to granted)
        // Access is still on, so Android or the phone's battery manager dropped us: call detection
        // is off with nothing telling the user. Revoking access disconnects too, but isn't a failure.
        if (granted) CrashReporter.report(ListenerLost())
        contactsChangeObserver.unregister()
        // Deliberately NOT touching the call-state tracker: READ_PHONE_STATE is independent of
        // notification access, and an active call's session must survive this.
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        handleCallback(sbn, posted = true)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        handleCallback(sbn, posted = false)
    }

    /**
     * Posted: accepted when the notification is call-shaped (see [NotificationFilter.classify]).
     *
     * Removed: not gated on call-shape for WhatsApp/dialer packages - if an episode was tracked
     * for this key on post, it must still be finalized even if some fields look different on
     * removal. CallEpisodeProcessor treats a removal as a no-op for any key it never saw posted.
     * Any other package only gets through if the removed notification itself is call-shaped, so
     * unrelated apps' removals never reach the processor.
     */
    private fun handleCallback(sbn: StatusBarNotification, posted: Boolean) {
        val receivedAtMs = System.currentTimeMillis()
        val receivedAtElapsed = SystemClock.elapsedRealtime()
        CallDetectionState.lastNotificationCallbackAtMs = receivedAtMs
        try {
            DialerPackageResolver.refreshIfStale(this)
            val packageClass = classifyPackage(sbn.packageName)
            val shape = shapeOf(sbn, packageClass)
            val reason = NotificationFilter.classify(shape)
            val relevantPackage = packageClass == PackageClass.WHATSAPP || packageClass == PackageClass.KNOWN_DIALER || packageClass == PackageClass.DEFAULT_DIALER
            val dialerPackage = packageClass == PackageClass.KNOWN_DIALER || packageClass == PackageClass.DEFAULT_DIALER
            val accepted = reason.accepted || (!posted && relevantPackage)
            if (dialerPackage || accepted) CallDetectionState.lastRelevantCallbackAtMs = receivedAtMs

            // Individually journaled: everything accepted, and every dialer callback (including its
            // rejections - that is the evidence needed when a dialer's notification is filtered out).
            // WhatsApp's and other apps' ordinary rejected notifications (every chat message) are
            // only counted, so they can't push real call events out of the bounded journal.
            if (dialerPackage || accepted) {
                journalCallback(posted, packageClass, reason, accepted, shape)
            } else if (otherRejected.incrementAndGet() % TALLY_EVERY == 0) {
                flushTally()
            }
            if (!accepted) return

            val source = CallSourceKind.of(sbn.packageName, isCellularDialerPackage(sbn.packageName))
            Breadcrumbs.log(if (posted) Breadcrumb.CALL_NOTIFICATION_SEEN else Breadcrumb.CALL_NOTIFICATION_REMOVED, "source" to source)
            val event = if (posted) QueuedEvent.Posted(sbn, receivedAtMs, receivedAtElapsed)
            else QueuedEvent.Removed(sbn, receivedAtMs, receivedAtElapsed)
            callEventQueue.offer(event)
        } catch (t: Throwable) {
            // A bad notification must never take the listener down.
            AppLogger.e(TAG, "Failed to handle a notification callback", t)
        }
    }

    private fun classifyPackage(packageName: String): PackageClass = NotificationFilter.packageClass(
        packageName, this.packageName,
        isWhatsApp = packageName in WHATSAPP_PACKAGES,
        isKnownDialer = packageName in KNOWN_DIALER_PACKAGES,
        isDefaultDialer = packageName == resolvedDialerPackage
    )

    private fun shapeOf(sbn: StatusBarNotification, packageClass: PackageClass): NotificationShape {
        val notification = sbn.notification
        return NotificationShape(
            isOwnApp = packageClass == PackageClass.OWN,
            hasNotification = notification != null,
            isMissedCallCategory = notification?.category == Notification.CATEGORY_MISSED_CALL,
            hasCallCategory = notification?.category == Notification.CATEGORY_CALL,
            hasCallTypeExtra = notification?.extras?.containsKey(Notification.EXTRA_CALL_TYPE) == true,
            isDialerPackage = isCellularDialerPackage(sbn.packageName),
            showsChronometer = notification?.extras?.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false) == true,
            hasFullScreenIntent = notification?.fullScreenIntent != null
        )
    }

    private fun journalCallback(posted: Boolean, packageClass: PackageClass, reason: FilterReason, accepted: Boolean, shape: NotificationShape) {
        Diag.log(
            DiagStage.FILTER, if (posted) DiagEvent.CALLBACK_POSTED else DiagEvent.CALLBACK_REMOVED, Diag.NO_CORRELATION,
            "pkg" to packageClass
        )
        Diag.log(
            DiagStage.FILTER, if (accepted) DiagEvent.FILTER_ACCEPTED else DiagEvent.FILTER_REJECTED, Diag.NO_CORRELATION,
            "reason" to reason, "pkg" to packageClass, "posted" to posted,
            "category_call" to shape.hasCallCategory, "call_type_extra" to shape.hasCallTypeExtra,
            "chronometer" to shape.showsChronometer, "full_screen" to shape.hasFullScreenIntent
        )
    }

    /** Callbacks from unrelated apps are only counted, so they can't push real call events out of the journal. */
    private fun flushTally() {
        val n = otherRejected.getAndSet(0)
        if (n > 0) Diag.log(DiagStage.FILTER, DiagEvent.FILTER_TALLY, Diag.NO_CORRELATION, "other_rejected" to n)
    }

    override fun onDestroy() {
        super.onDestroy()
        flushTally()
        contactsChangeObserver.unregister()
        isConnected = false
        Diag.log(DiagStage.LISTENER, DiagEvent.LISTENER_DESTROYED)
        // No scope to cancel and no tracker to unregister: queued work is owned by the application.
    }

    companion object {
        private const val TALLY_EVERY = 100

        /** Cheap in-process signal for crash reports; the authoritative grant-state check is NotificationManagerCompat.getEnabledListenerPackages(). */
        @Volatile
        var isConnected: Boolean = false
            private set

        /** The package name resolved as the device's default dialer - null until resolved at least once, or if resolution failed. */
        val resolvedDialerPackage: String?
            get() = DialerPackageResolver.current
    }
}
