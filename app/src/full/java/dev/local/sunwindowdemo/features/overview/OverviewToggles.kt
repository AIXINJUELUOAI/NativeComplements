package dev.local.sunwindowdemo.features.overview

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.local.sunwindowdemo.core.ui.ToggleRow
import dev.local.sunwindowdemo.features.minusone.LauncherMinusOne

@Composable
fun OverviewToggles() {
    val context = LocalContext.current
    val supported = remember(context) { LauncherMinusOne.supported(context) }
    var taskbar by remember(context) { mutableStateOf(OverviewSettings.taskbarEnabled(context)) }
    var fade by remember(context) { mutableStateOf(OverviewSettings.actionsFadeEnabled(context)) }
    ToggleRow("启用最近任务栏", value = supported && taskbar, enabled = supported) {
        taskbar = it
        OverviewSettings.setTaskbarEnabled(context, it)
    }
    ToggleRow("最近任务按钮淡入", value = supported && fade, enabled = supported) {
        fade = it
        OverviewSettings.setActionsFadeEnabled(context, it)
    }
}
