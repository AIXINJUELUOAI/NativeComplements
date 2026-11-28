package dev.local.sunwindowdemo

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.test.core.app.ApplicationProvider
import dev.local.sunwindowdemo.core.ui.ComplementsTheme
import dev.local.sunwindowdemo.core.ui.SettingsPage
import dev.local.sunwindowdemo.features.shade.ShadeScreen
import dev.local.sunwindowdemo.features.shade.ShadeSection
import dev.local.sunwindowdemo.features.shade.ShadeStore
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w412dp-h915dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShadeSectionsUiTest {
    @get:Rule val compose = createRobolectricComposeRule()
    @Before fun reset() {
        ShadeStore.preferences(ApplicationProvider.getApplicationContext<Context>()).edit().clear().commit()
    }

    @Test fun independentEntriesShowOnlyTheirOwnControls() {
        val section = mutableStateOf(ShadeSection.Appearance)
        compose.setContent {
            ComplementsTheme(dynamic = false) {
                SettingsPage("设置") { bottomInset ->
                    ShadeScreen(bottomInset, section = section.value,
                        onStatusBar = { section.value = ShadeSection.StatusBar },
                        onControlCenter = { section.value = ShadeSection.ControlCenter })
                }
            }
        }
        compose.onNodeWithText("通知图标大小").assertDoesNotExist()
        compose.onNodeWithText("横屏双栏").assertDoesNotExist()
        compose.onNodeWithText("状态栏").performClick()
        compose.onNodeWithText("通知图标大小").assertExists()
        compose.onNodeWithText("信号显示调整").assertExists()
        compose.onNodeWithText("横屏双栏").assertDoesNotExist()
        compose.runOnIdle { section.value = ShadeSection.Appearance }
        compose.onNodeWithText("控制中心").performClick()
        compose.onNodeWithText("横屏双栏").assertExists()
        compose.onNodeWithText("通知图标大小").assertDoesNotExist()
        compose.onNodeWithText("信号显示调整").assertDoesNotExist()
    }
}
