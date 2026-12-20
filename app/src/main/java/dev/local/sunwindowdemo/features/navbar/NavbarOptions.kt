package dev.local.sunwindowdemo.features.navbar

import android.content.SharedPreferences
import android.content.res.Configuration
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import dev.local.sunwindowdemo.core.ui.SettingRow
import dev.local.sunwindowdemo.core.ui.SliderRow
import dev.local.sunwindowdemo.core.ui.ToggleRow

@Composable
fun NavbarOptions() {
    val context = LocalContext.current
    val prefs = remember(context) { NavbarStore.preferences(context) }
    var immersive by remember(prefs) { mutableStateOf(prefs.getBoolean("enabled", false)) }
    var bottomStyle by remember(prefs) { mutableStateOf(prefs.getBoolean(NavbarStore.BOTTOM_STYLE, false)) }
    var size by remember(prefs) { mutableStateOf(NavbarStore.handleSize(prefs)) }
    var opacity by remember(prefs) { mutableStateOf(NavbarStore.handleOpacity(prefs)) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            immersive = prefs.getBoolean("enabled", false)
            bottomStyle = prefs.getBoolean(NavbarStore.BOTTOM_STYLE, false)
            size = NavbarStore.handleSize(prefs)
            opacity = NavbarStore.handleOpacity(prefs)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    ToggleRow("小白条沉浸", value = immersive) { NavbarStore.setEnabled(context, it) }
    if (!immersive) return
    ToggleRow("贴底样式", value = bottomStyle) { NavbarStore.setBottomStyle(context, it) }
    if (!bottomStyle) return
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    SliderRow("默认不透明度", value = opacity.active(), range = 0..100, unit = "%",
        allowedRange = opacity.idle()..100, onLimit = {
            Toast.makeText(context, "默认不透明度不能低于闲置不透明度", Toast.LENGTH_SHORT).show()
        }) { NavbarStore.setActiveOpacity(context, it) }
    SliderRow("闲置不透明度", value = opacity.idle(), range = 0..100, unit = "%",
        allowedRange = 0..opacity.active(), onLimit = {
            Toast.makeText(context, "闲置不透明度不能高于默认不透明度", Toast.LENGTH_SHORT).show()
        }) { NavbarStore.setIdleOpacity(context, it) }
    SettingRow("恢复默认不透明度", onClick = {
        NavbarStore.setHandleOpacity(context, NavbarStore.DEFAULT_OPACITY.idle(), NavbarStore.DEFAULT_OPACITY.active())
    })
    SliderRow("小白条宽度", value = size.widthPercent(landscape),
        range = NavbarStore.MIN_WIDTH..NavbarStore.MAX_WIDTH, unit = "%") { NavbarStore.setHandleWidth(context, it) }
    SliderRow("小白条高度", value = size.heightDp(),
        range = 0..NavbarStore.MAX_HEIGHT, unit = " dp", steps = NavbarStore.MAX_HEIGHT - 1) { NavbarStore.setHandleHeight(context, it) }
}
