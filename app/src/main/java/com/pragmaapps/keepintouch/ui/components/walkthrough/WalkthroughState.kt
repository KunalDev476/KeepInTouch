package com.pragmaapps.keepintouch.ui.components.walkthrough

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect

/**
 * One page of the tour.
 *
 * @param targetId the element to highlight (null = a centered message).
 * @param waitsFor if set, the user must do the highlighted action themselves: taps pass through the
 *   highlight, "Next" is hidden, and the step advances when [WalkthroughState.notify] gets this event.
 * @param hint short call to action shown in the card for such steps.
 * @param inSheet the step lives inside the schedule bottom sheet (its own window), so it's drawn there.
 * @param touchThrough taps (and scrolls) pass through the highlight, but Next stays available - for
 *   "try it yourself" steps that don't need to wait for a particular action.
 * @param chapter the part of the story this step belongs to, shown above the title.
 * @param skipWhen true when the step is already satisfied (e.g. "tap Today" while on Today), so
 *   moving forward or back steps over it rather than showing it for a blink.
 */
data class WalkthroughStep(
    val id: String,
    val title: String,
    val description: String,
    val targetId: String? = null,
    val hint: String? = null,
    val waitsFor: String? = null,
    val inSheet: Boolean = false,
    val touchThrough: Boolean = false,
    val chapter: String = "",
    val skipWhen: (() -> Boolean)? = null,
    /** Drawn by [WalkthroughDialogTip] inside a dialog, not by the overlay. */
    val inDialog: Boolean = false,
    /** False where the previous step's screen or dialog is no longer there to go back to. */
    val canGoBack: Boolean = true
)

/** How the tour ended, so the caller can record it. */
enum class WalkthroughEnd { FINISHED, SKIPPED }

/** Tour progress plus the on-screen bounds of every highlightable element. */
class WalkthroughState(
    initialSteps: List<WalkthroughStep>,
    private val onEnd: (WalkthroughEnd) -> Unit = {}
) {
    var steps by mutableStateOf(initialSteps)
        private set

    var index by mutableIntStateOf(-1)
        private set

    val active: Boolean get() = index in steps.indices
    val current: WalkthroughStep? get() = steps.getOrNull(index)
    val isFirst: Boolean get() = index == 0
    val isLast: Boolean get() = index == steps.lastIndex

    /** The contact the user picked to practise on, so later steps can highlight their schedule. */
    var focusKey: String? = null

    /** Where the progress bar last stood, so each new card fills on from there. */
    var shownProgress = 0f

    /** Bounds in window coordinates, keyed by target id; filled in and removed by [walkthroughTarget]. */
    val targets = mutableStateMapOf<String, Rect>()

    fun start() {
        if (steps.isNotEmpty()) index = 0
    }

    fun next() {
        if (!active) return
        if (isLast) {
            end(WalkthroughEnd.FINISHED)
            return
        }
        index++
        while (!isLast && current?.skipWhen?.invoke() == true) index++
    }

    fun back() {
        if (!active || index == 0 || current?.canGoBack == false) return
        index--
        while (index > 0 && current?.skipWhen?.invoke() == true) index--
    }

    fun skip() {
        if (active) end(WalkthroughEnd.SKIPPED)
    }

    /** The user did something the tour may be waiting for. */
    fun notify(event: String) {
        if (current?.waitsFor == event) next()
    }

    fun jumpTo(id: String) {
        val i = steps.indexOfFirst { it.id == id }
        if (active && i >= 0) index = i
    }

    /** Drops step [id] and everything after it, putting [replacement] there instead. */
    fun replaceFrom(id: String, replacement: List<WalkthroughStep>) {
        val i = steps.indexOfFirst { it.id == id }
        if (i < 0) return
        steps = steps.take(i) + replacement
        if (active) index = i
    }

    private fun end(how: WalkthroughEnd) {
        index = -1
        onEnd(how)
    }
}
