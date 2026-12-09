package com.pragmaapps.keepintouch.notification

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import com.pragmaapps.keepintouch.data.diagnostics.Diag
import com.pragmaapps.keepintouch.data.diagnostics.DiagEvent
import com.pragmaapps.keepintouch.data.diagnostics.DiagStage
import com.pragmaapps.keepintouch.data.logging.AppLogger
import com.pragmaapps.keepintouch.data.logging.Breadcrumb
import com.pragmaapps.keepintouch.data.logging.Breadcrumbs
import com.pragmaapps.keepintouch.data.permissions.AppPermission
import com.pragmaapps.keepintouch.data.permissions.AppPermissions

/** Why a rebind was attempted - fixed values for diagnostics. */
enum class RebindReason { PROCESS_START, ACTIVITY_RESUME }

/**
 * Gets the notification listener connected again when Android or the phone's task killer dropped it.
 *
 * Some phones (confirmed on HyperOS) treat removing the app from recents like a force-stop: the
 * listener is unbound, and Android never binds it again by itself even though notification access
 * is still on. Until the user toggled access off and on, no call notification reached the app.
 *
 * Two steps, both only when access is granted and the listener isn't connected:
 *  1. [NotificationListenerService.requestRebind] - asks the system to bind the service again.
 *  2. If it's still not connected a few seconds later, disable and re-enable the service component,
 *     which makes the system re-evaluate and bind it. Limited to once per process every
 *     [TOGGLE_COOLDOWN_MS] so a phone that refuses to bind can't cause a loop.
 *
 * Every attempt is journaled so a diagnostics export shows whether it worked.
 */
object ListenerRecovery {
    private const val CHECK_DELAY_MS = 4_000L
    private const val TOGGLE_COOLDOWN_MS = 10 * 60 * 1000L

    private val handler = Handler(Looper.getMainLooper())
    private var lastToggleAtElapsed = 0L
    private var checkPending = false

    /** Safe to call often and from the main thread: does nothing while connected or without access. */
    fun ensureConnected(context: Context, reason: RebindReason) {
        val app = context.applicationContext
        if (WhatsAppCallListenerService.isConnected) return
        if (!AppPermissions.isGranted(app, AppPermission.NOTIFICATION_ACCESS)) return
        val component = ComponentName(app, WhatsAppCallListenerService::class.java)
        try {
            NotificationListenerService.requestRebind(component)
            Diag.log(DiagStage.LISTENER, DiagEvent.LISTENER_REBIND_REQUESTED, Diag.NO_CORRELATION, "reason" to reason)
            Breadcrumbs.log(Breadcrumb.LISTENER_REBIND, "reason" to reason)
        } catch (t: Throwable) {
            AppLogger.e("ListenerRecovery", "requestRebind failed", t)
            Diag.log(DiagStage.LISTENER, DiagEvent.LISTENER_REBIND_FAILED, Diag.NO_CORRELATION, "reason" to reason)
        }
        scheduleToggleFallback(app, component)
    }

    private fun scheduleToggleFallback(app: Context, component: ComponentName) {
        if (checkPending) return
        checkPending = true
        handler.postDelayed({
            checkPending = false
            if (WhatsAppCallListenerService.isConnected) return@postDelayed
            if (!AppPermissions.isGranted(app, AppPermission.NOTIFICATION_ACCESS)) return@postDelayed
            val now = SystemClock.elapsedRealtime()
            if (lastToggleAtElapsed != 0L && now - lastToggleAtElapsed < TOGGLE_COOLDOWN_MS) return@postDelayed
            lastToggleAtElapsed = now
            try {
                val pm = app.packageManager
                pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
                pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
                Diag.log(DiagStage.LISTENER, DiagEvent.LISTENER_TOGGLED)
            } catch (t: Throwable) {
                AppLogger.e("ListenerRecovery", "Component toggle failed", t)
                Diag.log(DiagStage.LISTENER, DiagEvent.LISTENER_REBIND_FAILED, Diag.NO_CORRELATION, "reason" to "toggle")
            }
        }, CHECK_DELAY_MS)
    }
}
