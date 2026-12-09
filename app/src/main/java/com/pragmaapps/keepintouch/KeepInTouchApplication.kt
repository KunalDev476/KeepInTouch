package com.pragmaapps.keepintouch

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import android.telecom.TelecomManager
import com.pragmaapps.keepintouch.data.diagnostics.Anomaly
import com.pragmaapps.keepintouch.data.diagnostics.AnomalyReason
import com.pragmaapps.keepintouch.data.diagnostics.AnomalyReporter
import com.pragmaapps.keepintouch.data.diagnostics.DeviceInfo
import com.pragmaapps.keepintouch.data.diagnostics.Diag
import com.pragmaapps.keepintouch.data.diagnostics.DiagEvent
import com.pragmaapps.keepintouch.data.diagnostics.DiagStage
import com.pragmaapps.keepintouch.data.diagnostics.ProcessingStage
import com.pragmaapps.keepintouch.data.logging.AppAnalytics
import com.pragmaapps.keepintouch.data.logging.AppLogger
import com.pragmaapps.keepintouch.data.logging.CrashReporter
import com.pragmaapps.keepintouch.data.notification.CallEventQueue
import com.pragmaapps.keepintouch.data.notification.CallEventRecovery
import com.pragmaapps.keepintouch.data.notification.DialerPackageResolver
import com.pragmaapps.keepintouch.data.notification.PhoneCallStateTracker
import com.pragmaapps.keepintouch.data.notification.QueuedEvent
import com.pragmaapps.keepintouch.data.notification.TrackerOwner
import com.pragmaapps.keepintouch.data.notification.TrackerReason
import com.pragmaapps.keepintouch.data.reminder.ReminderNotifications
import com.pragmaapps.keepintouch.notification.ListenerRecovery
import com.pragmaapps.keepintouch.notification.RebindReason
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The single owner of everything call detection needs to stay alive for the whole process:
 *  - the telephony tracker is registered here (other components only call ensureRegistered),
 *  - one collector hands every ended call session to the ordered [CallEventQueue],
 *  - the queue runs here, so work survives the notification listener being destroyed,
 *  - unfinished events from a previous process are recovered before the queue starts, and
 *  - a light periodic pass retries due events, closes episodes that lost their end signal and
 *    re-attempts any tracker registration that failed.
 */
@HiltAndroidApp
class KeepInTouchApplication : Application() {

    @Inject lateinit var phoneCallStateTracker: PhoneCallStateTracker
    @Inject lateinit var callEventQueue: CallEventQueue
    @Inject lateinit var callEventRecovery: CallEventRecovery

    private val processScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        Diag.install(this)
        CrashReporter.init(this)
        AppAnalytics.init(this)
        ReminderNotifications.ensureChannel(this)
        Diag.log(DiagStage.LIFECYCLE, DiagEvent.PROCESS_STARTED)
        registerDefaultDialerWatcher()
        // The phone may have unbound the listener while the process was dead; ask for it back.
        ListenerRecovery.ensureConnected(this, RebindReason.PROCESS_START)

        processScope.launch {
            DeviceInfo.loadOemVersion()
            CrashReporter.refreshDeviceState()
            DialerPackageResolver.refresh(this@KeepInTouchApplication, DialerPackageResolver.Why.PROCESS_START)
        }

        // One collector for the whole process, whoever registered call-state tracking. The tracker
        // buffers without limit, so a session ended before this starts collecting is still delivered.
        processScope.launch {
            phoneCallStateTracker.sessions.collect { session ->
                val accepted = callEventQueue.offer(QueuedEvent.SessionEnded(session, System.currentTimeMillis(), SystemClock.elapsedRealtime()))
                if (!accepted) AnomalyReporter.report(Anomaly.SESSION_HANDOFF_FAILED, AnomalyReason.CHANNEL_REJECTED, ProcessingStage.QUEUE)
            }
        }

        processScope.launch {
            phoneCallStateTracker.ensureRegistered(TrackerOwner.APPLICATION, TrackerReason.PROCESS_START)
            // Unfinished work from a process that died goes first, before the live queue starts.
            guarded("startup recovery") { callEventRecovery.recover(atStartup = true) }
            launch { callEventQueue.run() }
            while (true) {
                delay(MAINTENANCE_INTERVAL_MS)
                guarded("maintenance") {
                    phoneCallStateTracker.ensureRegistered(TrackerOwner.RETRY, TrackerReason.RETRY_FAILED_SUBSCRIPTION)
                    callEventRecovery.recover(atStartup = false)
                    callEventQueue.offer(QueuedEvent.Reconcile(null, System.currentTimeMillis(), SystemClock.elapsedRealtime()))
                }
            }
        }
    }

    private suspend fun guarded(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            AppLogger.e("KeepInTouchApp", "$what failed", t)
            AnomalyReporter.report(Anomaly.STAGE_EXCEPTION, AnomalyReason.EXCEPTION_THROWN, ProcessingStage.RECOVERY, cause = t)
        }
    }

    /** The default dialer is part of what the notification filter recognizes - re-read it the moment the user changes it. */
    private fun registerDefaultDialerWatcher() {
        try {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    DialerPackageResolver.refresh(context, DialerPackageResolver.Why.DIALER_CHANGED)
                }
            }
            registerReceiver(receiver, IntentFilter(TelecomManager.ACTION_DEFAULT_DIALER_CHANGED), Context.RECEIVER_NOT_EXPORTED)
        } catch (t: Throwable) {
            AppLogger.e("KeepInTouchApp", "Could not watch for default dialer changes", t)
        }
    }

    private companion object {
        const val MAINTENANCE_INTERVAL_MS = 15 * 60 * 1000L
    }
}
