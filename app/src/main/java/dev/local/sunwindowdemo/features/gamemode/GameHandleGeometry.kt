package dev.local.sunwindowdemo.features.gamemode

import android.content.Context
import android.graphics.Rect
import android.view.WindowInsets
import android.view.WindowManager
import dev.local.sunwindowdemo.feature.runtime.HandleLayout

internal fun Rect.handleBox() = HandleLayout.Box(left, top, right, bottom)
private fun HandleLayout.Box?.rect() = if (this == null) Rect() else Rect(left, top, right, bottom)

/** Display-pixel model shared by the real touch target and its scaled, draggable preview. */
internal data class GameHandleGeometry(
    val width: Int,
    val height: Int,
    val density: Float,
    val safe: Rect,
    val cutouts: List<Rect>
) {
    val landscape get() = width > height
    private val layout = HandleLayout(width, height, density, safe.handleBox(), cutouts.map { it.handleBox() })
    val handleWidth get() = layout.handleWidth
    val handleHeight get() = layout.handleHeight
    fun position(top: Float) = layout.position(top)
    fun bounds(right: Boolean, position: Float = Float.NaN) = layout.bounds(right, position).rect()
    fun swipeBounds(handle: Rect) = layout.swipeBounds(handle.handleBox()).rect()

    /** Opposite-orientation preview only; runtime always reads that orientation's actual metrics. */
    fun rotated(): GameHandleGeometry {
        fun rotate(rect: Rect) = if (landscape) Rect(rect.top, width - rect.right, rect.bottom, width - rect.left)
            else Rect(height - rect.bottom, rect.left, height - rect.top, rect.right)
        return GameHandleGeometry(height, width, density, rotate(safe), cutouts.map { rotate(it) })
    }

    companion object {
        const val TARGET_WIDTH_DP = HandleLayout.TARGET_WIDTH_DP
        const val TARGET_HEIGHT_DP = HandleLayout.TARGET_HEIGHT_DP
        const val BAR_WIDTH_DP = 5
        const val BAR_HEIGHT_DP = 44

        fun read(context: Context, metrics: android.view.WindowMetrics =
            context.getSystemService(WindowManager::class.java).currentWindowMetrics): GameHandleGeometry {
            val bounds = metrics.bounds
            val insets = metrics.windowInsets
            val bars = insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
            val cutout = insets.getInsetsIgnoringVisibility(WindowInsets.Type.displayCutout())
            val gestures = insets.getInsets(WindowInsets.Type.systemGestures())
            // Back's horizontal gesture inset is intentionally not consumed: only the small handle
            // excludes Back. Bottom/home gestures, bars and the cutout's vertical safe area stay clear.
            val safe = Rect(bars.left, maxOf(bars.top, cutout.top, gestures.top),
                bounds.width() - bars.right, bounds.height() - maxOf(bars.bottom, cutout.bottom, gestures.bottom))
            val cuts = insets.displayCutout?.boundingRects.orEmpty().map { Rect(it) }
            return GameHandleGeometry(bounds.width(), bounds.height(), context.resources.displayMetrics.density, safe, cuts)
        }
    }
}
