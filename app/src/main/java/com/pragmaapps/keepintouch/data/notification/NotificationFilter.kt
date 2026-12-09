package com.pragmaapps.keepintouch.data.notification

/**
 * Why a notification callback was accepted or rejected as a call. Fixed names, safe to store and
 * send. Pure and framework-free so the filter's exact behaviour is unit-tested.
 */
enum class FilterReason(val accepted: Boolean) {
    OWN_APP(false),
    NO_NOTIFICATION(false),
    MISSED_CALL(false),
    CALL_CATEGORY(true),
    CALL_TYPE_EXTRA(true),
    DIALER_CHRONOMETER(true),
    DIALER_FULL_SCREEN(true),
    DIALER_WITHOUT_CALL_SIGNAL(false),
    NO_CALL_SIGNAL(false)
}

/** Which family of package posted a notification - the package name itself never leaves the device. */
enum class PackageClass { OWN, WHATSAPP, KNOWN_DIALER, DEFAULT_DIALER, OTHER }

data class NotificationShape(
    val isOwnApp: Boolean,
    val hasNotification: Boolean,
    val isMissedCallCategory: Boolean,
    val hasCallCategory: Boolean,
    val hasCallTypeExtra: Boolean,
    val isDialerPackage: Boolean,
    val showsChronometer: Boolean,
    val hasFullScreenIntent: Boolean
)

object NotificationFilter {
    /**
     * Any package: category=="call" (the documented CallStyle signal) or the android.callType
     * extra - unverified whether every source reliably sets the category, so both are accepted.
     *
     * Dialer packages only: also a running call timer (showChronometer) or a full-screen intent.
     * Some in-call UIs (confirmed on a real device: com.android.incallui) never set
     * android.callType, and Android's own InCallService sample notification sets neither the
     * category nor CallStyle - but it does use a full-screen intent for ringing, and a connected
     * call shows a chronometer. Kept to dialer packages so an arbitrary app's timer notification
     * (a stopwatch, a recording) can never be mistaken for a call.
     *
     * Missed-call notifications are never a call in progress, and this app's own notifications are
     * never a call at all - both are excluded up front.
     */
    fun classify(shape: NotificationShape): FilterReason = when {
        shape.isOwnApp -> FilterReason.OWN_APP
        !shape.hasNotification -> FilterReason.NO_NOTIFICATION
        shape.isMissedCallCategory -> FilterReason.MISSED_CALL
        shape.hasCallCategory -> FilterReason.CALL_CATEGORY
        shape.hasCallTypeExtra -> FilterReason.CALL_TYPE_EXTRA
        !shape.isDialerPackage -> FilterReason.NO_CALL_SIGNAL
        shape.showsChronometer -> FilterReason.DIALER_CHRONOMETER
        shape.hasFullScreenIntent -> FilterReason.DIALER_FULL_SCREEN
        else -> FilterReason.DIALER_WITHOUT_CALL_SIGNAL
    }

    fun packageClass(packageName: String, ownPackage: String, isWhatsApp: Boolean, isKnownDialer: Boolean, isDefaultDialer: Boolean): PackageClass = when {
        packageName == ownPackage -> PackageClass.OWN
        isWhatsApp -> PackageClass.WHATSAPP
        isKnownDialer -> PackageClass.KNOWN_DIALER
        isDefaultDialer -> PackageClass.DEFAULT_DIALER
        else -> PackageClass.OTHER
    }
}
