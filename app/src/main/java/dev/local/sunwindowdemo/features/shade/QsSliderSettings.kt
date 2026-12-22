package dev.local.sunwindowdemo.features.shade

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.SharedPreferences
import android.graphics.drawable.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import dev.local.sunwindowdemo.R
import dev.local.sunwindowdemo.core.ui.GroupTitle
import dev.local.sunwindowdemo.core.ui.SettingRow
import dev.local.sunwindowdemo.core.ui.SettingsGroup
import dev.local.sunwindowdemo.core.ui.SliderRow
import dev.local.sunwindowdemo.core.ui.ToggleRow
import dev.local.sunwindowdemo.features.shade.QsSliderPreferences.Option
import dev.local.sunwindowdemo.features.shade.QsSliderPreferences.Option.*

@Composable
internal fun QsSliderSettings(support: Int, mediaTile: Boolean) {
    val context = LocalContext.current
    var values by remember(context) { mutableStateOf(Option.entries.associateWith { QsSliderPreferences.read(context, it) }) }
    DisposableEffect(context) {
        val preferences = ShadeStore.preferences(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            values = Option.entries.associateWith { QsSliderPreferences.read(context, it) }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    fun change(option: Option, enabled: Boolean) = QsSliderPreferences.set(context, option, if (enabled) 1 else 0)
    val volume = values.getValue(MEDIA_SLIDER) != 0
    val brightness = values.getValue(BRIGHTNESS_VISIBILITY)
    val brightnessModes = listOf("完整展开时", "始终显示", "隐藏")
    GroupTitle("快捷设置滑杆")
    SettingsGroup {
        if (support has ShadeHostStatus.SLIDERS) {
            if (support has ShadeHostStatus.COMPACT_BRIGHTNESS) {
                SliderRow("亮度条显示", value = brightness, range = 0..2, unit = "",
                    steps = 1, valueLabel = { brightnessModes[it] }) { QsSliderPreferences.set(context, BRIGHTNESS_VISIBILITY, it) }
                ToggleRow("亮度条置底", value = values.getValue(BRIGHTNESS_BOTTOM) != 0, enabled = brightness == 1) {
                    change(BRIGHTNESS_BOTTOM, it)
                }
            }
            if (support has ShadeHostStatus.ADAPTIVE_BRIGHTNESS) {
                ToggleRow("自适应亮度快捷按钮",
                    value = values.getValue(ADAPTIVE_BRIGHTNESS_SHORTCUT) != 0, enabled = brightness != 2) {
                    change(ADAPTIVE_BRIGHTNESS_SHORTCUT, it)
                }
            }
            ToggleRow("媒体音量条", value = volume) { change(MEDIA_SLIDER, it) }
            ToggleRow("音量条常驻",
                value = values.getValue(VOLUME_COMPACT) != 0, enabled = volume) { change(VOLUME_COMPACT, it) }
            ToggleRow("亮度和音量分行显示", value = values.getValue(SLIDER_LAYOUT) != 0,
                enabled = volume && brightness != 2) { change(SLIDER_LAYOUT, it) }
        }
        if (mediaTile) {
            SettingRow("添加媒体音量磁贴", onClick = {
                context.getSystemService(StatusBarManager::class.java)?.requestAddTileService(
                    ComponentName(context, QsMediaVolumeTile::class.java), context.getString(R.string.qs_media_volume_tile),
                    Icon.createWithResource(context, R.drawable.ic_game_volume_up), context.mainExecutor,
                ) {}
            })
            SliderRow("取消静音后的音量", value = values.getValue(VOLUME_UNMUTE), range = 1..100, unit = "%") {
                QsSliderPreferences.set(context, VOLUME_UNMUTE, it)
            }
        }
    }
}
