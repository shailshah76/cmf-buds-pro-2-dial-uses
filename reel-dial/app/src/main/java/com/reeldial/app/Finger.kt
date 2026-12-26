package com.reeldial.app

/**
 * One virtual finger. It does one thing at a time: flick to another reel, double tap to like, scroll
 * comments, hold for 2x, or drag the progress bar. A hold or drag is a chain of short strokes with the finger kept down, so it
 * can go on for as long as needed and still react within a few hundredths of a second.
 *
 * Everything runs on the main thread. [Screen.stroke] and [Screen.doubleTap]
 * must call [onStrokeDone] or [onStrokeCancelled] exactly once each time.
 */
class Finger(private val screen: Screen) {
    interface Screen {
        val width: Int
        val height: Int
        fun now(): Long
        /** Looks for the progress bar without blocking, then answers on the main thread. */
        fun findProgressBar(answer: (Bar?) -> Unit)
        /** [first]: finger goes down. [last]: finger lifts at the end. Returns false if refused. */
        fun stroke(x0: Float, y0: Float, x1: Float, y1: Float, ms: Long, first: Boolean, last: Boolean): Boolean
        fun doubleTap(x: Float, y: Float): Boolean
    }

    /** [fraction] is how far through the reel we are, 0..1. */
    data class Bar(val left: Float, val right: Float, val y: Float, val fraction: Float)

    private enum class Step { NEXT, PREVIOUS, LIKE, SCROLL_ON, SCROLL_BACK }
    private enum class Mode { IDLE, FLICK, TAP, HOLD, DRAG, LIFTING }

    private var mode = Mode.IDLE
    private val steps = ArrayDeque<Step>()
    private var listTop = 0f
    private var listBottom = 0f
    private var bar: Bar? = null
    private var x = 0f
    private var y = 0f
    private var rocked = false
    private var startX = 0f
    private var targetX = 0f
    private var lastTurn = 0L
    private var search = 0            // counts searches, so an answer that comes too late is ignored
    private var searching = false
    private var waitingClicks = 0     // turned while searching

    /** True from the moment 2x is asked for until it ends. */
    var holding = false
        private set

    /** +1 next reel, -1 previous. */
    fun flick(direction: Int) = queue(if (direction > 0) Step.NEXT else Step.PREVIOUS)

    /** Double tap, which likes a reel and never takes a like away. */
    fun like() = queue(Step.LIKE)

    /** Scroll a list that fills the screen from [top] to [bottom]. +1 further down, -1 back up. */
    fun scroll(direction: Int, top: Float, bottom: Float) {
        listTop = top
        listBottom = bottom
        queue(if (direction > 0) Step.SCROLL_ON else Step.SCROLL_BACK)
    }

    private fun queue(step: Step) {
        holding = false
        forgetBar()
        if (steps.size < MAX_WAITING) steps.addLast(step)
        if (mode == Mode.IDLE) next()
    }

    fun toggleHold() {
        holding = !holding
        forgetBar()
        if (mode == Mode.IDLE) next()
    }

    /** Move through the reel by [clicks] dial clicks. */
    fun seek(clicks: Int) {
        if (mode == Mode.FLICK || steps.isNotEmpty()) return     // between reels: nothing to seek in
        holding = false
        lastTurn = screen.now()
        if (bar != null) return drag(clicks)
        waitingClicks += clicks
        if (searching) return
        searching = true
        val thisSearch = ++search
        screen.findProgressBar { found ->
            if (thisSearch != search) return@findProgressBar
            searching = false
            val turned = waitingClicks
            waitingClicks = 0
            if (found == null) return@findProgressBar
            bar = found
            startX = found.left + (found.right - found.left) * found.fraction.coerceIn(0f, 1f)
            targetX = startX
            drag(turned)
        }
    }

    private fun drag(clicks: Int) {
        val b = bar ?: return
        targetX = (targetX + clicks * SEEK_STEP * (b.right - b.left)).coerceIn(b.left, b.right)
        if (mode == Mode.IDLE) next()
    }

