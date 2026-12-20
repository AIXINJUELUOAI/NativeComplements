package dev.local.sunwindowdemo.features.gamemode

internal object GameModePolicy {
    fun gaming(enabled: Boolean, selected: Boolean, fullscreen: Boolean, interactive: Boolean, locked: Boolean) =
        dev.local.sunwindowdemo.feature.runtime.CompanionRuntime.gaming(enabled, selected, fullscreen, interactive, locked)

    /** Keep the handle on the physical edge; move along it rather than insetting away from a cutout. */
    fun handleTop(width: Int, height: Int, right: Boolean, top: Int, handleWidth: Int, handleHeight: Int, cutouts: List<android.graphics.Rect>): Int {
        return dev.local.sunwindowdemo.feature.runtime.HandleLayout.top(
            if (right) width - handleWidth else 0, handleWidth, handleHeight,
            top, 0, height, cutouts.map { it.handleBox() }) ?: 0
    }
}
