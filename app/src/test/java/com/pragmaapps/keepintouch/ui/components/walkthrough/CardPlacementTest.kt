package com.pragmaapps.keepintouch.ui.components.walkthrough

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CardPlacementTest {
    private fun place(top: Float, bottom: Float, card: Float = 250f, screen: Float = 800f) =
        placeCard(top, bottom, card, minY = 20f, maxBottom = screen, gap = 16f, minHole = 160f)

    private fun CardSpot.coversHole(card: Float = 250f) =
        cardTop < holeBottom && cardTop + minOf(card, cardMaxHeight) > holeTop

    @Test fun sitsBelowAFieldNearTheTop() {
        val s = place(100f, 160f)
        assertEquals(176f, s.cardTop, 0f)
        assertTrue(!s.coversHole())
    }

    @Test fun sitsAboveAFieldNearTheBottom() {
        val s = place(700f, 760f)
        assertEquals(434f, s.cardTop, 0f)
        assertTrue(!s.coversHole())
    }

    @Test fun trimsABigTargetInsteadOfCoveringIt() {
        val s = place(200f, 750f)
        assertEquals(550f, s.cardTop, 0f)
        assertEquals(534f, s.holeBottom, 0f)
        assertTrue(!s.coversHole())
    }

    @Test fun capsItsHeightWhenThereIsNoRoom() {
        val s = place(200f, 260f, card = 400f, screen = 500f)
        assertTrue(s.cardMaxHeight < 400f)
        assertTrue(!s.coversHole(400f))
    }
}
