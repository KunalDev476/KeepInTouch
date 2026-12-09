package com.pragmaapps.keepintouch.data.notification

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

/** A live per-subscription call-state registration; closing it unregisters the callback. */
fun interface TelephonyRegistration {
    fun close()
}

/**
 * The few framework calls [PhoneCallStateTracker] needs, behind an interface so the tracker's
 * ownership, per-SIM and subscription-change logic can be tested with a fake. Every method may
 * throw (OEM telephony stacks do) - the tracker treats each throw as a failure of that one call.
 */
interface TelephonyGateway {
    fun hasPermission(): Boolean

    /** Active subscription ids; empty when there are none (or the list isn't available yet). */
    fun activeSubscriptionIds(): List<Int>

    /** Reports call-state changes for one subscription (or the default one for [SubscriptionManager.INVALID_SUBSCRIPTION_ID]). */
    fun registerCallState(subscriptionId: Int, onState: (Int) -> Unit): TelephonyRegistration

    /** Calls [onChange] whenever the active subscription list changes. Null if it can't be observed. */
    fun observeSubscriptionChanges(onChange: () -> Unit): TelephonyRegistration?
}

@Singleton
class AndroidTelephonyGateway @Inject constructor(
    @ApplicationContext private val context: Context
) : TelephonyGateway {

    override fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

    override fun activeSubscriptionIds(): List<Int> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return emptyList()
        return context.getSystemService(SubscriptionManager::class.java)
            ?.activeSubscriptionInfoList
            ?.map { it.subscriptionId }
            .orEmpty()
    }

    override fun registerCallState(subscriptionId: Int, onState: (Int) -> Unit): TelephonyRegistration {
        val base = context.getSystemService(TelephonyManager::class.java)
            ?: throw IllegalStateException("No TelephonyManager")
        val manager = if (subscriptionId == SubscriptionManager.INVALID_SUBSCRIPTION_ID) base else base.createForSubscriptionId(subscriptionId)
        val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) = onState(state)
        }
        manager.registerTelephonyCallback(context.mainExecutor, callback)
        return TelephonyRegistration { manager.unregisterTelephonyCallback(callback) }
    }

    override fun observeSubscriptionChanges(onChange: () -> Unit): TelephonyRegistration? {
        val subscriptions = context.getSystemService(SubscriptionManager::class.java) ?: return null
        val listener = object : SubscriptionManager.OnSubscriptionsChangedListener() {
            override fun onSubscriptionsChanged() = onChange()
        }
        subscriptions.addOnSubscriptionsChangedListener(context.mainExecutor, listener)
        return TelephonyRegistration { subscriptions.removeOnSubscriptionsChangedListener(listener) }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class TelephonyModule {
    @Binds
    abstract fun bindTelephonyGateway(impl: AndroidTelephonyGateway): TelephonyGateway
}
