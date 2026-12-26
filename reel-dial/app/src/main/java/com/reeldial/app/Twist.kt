package com.reeldial.app

/**
 * Spots a quick twist there and back, starting from rest. An ordinary seek that is corrected
 * later, or that reverses after a longer spin, doesn't count.
 */
class Twist {
    private var direction = 0
    private var startedAt = 0L
    private var lastAt = -REST_MS - 1

    /** Feed every dial click. True when this one completes a twist. */
    fun onClick(click: Int, now: Long): Boolean {
        val fromRest = now - lastAt > REST_MS
        lastAt = now
        if (fromRest) {
            direction = click
            startedAt = now
            return false
        }
        if (direction == 0 || click == direction) return false
        direction = 0                         // only the first change of direction can count
        return now - startedAt <= TWIST_MS
    }

    companion object {
        const val REST_MS = 800L
        /** The buds report at most a click every ~0.3 s, so this is two or three clicks. */
        const val TWIST_MS = 900L
    }
}
