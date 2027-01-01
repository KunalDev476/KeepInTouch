package com.pragmaapps.keepintouch.ui.components.walkthrough

/** Where the tour card goes, and which part of the target stays highlighted. All in pixels. */
data class CardSpot(val cardTop: Float, val cardMaxHeight: Float, val holeTop: Float, val holeBottom: Float)

/**
 * Keeps the card off the highlight. In order: above or below the target (the roomier side that fits);
 * else, for a big target such as a list, at the bottom with the highlight trimmed to end above it;
 * else on the roomier side with its height capped, so it scrolls.
 */
fun placeCard(
    targetTop: Float,
    targetBottom: Float,
    cardHeight: Float,
    minY: Float,
    maxBottom: Float,
    gap: Float,
    minHole: Float
): CardSpot {
    val above = targetTop - gap - minY
    val below = maxBottom - targetBottom - gap
    val fitsAbove = cardHeight <= above
    val fitsBelow = cardHeight <= below
    if (fitsAbove || fitsBelow) {
        val useAbove = fitsAbove && (!fitsBelow || above > below)
        val top = if (useAbove) targetTop - gap - cardHeight else targetBottom + gap
        return CardSpot(top, if (useAbove) above else below, targetTop, targetBottom)
    }
    val dockedTop = maxBottom - cardHeight
    if (dockedTop - gap - targetTop >= minHole) {
        return CardSpot(dockedTop, cardHeight, targetTop, minOf(targetBottom, dockedTop - gap))
    }
    return if (above > below) {
        CardSpot(minY, above.coerceAtLeast(0f), targetTop, targetBottom)
    } else {
        CardSpot(targetBottom + gap, below.coerceAtLeast(0f), targetTop, targetBottom)
    }
}
