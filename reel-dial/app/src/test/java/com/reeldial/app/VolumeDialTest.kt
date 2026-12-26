package com.reeldial.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.floor
import kotlin.math.roundToInt

class VolumeDialTest {
    /** Buds with 16 volume steps talking to a phone with [max] steps, rounding as Android does. */
    private class Pair(val max: Int, start: Int) {
        var phone = start
        private var step = 0
        init { set(start) }
        fun set(v: Int) { phone = v; step = (floor(v * 127.0 / max) * 16 / 127).roundToInt() }
        fun click(d: Int) {
            step = (step + d).coerceIn(0, 16)
            phone = ((step * 127.0 / 16).roundToInt() * max / 127.0).roundToInt()
        }
    }

    @Test fun `every click counts once, both ways, at every volume on common phones`() {
        for (max in listOf(15, 16, 25, 30, 150, 160)) for (start in 1..max) {
            var now = 1000L
            val dial = VolumeDial(max)
            val pair = Pair(max, start)
            dial.start(start, now)
            pair.set(dial.anchor)
            assertTrue("max $max start $start", kotlin.math.abs(dial.anchor - start) <= maxOf(2, max / 8))
            val turns = listOf(1, 1, 1, -1, -1, 1, -1, -1, -1, -1, 1)
            val seen = mutableListOf<Int>()
            for (t in turns) {
                now += 280                       // the buds' fastest rate
                pair.click(t)
                val c = dial.onVolume(pair.phone, now)
                if (c != 0) seen += c
                if (dial.putBack) pair.set(dial.anchor)
                repeat(9) { i -> assertEquals(0, dial.onVolume(pair.phone, now + 30L * (i + 1))) }
            }
            assertEquals("max $max start $start", turns, seen)
            assertEquals(dial.anchor, pair.phone)
        }
    }

    @Test fun `late or off-by-one replies after putting the volume back are not clicks`() {
        val dial = VolumeDial(16)
        dial.start(8, 0)
        assertEquals(1, dial.onVolume(9, 1000))
        assertEquals(0, dial.onVolume(9, 1030))
        assertEquals(0, dial.onVolume(7, 1090))
        assertEquals(0, dial.onVolume(7, 1300))
        assertEquals(1, dial.onVolume(8, 1400))
    }

    @Test fun `muted stays muted`() {
        val dial = VolumeDial(15)
        dial.start(0, 0)
        assertEquals(0, dial.anchor)
        assertFalse(dial.putBack)
    }

    @Test fun `volume keys can go all the way up and down`() {
        for (max in listOf(15, 16, 25)) {
            val dial = VolumeDial(max)
            dial.start(1, 0)
            var v = dial.anchor
            repeat(max * 2) { dial.start(minOf(v + 1, max), 0); v = dial.anchor }
            assertTrue("up to $v of $max", v >= max - 2)
            repeat(max * 2) { dial.start(maxOf(v - 1, 0), 0); v = dial.anchor }
            assertEquals(0, v)
        }
    }

    @Test fun `the phone's volume button is kept, and the dial still works after it`() {
        val dial = VolumeDial(16)
        dial.start(6, 0)
        assertEquals(1, dial.onVolume(7, 1000))
        assertTrue(dial.putBack)
        assertEquals(0, dial.onVolume(6, 1300))
        // Button pressed: 6 becomes 8. Not a turn, and not put back.
        for ((now, volume) in listOf(2000L to 6, 2030L to 7, 2060L to 8)) {
            assertEquals(0, dial.onVolume(volume, now, phoneButton = true))
            assertFalse(dial.putBack)
        }
        assertEquals(0, dial.onVolume(8, 3100))
        assertFalse(dial.putBack)
        assertEquals(8, dial.userVolume)
        assertEquals(-1, dial.onVolume(7, 3400))
        assertEquals(8, dial.anchor)
    }

    @Test fun `a click lost while the volume is being put back doesn't leave it changed`() {
        val dial = VolumeDial(15)
        dial.start(8, 0)
        val anchor = dial.anchor
        var volume = anchor + 1
        assertEquals(1, dial.onVolume(volume, 1000))
        volume = anchor
        var now = 1000L
        while (now < 2500) {
            now += 30
            if (now == 1150L) volume = anchor + 1       // too soon after the last one to count
            assertEquals(0, dial.onVolume(volume, now))
            if (dial.putBack) volume = dial.anchor
        }
        assertEquals(anchor, volume)
    }

    @Test fun `buds that can't hit the exact volume are only asked a few times`() {
        val dial = VolumeDial(15)
        dial.start(8, 0)
        dial.onVolume(dial.anchor + 1, 1000)
        var asked = 0
        for (now in 1030L..20_000L step 30) {
            assertEquals(0, dial.onVolume(dial.anchor - 1, now))
            if (dial.putBack) asked++
        }
        assertEquals(3, asked)
        assertEquals(1, dial.onVolume(dial.anchor, 21_000))
    }

    /** Spins the dial up with buds that keep their own volume. Returns the clicks used, or null if never refused. */
    private fun clicksUntilRefused(max: Int, phoneShowsIt: Boolean): Int? {
        val dial = VolumeDial(max)
        dial.start(max / 2, 0)
        val step = max / 16.0
        var now = 1000L
        for (click in 1..8) {
            var volume = (dial.anchor + click * step).roundToInt()
            repeat(10) {
                dial.onVolume(volume, now)
                if (dial.refused) return click
                if (dial.putBack && !phoneShowsIt) volume = dial.anchor
                now += 30
            }
        }
        return null
    }

    @Test fun `gives up quickly when the buds keep their own volume`() {
        for (max in listOf(15, 16, 25, 30, 150)) for (shows in listOf(true, false)) {
            val clicks = clicksUntilRefused(max, shows)
            assertTrue("max $max shows $shows: $clicks", clicks in 3..5)
        }
    }

    @Test fun `buds that are only slow to go back are fine`() {
        val dial = VolumeDial(25)
        dial.start(12, 0)
        val a = dial.anchor
        var now = 1000L
        // Every other click still sits on top of the one before it.
        for (volume in listOf(a + 2, a + 3, a + 2, a + 3, a + 2, a + 3)) {
            assertEquals(1, dial.onVolume(volume, now))
            repeat(9) { dial.onVolume(a, now + 30L * (it + 1)) }
            now += 300
        }
        assertFalse(dial.refused)
    }
}
