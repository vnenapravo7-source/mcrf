package org.mcrf.client

import org.junit.Assert.assertEquals
import org.junit.Test

class ExpressivePageSwipeTest {
    @Test fun dragUsesPhysicalDistanceAndAllowsOnlySmallResistanceAtTheOuterEdge() {
        assertEquals(-213f, ExpressivePageSwipe.limit(-213f, 500f, false, true), 0f)
        assertEquals(213f, ExpressivePageSwipe.limit(213f, 500f, true, false), 0f)
        assertEquals(-75f, ExpressivePageSwipe.limit(-213f, 500f, true, false), 0f)
        assertEquals(75f, ExpressivePageSwipe.limit(213f, 500f, false, true), 0f)
        assertEquals(-500f, ExpressivePageSwipe.limit(-550f, 500f, true, true), 0f)
    }

    @Test fun releaseUsesHalfPageOrAQuickFlingInTheDraggedDirection() {
        assertEquals(0, ExpressivePageSwipe.destination(-249f, 500f, 0f))
        assertEquals(-1, ExpressivePageSwipe.destination(-250f, 500f, 0f))
        assertEquals(1, ExpressivePageSwipe.destination(45f, 500f, 660f))
        assertEquals(0, ExpressivePageSwipe.destination(45f, 500f, -660f))
    }

    @Test fun settlingStartsAtTheFingerAndPreservesReleaseVelocity() {
        val from = -180f
        val to = -500f
        val velocity = -700f
        val step = .0001f
        val first = ExpressivePageSwipe.springPosition(from, to, velocity, 0f)
        val second = ExpressivePageSwipe.springPosition(from, to, velocity, step)
        assertEquals(from, first, 0f)
        assertEquals(velocity, (second - first) / step, 10f)
        assertEquals(to, ExpressivePageSwipe.springPosition(from, to, velocity, .48f), .7f)
    }
}
