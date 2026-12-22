package dev.local.sunwindowdemo.feature.runtime

import kotlin.math.roundToInt

/** Display pixels. Both the preview and the live handle use the same exclusions. */
class HandleLayout(
    private val width: Int, private val height: Int, private val density: Float,
    private val safe: Box, private val cutouts: List<Box>
) {
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun hits(x: Float, y: Float) = x >= left && x < right && y >= top && y < bottom
    }

    private fun dp(value: Int) = (value * density).toInt().coerceAtLeast(1)
    val handleWidth = minOf(dp(TARGET_WIDTH_DP), (safe.right - safe.left).coerceAtLeast(0))
    val handleHeight = minOf(dp(TARGET_HEIGHT_DP), (safe.bottom - safe.top).coerceAtLeast(0))
    private val travel = (safe.bottom - safe.top - handleHeight).coerceAtLeast(0)

    fun position(top: Float) = if (travel == 0) .5f else ((top - safe.top) / travel).coerceIn(0f, 1f)

    fun bounds(right: Boolean, position: Float): Box? {
        if (handleWidth <= 0 || handleHeight <= 0) return null
        val x = if (right) safe.right - handleWidth else safe.left
        val preferred = if (position.isFinite()) safe.top + (travel * position.coerceIn(0f, 1f)).roundToInt()
            else if (width > height) safe.top + dp(28) else (height - handleHeight) / 2
        val y = top(x, handleWidth, handleHeight, preferred, safe.top, safe.bottom, cutouts) ?: return null
        return Box(x, y, x + handleWidth, y + handleHeight)
    }

    fun swipeBounds(handle: Box): Box? {
        if (handle.left >= handle.right || handle.top >= handle.bottom) return null
        var top = maxOf(safe.top, handle.top - dp(24))
        var bottom = minOf(safe.bottom, handle.bottom + dp(24))
        for (cutout in cutouts) {
            if (cutout.left >= handle.right || cutout.right <= handle.left) continue
            if (cutout.bottom <= handle.top) top = maxOf(top, cutout.bottom)
            if (cutout.top >= handle.bottom) bottom = minOf(bottom, cutout.top)
        }
        return Box(handle.left, top, handle.right, bottom)
    }

    companion object {
        const val TARGET_WIDTH_DP = 28
        const val TARGET_HEIGHT_DP = 88

        /** The expanded sheet follows the shared menu in landscape, and centers in the safe area in portrait. */
        fun panel(width: Int, height: Int, density: Float, safe: Box, right: Boolean,
                  menuWidth: Float, menuHeight: Float, menuTop: Float): Box {
            fun dp(value: Int) = (value * density).toInt()
            val landscape = width > height
            val margin = dp(if (landscape) 4 else 12)
            val available = (safe.right - safe.left - 2 * margin).coerceAtLeast(1)
            val w = minOf(available, (menuWidth * 1.2f).roundToInt() + dp(64) + dp(10))
            val h = if (landscape) menuHeight.roundToInt() else
                minOf((minOf(width, height) - dp(8)).coerceAtLeast(1),
                    (safe.bottom - safe.top - 2 * margin).coerceAtLeast(1))
            val x = if (right) safe.right - margin - w else safe.left + margin
            val y = if (landscape) menuTop.roundToInt() else safe.top + (safe.bottom - safe.top - h) / 2
            return Box(x, y, x + w, y + h)
        }

        /** Try the preferred location, then the closest free edge below, then above. */
        fun top(x: Int, w: Int, h: Int, preferred: Int, first: Int, bottom: Int, cuts: List<Box>): Int? {
            val last = bottom - h
            if (last < first) return null
            val start = preferred.coerceIn(first, last)
            fun free(y: Int) = cuts.none { x < it.right && it.left < x + w && y < it.bottom && it.top < y + h }
            if (free(start)) return start
            var below: Int? = null
            var above: Int? = null
            for (cut in cuts) {
                val down = cut.bottom
                if (down in start..last && (below == null || down < below) && free(down)) below = down
                val up = cut.top - h
                if (up in first..start && (above == null || up > above) && free(up)) above = up
            }
            return below ?: above
        }
    }
}
