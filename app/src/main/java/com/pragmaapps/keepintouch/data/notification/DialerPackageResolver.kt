package com.pragmaapps.keepintouch.data.notification

import android.content.Context
import android.os.SystemClock
import android.telecom.TelecomManager
import com.pragmaapps.keepintouch.data.diagnostics.Diag
import com.pragmaapps.keepintouch.data.diagnostics.DiagEvent
import com.pragmaapps.keepintouch.data.diagnostics.DiagStage
import com.pragmaapps.keepintouch.data.logging.AppLogger
import com.pragmaapps.keepintouch.data.logging.CrashReporter
import com.pragmaapps.keepintouch.data.logging.DialerLookupFailed

/**
 * The package currently handling phone calls. TelecomManager.getDefaultDialerPackage() is a plain
 * public query that needs no dangerous permission. It changes when the user picks another dialer,
 * so it is re-read when the system says it changed (KeepInTouchApplication listens for
 * ACTION_DEFAULT_DIALER_CHANGED) and whenever the cached value gets old.
 */
object DialerPackageResolver {
    private const val STALE_AFTER_MS = 10 * 60 * 1000L

    enum class Why { LISTENER_CONNECTED, DIALER_CHANGED, STALE_CACHE, PROCESS_START }

    @Volatile
    var current: String? = null
        private set

    @Volatile
    private var resolvedAtElapsed = Long.MIN_VALUE

    fun refresh(context: Context, why: Why): String? {
        val resolved = try {
            (context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager)?.defaultDialerPackage
        } catch (t: Throwable) {
            AppLogger.e("DialerResolver", "Could not resolve default dialer package", t)
            CrashReporter.report(DialerLookupFailed(t))
            return current
        }
        val changed = resolved != current
        current = resolved
        resolvedAtElapsed = SystemClock.elapsedRealtime()
        Diag.log(DiagStage.LISTENER, DiagEvent.DIALER_RESOLVED, Diag.NO_CORRELATION, "why" to why, "resolved" to (resolved != null), "changed" to changed)
        return resolved
    }

    fun refreshIfStale(context: Context) {
        if (SystemClock.elapsedRealtime() - resolvedAtElapsed >= STALE_AFTER_MS) refresh(context, Why.STALE_CACHE)
    }
}
