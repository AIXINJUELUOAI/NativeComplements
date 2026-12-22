package dev.local.sunwindowdemo.feature.runtime

import kotlin.math.abs

/** Keep an already claimed stream until its terminal event, even if the overlay disappears. */
class HandleSwipe {
    enum class Action { DOWN, MOVE, END, OTHER }
    enum class Decision { PASS, OBSERVE, CLAIM, CONSUME }
    class Area(val handle: HandleLayout.Box, val bounds: HandleLayout.Box, val right: Boolean,
               val slop: Float, val threshold: Float)
    private class Stream(val area: Area, val device: Int, val down: Long, val x: Float, val y: Float,
                         var observing: Boolean, var claimed: Boolean = false)
    private var stream: Stream? = null

    fun event(action: Action, area: Area?, device: Int, down: Long, x: Float, y: Float,
              single: Boolean, fingerDown: Boolean, longPress: Boolean): Decision {
        if (action == Action.DOWN) {
            if (stream?.let { it.claimed && it.device != device } == true) return Decision.PASS
            stream = null
            if (area == null || !single || !fingerDown || !area.bounds.hits(x, y)) return Decision.PASS
            stream = Stream(area, device, down, x, y, !area.handle.hits(x, y))
            return Decision.OBSERVE
        }
        val current = stream ?: return Decision.PASS
        if (current.device != device || current.down != down) return Decision.PASS
        if (action == Action.END) stream = null
        if (current.claimed) return Decision.CONSUME
        if (current.observing) {
            if (area !== current.area || !single || longPress) current.observing = false
            else if (action == Action.MOVE) {
                val dx = x - current.x
                val dy = abs(y - current.y)
                val inward = if (area.right) -dx else dx
                if (dy > area.slop && dy >= abs(dx) || inward < -area.slop) current.observing = false
                else if (inward >= area.threshold) {
                    current.claimed = true
                    return Decision.CLAIM
                }
            }
        }
        return Decision.OBSERVE
    }

    fun claimFailed() { stream?.claimed = false; stream?.observing = false }

    /** Touch events delivered to the actual view already belong to it; never pilfer these. */
    class Direct(private val right: Boolean, private val slop: Float, private val threshold: Float) {
        private var startX = 0f
        private var startY = 0f
        private var active = false
        private var moved = false

        fun down(x: Float, y: Float, single: Boolean) {
            startX = x; startY = y; active = single; moved = false
        }
        fun cancel() { active = false }
        fun move(x: Float, y: Float, single: Boolean): Boolean {
            if (!active) return false
            val dx = x - startX
            val dy = abs(y - startY)
            val inward = if (right) -dx else dx
            if (!single || dy > slop && dy >= abs(dx) || inward < -slop) { cancel(); return false }
            if (abs(dx) > slop || dy > slop) moved = true
            if (!inward.isFinite() || !dy.isFinite()) { cancel(); return false }
            if (inward < threshold) return false
            cancel()
            return true
        }
        fun click(x: Float, y: Float): Boolean {
            val tap = active && !moved && abs(x - startX) <= slop && abs(y - startY) <= slop
            cancel()
            return tap
        }
    }
}
