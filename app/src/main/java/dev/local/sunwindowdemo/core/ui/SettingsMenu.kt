package dev.local.sunwindowdemo.core.ui

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SettingsMenu(expanded: Boolean, onDismissRequest: () -> Unit,
                 content: @Composable ColumnScope.() -> Unit) {
    DropdownMenuPopup(expanded, onDismissRequest) {
        DropdownMenuGroup(shapes = MenuDefaults.groupShapes(),
            containerColor = MenuDefaults.groupStandardContainerColor,
            modifier = Modifier.verticalScroll(rememberScrollState()), content = content)
    }
}
