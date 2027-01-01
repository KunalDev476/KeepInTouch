package com.pragmaapps.keepintouch.ui.components.walkthrough

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WalkthroughStateTest {
    private val steps = listOf("a", "b", "c").map { WalkthroughStep(it, it, it) }
    private val ends = mutableListOf<WalkthroughEnd>()
    private fun state() = WalkthroughState(steps) { ends += it }.also { ends.clear() }

    @Test fun inactiveUntilStarted() {
        val s = state()
        assertFalse(s.active)
        s.next(); s.back(); s.skip()
        assertTrue(ends.isEmpty())
    }

    @Test fun nextAndBackMoveWithinBounds() {
        val s = state(); s.start()
        s.back(); assertEquals(0, s.index)
        s.next(); s.next(); assertEquals(2, s.index)
        s.back(); assertEquals(1, s.index)
    }

    @Test fun nextOnLastFinishes() {
        val s = state(); s.start(); s.next(); s.next(); s.next()
        assertFalse(s.active)
        assertEquals(listOf(WalkthroughEnd.FINISHED), ends)
    }

    @Test fun skipEndsAsSkipped() {
        val s = state(); s.start(); s.next(); s.skip()
        assertFalse(s.active)
        assertEquals(listOf(WalkthroughEnd.SKIPPED), ends)
    }
}

class WalkthroughStateInteractiveTest {
    private val steps = listOf(
        WalkthroughStep("a", "a", "a"),
        WalkthroughStep("pick", "p", "p", waitsFor = "opened"),
        WalkthroughStep("c", "c", "c")
    )

    @Test fun notifyAdvancesOnlyOnMatchingEvent() {
        val s = WalkthroughState(steps); s.start(); s.next()
        s.notify("other"); assertEquals(1, s.index)
        s.notify("opened"); assertEquals(2, s.index)
    }

    @Test fun jumpToMovesToStep() {
        val s = WalkthroughState(steps); s.start(); s.next(); s.next()
        s.jumpTo("pick"); assertEquals(1, s.index)
    }

    @Test fun replaceFromSwapsTheTail() {
        val s = WalkthroughState(steps); s.start(); s.next()
        s.replaceFrom("pick", listOf(WalkthroughStep("none", "n", "n")))
        assertEquals(2, s.steps.size)
        assertEquals("none", s.current?.id)
        assertTrue(s.isLast)
    }
}

class WalkthroughStateSkipTest {
    private var onToday = true
    private val steps = listOf(
        WalkthroughStep("welcome", "w", "w"),
        WalkthroughStep("go_today", "g", "g", skipWhen = { onToday }),
        WalkthroughStep("today", "t", "t")
    )

    @Test fun nextStepsOverSatisfiedSteps() {
        val s = WalkthroughState(steps); s.start(); s.next()
        assertEquals("today", s.current?.id)
    }

    @Test fun backStepsOverSatisfiedSteps() {
        val s = WalkthroughState(steps); s.start(); s.next(); s.back()
        assertEquals("welcome", s.current?.id)
    }

    @Test fun unsatisfiedStepIsShown() {
        onToday = false
        val s = WalkthroughState(steps); s.start(); s.next()
        assertEquals("go_today", s.current?.id)
    }
}

class WalkthroughStateNoBackTest {
    @Test fun backDoesNothingOnAOneWayStep() {
        val s = WalkthroughState(listOf(WalkthroughStep("a", "a", "a"), WalkthroughStep("b", "b", "b", canGoBack = false)))
        s.start(); s.next(); s.back()
        assertEquals("b", s.current?.id)
    }
}
