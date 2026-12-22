package dev.local.sunwindowdemo

import android.graphics.Rect
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import dev.local.sunwindowdemo.features.gamemode.handleBox
import dev.local.sunwindowdemo.feature.runtime.HandleSwipe
import dev.local.sunwindowdemo.feature.runtime.HandleSwipe.Action

/** Claims a single inward swipe from the extended area. The handle view owns its own input. */
internal class GameHandleSwipe {
    data class Area(val handle: Rect, val bounds: Rect, val right: Boolean, val slop: Float, val threshold: Float) {
        val snapshot = HandleSwipe.Area(handle.handleBox(), bounds.handleBox(), right, slop, threshold)
    }
    private val swipe = HandleSwipe()

    @Synchronized fun event(event: MotionEvent, area: Area?): Int {
        val action = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> Action.DOWN
            MotionEvent.ACTION_MOVE -> Action.MOVE
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> Action.END
            else -> Action.OTHER
        }
        val single = event.pointerCount == 1
        val finger = action == Action.DOWN && area != null && single &&
            event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) && event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER
        val longPress = action == Action.MOVE && area != null &&
            event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()
        return when (swipe.event(action, area?.snapshot, event.deviceId, event.downTime, event.rawX, event.rawY,
            single, finger, longPress)) {
            HandleSwipe.Decision.PASS -> PASS
            HandleSwipe.Decision.OBSERVE -> OBSERVE
            HandleSwipe.Decision.CLAIM -> CLAIM
            HandleSwipe.Decision.CONSUME -> CONSUME
        }
    }

    @Synchronized fun claimFailed() { swipe.claimFailed() }

    companion object {
        const val PASS = 0
        const val OBSERVE = 1
        const val CLAIM = 2
        const val CONSUME = 3
    }
}
