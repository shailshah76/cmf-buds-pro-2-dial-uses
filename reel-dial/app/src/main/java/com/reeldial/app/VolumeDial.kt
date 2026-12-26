package com.reeldial.app

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Turns volume changes made by the buds into dial clicks, and says which volume to put back.
 *
 * The buds only ever report "volume is now X", one step at a time, at most once every ~270 ms.
 * After each click the volume goes straight back to [anchor], so it never drifts. The buds
 * may answer that with late or slightly-off reports, so anything seen within [SETTLE_MS] is
 * treated as an echo and not as a click. If that leaves the volume off, it is put back again
 * once the dial has been still for [STILL_MS].
 *
 * The phone's own volume buttons still work: a change they make is kept.
 */
class VolumeDial(private val max: Int) {
    /** The volume we keep putting back. */
    var anchor = 0
        private set

    /** What the user last chose, to restore when giving the dial back. */
    var userVolume = 0
        private set

    /** True if the volume needs setting to [anchor] after the last call. */
    var putBack = false
        private set

    /** True once the buds have shown that they won't go back to [anchor], so turning has to stop. */
    var refused = false
        private set

    private var farClicks = 0
    private var phoneButtonUsed = false
    private var baseline = 0
    private var settleUntil = 0L
    private var lastClickAt = 0L
    private var fixesLeft = 0

    fun start(current: Int, now: Long) {
        userVolume = current
        // If the volume was just turned up, round up, so the phone's volume buttons never get stuck.
        anchor = pickAnchor(current, max, preferLouder = anchor in 1 until current)
        baseline = anchor
        lastClickAt = now
        fixesLeft = MAX_FIXES
        farClicks = 0
        putBack = anchor != current
        settleUntil = if (putBack) now + SETTLE_MS else 0L
    }

    /**
     * Feed the volume as read now. Returns +1 or -1 for a click, else 0.
     * [phoneButton]: the phone's own volume button is down or was just used.
     */
    fun onVolume(volume: Int, now: Long, phoneButton: Boolean = false): Int {
        putBack = false
        if (refused) return 0
        if (phoneButton) {
            phoneButtonUsed = true
            return 0
        }
        if (phoneButtonUsed) {
            phoneButtonUsed = false
            if (volume != baseline) start(volume, now)
            return 0
        }
        if (now < settleUntil) {
            baseline = volume
            return 0
        }
        if (volume == baseline) {
            if (volume != anchor && fixesLeft > 0 && now - lastClickAt >= STILL_MS) {
                fixesLeft--
                settleUntil = now + SETTLE_MS
                putBack = true
            }
            return 0
        }
        val direction = if (volume > baseline) 1 else -1
        // One click is one of the buds' steps. Further away means earlier clicks are still there.
        farClicks = if (abs(volume - anchor) > 2.6 * maxOf(1.0, max.toDouble() / BUDS_STEPS)) farClicks + 1 else 0
        if (farClicks >= 2) {
            refused = true
            return 0
        }
        baseline = anchor
        settleUntil = now + SETTLE_MS
        lastClickAt = now
        fixesLeft = MAX_FIXES
        putBack = true
        return direction
    }

    companion object {
        /** Shorter than the buds' fastest gap between two reports (~270 ms). */
        const val SETTLE_MS = 220L
        const val STILL_MS = 500L
        /** The buds may be unable to hit the exact volume, so don't argue with them forever. */
        private const val MAX_FIXES = 3
        private const val AVRCP_MAX = 127
        private const val BUDS_STEPS = 16

        /**
         * The buds have 16 volume steps and most phones have 15, so at some volumes a click
         * doesn't move the phone's volume at all. This finds the nearest volume where a click in either direction shows up. Muted stays muted.
         */
        fun pickAnchor(current: Int, max: Int, preferLouder: Boolean = false): Int {
            if (current <= 0) return 0
            for (distance in 0..max) {
                val first = if (preferLouder) distance else -distance
                for (candidate in intArrayOf(current + first, current - first)) {
                    if (candidate in 1 until max && worksBothWays(candidate, max)) return candidate
                }
            }
            return current.coerceIn(1, maxOf(1, max - 1))
        }

        private fun worksBothWays(volume: Int, max: Int): Boolean {
            // Same rounding as Android's AvrcpVolumeManager.
            val sent = floor(volume.toDouble() * AVRCP_MAX / max)
            val step = (sent * BUDS_STEPS / AVRCP_MAX).roundToInt()
            if (step < 1 || step >= BUDS_STEPS) return false
            return phoneVolume(step + 1, max) > volume && phoneVolume(step - 1, max) < volume
        }

        private fun phoneVolume(budsStep: Int, max: Int): Int {
            val raw = (budsStep.toDouble() * AVRCP_MAX / BUDS_STEPS).roundToInt()
            return (raw.toDouble() * max / AVRCP_MAX).roundToInt()
        }
    }
}
