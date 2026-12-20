package dev.local.sunwindowdemo

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import dev.local.sunwindowdemo.core.ui.SliderRow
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

    @Test fun controlsAreGroupedOnOnePageAndDesktopRemainsSeparate() {
        val section = mutableStateOf(ShadeSection.DesktopDisplay)
        compose.setContent {
            ComplementsTheme(dynamic = false) {
                SettingsPage("设置") { bottomInset ->
                    ShadeScreen(bottomInset, section = section.value,
                        navigationOptions = { dev.local.sunwindowdemo.features.navbar.NavbarOptions() })
                }
            }
        }
        compose.onNodeWithText("双击桌面锁屏").assertExists()
        compose.onNodeWithText("通知图标大小").assertDoesNotExist()
        compose.onNodeWithText("横屏双栏").assertDoesNotExist()
        compose.runOnIdle { section.value = ShadeSection.Controls }
        compose.onNodeWithText("状态栏").assertExists()
        compose.onNodeWithText("通知图标大小").assertExists()
        compose.onNodeWithText("信号显示调整").assertExists()
        compose.onNodeWithText("横屏双栏").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("控制中心").assertExists()
        compose.onNodeWithText("双击桌面锁屏").assertDoesNotExist()
        compose.onNodeWithText("双击锁屏空白处息屏").assertDoesNotExist()
    }
    @Test fun hiddenTicksKeepDiscreteSliderStepsAndSnapping() {
        val value = mutableIntStateOf(20)
        compose.setContent {
            ComplementsTheme(dynamic = false) {
                SliderRow("档位", value = value.intValue, range = 0..100, unit = "%", steps = 9) {
                    value.intValue = it
                }
            }
        }
        val slider = compose.onNodeWithContentDescription("档位")
        slider.assert(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo,
            ProgressBarRangeInfo(20f, 0f..100f, 9)))
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(38f) }
        slider.assert(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo,
            ProgressBarRangeInfo(40f, 0f..100f, 9)))
        compose.onNodeWithText("40%").assertExists()
    }
}
