package com.reeldial.app

import org.junit.Assert.assertEquals
import org.junit.Test

class TwistTest {
    /** Times are gaps since the click before. Returns which clicks completed a twist. */
    private fun twists(vararg clicks: Pair<Long, Int>): List<Int> {
        val twist = Twist()
        var now = 5000L
        return clicks.mapIndexedNotNull { i, (gap, c) -> now += gap; if (twist.onClick(c, now)) i else null }
    }

    @Test fun `there and back, either way`() {
        assertEquals(listOf(1), twists(2000L to 1, 300L to -1))
        assertEquals(listOf(1), twists(2000L to -1, 450L to 1))
        assertEquals(listOf(2), twists(2000L to 1, 300L to 1, 300L to -1))
    }

    @Test fun `ordinary seeking is not a twist`() {
        assertEquals(emptyList<Int>(), twists(2000L to 1, 300L to 1, 300L to 1, 300L to 1))
        assertEquals("reversing after a spin", emptyList<Int>(), twists(2000L to 1, 300L to 1, 300L to 1, 400L to -1))
        assertEquals("slow correction", emptyList<Int>(), twists(2000L to 1, 1000L to -1))
    }

    @Test fun `one twist opens comments once, and the next needs a rest first`() {
        assertEquals(listOf(1), twists(2000L to 1, 300L to -1, 300L to 1, 300L to -1))
        assertEquals(listOf(1, 3), twists(2000L to 1, 300L to -1, 1500L to 1, 300L to -1))
    }
}