    /** Put the reel back where it was before the current drag, and let go. */
    fun undoSeek() {
        if (bar == null) return forgetBar()
        targetX = startX
        lastTurn = screen.now() - DRAG_LINGER_MS
    }

    private fun forgetBar() {
        bar = null
        search++
        searching = false
        waitingClicks = 0
    }

    /** Stop everything and lift the finger. */
    fun release() {
        holding = false
        forgetBar()
        steps.clear()
    }

    fun onStrokeDone() = next()

    /** The user touched the screen, or the system stepped in: they win. */
    fun onStrokeCancelled() {
        release()
        mode = Mode.IDLE
    }

    private fun next() {
        when (mode) {
            Mode.HOLD -> return if (holding) stay(HOLD_CHUNK_MS) else lift()
            Mode.DRAG -> {
                val b = bar
                return when {
                    b == null || holding -> lift()
                    x != targetX -> moveTo(targetX)
                    screen.now() - lastTurn >= DRAG_LINGER_MS -> { bar = null; lift() }
                    else -> stay(DRAG_CHUNK_MS)
                }
            }
            else -> mode = Mode.IDLE
        }
        val step = steps.removeFirstOrNull()
        val b = bar
        when {
            step == Step.LIKE -> {
                mode = Mode.TAP
                if (!screen.doubleTap(screen.width * 0.5f, screen.height * 0.45f)) onStrokeCancelled()
            }
            step == Step.SCROLL_ON || step == Step.SCROLL_BACK -> {
                mode = Mode.FLICK
                val cx = screen.width * 0.5f
                val high = listTop + (listBottom - listTop) * 0.25f
                val low = listTop + (listBottom - listTop) * 0.75f
                if (step == Step.SCROLL_ON) send(cx, low, cx, high, SCROLL_MS, first = true, last = true)
                else send(cx, high, cx, low, SCROLL_MS, first = true, last = true)
            }
            step != null -> {
                mode = Mode.FLICK
                val cx = screen.width * 0.5f
                val top = screen.height * 0.27f
                val bottom = screen.height * 0.67f
                if (step == Step.NEXT) send(cx, bottom, cx, top, FLICK_MS, first = true, last = true)
                else send(cx, top, cx, bottom, FLICK_MS, first = true, last = true)
            }
            holding -> {
                mode = Mode.HOLD
                // Right side, above the like and comment buttons, clear of the back-swipe edge.
                x = screen.width * 0.88f
                y = screen.height * 0.35f
                send(x, y, x, y, HOLD_CHUNK_MS, first = true, last = false)
            }
            b != null -> {
                mode = Mode.DRAG
                y = b.y
                send(startX, y, targetX, y, DRAG_MOVE_MS, first = true, last = false)
            }
        }
    }

    /** Android rejects a held stroke that doesn't move at all, so rock it by one pixel. */
    private fun stay(ms: Long) {
        rocked = !rocked
        send(x, y, x, if (rocked) y + 1 else y - 1, ms, first = false, last = false)
    }

    private fun moveTo(to: Float) = send(x, y, to, y, DRAG_MOVE_MS, first = false, last = false)

    private fun lift() {
        mode = Mode.LIFTING
        send(x, y, x, y, 1, first = false, last = true)
    }

    private fun send(x0: Float, y0: Float, x1: Float, y1: Float, ms: Long, first: Boolean, last: Boolean) {
        x = x1
        y = y1
        if (first) rocked = false
        if (!screen.stroke(x0, y0, x1, y1, ms, first, last)) onStrokeCancelled()
    }

    companion object {
        const val FLICK_MS = 110L
        /** Slower than a flick, so comments glide on a little rather than fly past. */
        const val SCROLL_MS = 220L
        const val MAX_WAITING = 3
        const val HOLD_CHUNK_MS = 80L
        const val DRAG_CHUNK_MS = 40L
        const val DRAG_MOVE_MS = 60L
        /** Longer than the gap between two dial clicks, so a spin is a single smooth drag. */
        const val DRAG_LINGER_MS = 500L
        /** One dial click moves this much of the reel. */
        const val SEEK_STEP = 0.05f
    }
}
