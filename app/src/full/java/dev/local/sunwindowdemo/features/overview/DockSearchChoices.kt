package dev.local.sunwindowdemo.features.overview

import androidx.compose.material3.RadioButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.local.sunwindowdemo.core.ui.SettingRow
import dev.local.sunwindowdemo.features.minusone.LauncherMinusOne

@Composable
fun DockSearchChoices() {
    val context = LocalContext.current
    val supported = remember(context) { LauncherMinusOne.supported(context) }
    var mode by remember(context) { mutableStateOf(OverviewSettings.dockSearchMode(context)) }
    OverviewSettings.SearchMode.entries.forEach { choice ->
        val title = when (choice) {
            OverviewSettings.SearchMode.DEFAULT -> "搜索框跟随启动器"
            OverviewSettings.SearchMode.ABOVE -> "搜索框上移"
            OverviewSettings.SearchMode.HIDDEN -> "隐藏搜索框"
        }
        SettingRow(title, onClick = if (supported) ({
            mode = choice
            OverviewSettings.setDockSearchMode(context, choice)
        }) else null, trailing = { RadioButton(selected = mode == choice, onClick = null, enabled = supported) })
    }
}
