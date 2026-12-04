package dev.local.sunwindowdemo

import android.graphics.Rect
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import kotlin.math.abs

/** Claims a single inward swipe from the extended area. The handle view owns its own input. */
internal class GameHandleSwipe {
    data class Area(val handle: Rect, val bounds: Rect, val right: Boolean, val slop: Float, val threshold: Float)

    private data class Stream(val area: Area, val device: Int, val down: Long, val x: Float, val y: Float,
        var observing: Boolean, var claimed: Boolean = false)

    private var stream: Stream? = null

    @Synchronized fun event(event: MotionEvent, area: Area?): Int {
        val action = event.actionMasked
        val x = event.rawX
        val y = event.rawY
        if (action == MotionEvent.ACTION_DOWN) {
            if (stream?.let { it.claimed && it.device != event.deviceId } == true) return PASS
            stream = null
            if (area == null || event.pointerCount != 1 || !event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) ||
                event.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER || !area.bounds.hits(x, y)) return PASS
            stream = Stream(area, event.deviceId, event.downTime, x, y, !area.handle.hits(x, y))
            return OBSERVE
        }
        val current = stream ?: return PASS
        if (current.device != event.deviceId || current.down != event.downTime) return PASS
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) stream = null
        if (current.claimed) return CONSUME
        if (current.observing) {
            if (area !== current.area || event.pointerCount != 1 ||
                event.eventTime - current.down >= ViewConfiguration.getLongPressTimeout()) current.observing = false
            else if (action == MotionEvent.ACTION_MOVE) {
                val dx = x - current.x
                val dy = abs(y - current.y)
                val inward = if (current.area.right) -dx else dx
                if (dy > current.area.slop && dy >= abs(dx) || inward < -current.area.slop) current.observing = false
                else if (inward >= current.area.threshold) {
                    current.claimed = true
                    return CLAIM
                }
            }
        }
        return OBSERVE
    }

    @Synchronized fun claimFailed() { stream?.claimed = false; stream?.observing = false }

    private fun Rect.hits(x: Float, y: Float) = x >= left && x < right && y >= top && y < bottom

    companion object {
        const val PASS = 0
        const val OBSERVE = 1
        const val CLAIM = 2
        const val CONSUME = 3
    }
}
