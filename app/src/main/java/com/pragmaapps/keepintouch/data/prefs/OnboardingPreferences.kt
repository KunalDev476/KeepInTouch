package com.pragmaapps.keepintouch.data.prefs

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

private const val PREFS_NAME = "onboarding_preferences"
private const val KEY_COMPLETED = "onboarding_completed"
private const val KEY_CALL_SCREENING_OFFERED = "call_screening_offered"
private const val KEY_WALKTHROUGH_COMPLETED = "walkthrough_completed"

@Singleton
class OnboardingPreferences @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _completed = MutableStateFlow(prefs.getBoolean(KEY_COMPLETED, false))
    val completed: StateFlow<Boolean> = _completed.asStateFlow()

    fun markCompleted() {
        prefs.edit().putBoolean(KEY_COMPLETED, true).apply()
        _completed.value = true
    }

    /** Whether the one-time optional call-screening page has been shown (granted or skipped). */
    val callScreeningOffered: Boolean
        get() = prefs.getBoolean(KEY_CALL_SCREENING_OFFERED, false)

    fun markCallScreeningOffered() {
        prefs.edit().putBoolean(KEY_CALL_SCREENING_OFFERED, true).apply()
    }

    private val _walkthroughCompleted = MutableStateFlow(prefs.getBoolean(KEY_WALKTHROUGH_COMPLETED, false))

    /** Whether the in-app feature tour has been finished or skipped. Separate from [completed] (permissions). */
    val walkthroughCompleted: StateFlow<Boolean> = _walkthroughCompleted.asStateFlow()

    fun markWalkthroughCompleted() {
        prefs.edit().putBoolean(KEY_WALKTHROUGH_COMPLETED, true).apply()
        _walkthroughCompleted.value = true
    }

    /** Makes the tour start again (Settings > Replay app tour). */
    fun resetWalkthrough() {
        prefs.edit().putBoolean(KEY_WALKTHROUGH_COMPLETED, false).apply()
        _walkthroughCompleted.value = false
    }
}
