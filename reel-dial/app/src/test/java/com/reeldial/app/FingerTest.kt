package com.reeldial.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FingerTest {
    private data class S(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val ms: Long, val first: Boolean, val last: Boolean)

    private class Fake : Finger.Screen {
        override val width = 1000
        override val height = 2000
        var time = 0L
        var bar: Finger.Bar? = Finger.Bar(0f, 1000f, 1800f, 0.4f)
        val strokes = mutableListOf<S>()
        var pending: S? = null
        override fun now() = time
        var slowAnswer: ((Finger.Bar?) -> Unit)? = null
        var slow = false
        override fun findProgressBar(answer: (Finger.Bar?) -> Unit) =
            if (slow) slowAnswer = answer else answer(bar)
        var taps = 0
        override fun doubleTap(x: Float, y: Float): Boolean {
            check(pending == null) { "two gestures at once" }
            assertTrue("finger is up", strokes.lastOrNull()?.last ?: true)
            taps++
            pending = S(x, y, x, y, 175, first = true, last = true)
            return true
        }
        override fun stroke(x0: Float, y0: Float, x1: Float, y1: Float, ms: Long, first: Boolean, last: Boolean): Boolean {
            check(pending == null) { "two strokes at once" }
            val before = strokes.lastOrNull()
            if (!first) assertEquals("continues where it left off", before!!.x1 to before.y1, x0 to y0)
            assertEquals("down only after a lift", before?.last ?: true, first)
            assertTrue("Android rejects a held stroke that doesn't move", first || last || x0 != x1 || y0 != y1)
            S(x0, y0, x1, y1, ms, first, last).let { strokes += it; pending = it }
            return true
        }
    }

    private val screen = Fake()
    private val finger = Finger(screen)

    private fun run(ms: Long) {
        val end = screen.time + ms
        while (true) {
            val s = screen.pending ?: break
            if (screen.time + s.ms > end) break
            screen.time += s.ms
            screen.pending = null
            finger.onStrokeDone()
        }
        screen.time = end
    }

    @Test fun `press flicks up straight away`() {
        finger.flick(1)
        val s = screen.strokes.single()
        assertTrue(s.first && s.last && s.y1 < s.y0)
        run(500)
        assertEquals(1, screen.strokes.size)
    }

    @Test fun `quick presses queue, but only a few`() {
        repeat(6) { finger.flick(-1) }
        run(2000)
        assertEquals(1 + Finger.MAX_WAITING, screen.strokes.size)
        assertTrue(screen.strokes.all { it.y1 > it.y0 })
    }

    @Test fun `2x keeps the finger still until toggled off`() {
        finger.toggleHold()
        run(5000)
        assertTrue(screen.strokes.none { it.last })
        assertTrue(screen.strokes.all { it.x1 == 880f && it.y1 in 700f..701f })
        finger.toggleHold()
        run(200)
        assertTrue(screen.strokes.last().last)
        assertEquals(null, screen.pending)
    }

    @Test fun `press during 2x lifts, then goes to the next reel, and 2x stays off`() {
        finger.toggleHold()
        run(1000)
        finger.flick(1)
        run(1000)
        val (lift, flick) = screen.strokes.takeLast(2)
        assertTrue(lift.last && !lift.first)
        assertTrue(flick.first && flick.last)
        assertFalse(finger.holding)
    }

    @Test fun `a spin is one drag that moves 5 percent a click, then lets go`() {
        repeat(4) { finger.seek(1); run(300) }
        finger.seek(-1)
        run(2000)
        assertEquals(1, screen.strokes.count { it.first })
        assertEquals(1, screen.strokes.count { it.last })
        assertEquals(400f, screen.strokes.first().x0, 0.1f)
        assertEquals(550f, screen.strokes.last().x1, 0.1f)
    }

    @Test fun `seeking stops at the ends`() {
        repeat(40) { finger.seek(1) }
        run(2000)
        assertEquals(1000f, screen.strokes.last().x1, 0f)
    }

    @Test fun `next turn after letting go starts from the reel's new position`() {
        finger.seek(1); run(2000)
        screen.bar = Finger.Bar(0f, 1000f, 1800f, 0.8f)
        finger.seek(1); run(2000)
        assertEquals(800f, screen.strokes.last { it.first }.x0, 0.1f)
    }

    @Test fun `no progress bar means no touch at all`() {
        screen.bar = null
        finger.seek(1)
        assertEquals(0, screen.strokes.size)
    }

    @Test fun `real touch wins and everything still works after`() {
        finger.toggleHold()
        run(300)
        screen.pending = null
        screen.strokes.clear()
        finger.onStrokeCancelled()
        assertFalse(finger.holding)
        assertEquals(0, screen.strokes.size)
        finger.flick(1)
        assertEquals(1, screen.strokes.size)
    }

    @Test fun `leaving Instagram lifts the finger`() {
        finger.toggleHold()
        run(300)
        finger.release()
        run(300)
        assertTrue(screen.strokes.last().last)
    }

    @Test fun `turning during 2x lifts, then drags the progress bar`() {
        finger.toggleHold()
        run(1000)
        finger.seek(1)
        run(2000)
        val drag = screen.strokes.last { it.first }
        assertEquals(400f to 1800f, drag.x0 to drag.y0)
        assertEquals(450f, screen.strokes.last().x1, 0.1f)
        assertTrue(screen.strokes.last().last)
    }

    @Test fun `press during a drag lets go and goes to the next reel at once`() {
        finger.seek(1)
        run(100)
        finger.flick(1)
        run(400)
        val (lift, flick) = screen.strokes.takeLast(2)
        assertTrue(lift.last && !lift.first)
        assertTrue(flick.first && flick.last && flick.y1 < flick.y0)
    }

    @Test fun `turning while a reel is sliding in is ignored`() {
        finger.flick(1)
        finger.seek(1)
        run(2000)
        assertEquals(1, screen.strokes.size)
    }

    @Test fun `turns made while the bar is still being found all count`() {
        screen.slow = true
        repeat(3) { finger.seek(1) }
        assertEquals(0, screen.strokes.size)
        screen.slowAnswer!!(screen.bar)
        run(2000)
        assertEquals(550f, screen.strokes.last().x1, 0.1f)
    }

    @Test fun `a bar found too late, after moving to another reel, is ignored`() {
        screen.slow = true
        finger.seek(1)
        finger.flick(1)
        run(1000)
        screen.slowAnswer!!(screen.bar)
        run(1000)
        assertEquals(1, screen.strokes.size)
    }

    @Test fun `like double taps once, and lifts first if 2x is on`() {
        finger.like()
        run(500)
        assertEquals(1, screen.taps)
        assertEquals(0, screen.strokes.size)
        finger.toggleHold()
        run(1000)
        finger.like()
        run(1000)
        assertEquals(2, screen.taps)
        assertFalse(finger.holding)
        finger.flick(1)
        assertTrue(screen.strokes.last().let { it.first && it.last })
    }

    @Test fun `a twist puts the reel back where it was and lets go quickly`() {
        finger.seek(1)
        run(300)
        finger.undoSeek()
        run(200)
        assertEquals(400f, screen.strokes.last().x1, 0.1f)
        assertTrue(screen.strokes.last().last)
        assertEquals(null, screen.pending)
    }

    @Test fun `scrolling stays inside the list`() {
        finger.scroll(1, 1000f, 1800f)
        finger.scroll(-1, 1000f, 1800f)
        run(1000)
        val (on, back) = screen.strokes
        assertTrue(on.y1 < on.y0 && back.y1 > back.y0)
        assertTrue(screen.strokes.all { it.y0 in 1000f..1800f && it.y1 in 1000f..1800f })
    }
}
