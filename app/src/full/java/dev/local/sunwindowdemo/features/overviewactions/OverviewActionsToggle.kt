package dev.local.sunwindowdemo.features.overviewactions

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.local.sunwindowdemo.core.ui.ToggleRow
import dev.local.sunwindowdemo.features.minusone.LauncherMinusOne

@Composable
fun OverviewActionsToggle() {
    val context = LocalContext.current
    val supported = remember(context) { LauncherMinusOne.supported(context) }
    var enabled by remember(context) { mutableStateOf(OverviewActionsSettings.enabled(context)) }
    ToggleRow("最近任务按钮淡入", value = supported && enabled, enabled = supported) {
        enabled = it
        OverviewActionsSettings.setEnabled(context, it)
    }
}
