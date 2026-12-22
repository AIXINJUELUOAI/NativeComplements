package dev.local.sunwindowdemo

import android.content.Context
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.test.core.app.ApplicationProvider
import dev.local.sunwindowdemo.core.ui.ComplementsTheme
import dev.local.sunwindowdemo.core.ui.SettingsPage
import dev.local.sunwindowdemo.features.navbar.NavbarStore
import dev.local.sunwindowdemo.features.shade.ShadeScreen
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
class NavbarUiTest {
    @get:Rule val compose = createRobolectricComposeRule()
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before fun resetPreferences() { NavbarStore.preferences(context).edit().clear().commit() }
    @After fun clearPreferences() { NavbarStore.preferences(context).edit().clear().commit() }

    private fun showAppearance() {
        compose.setContent {
            ComplementsTheme(dynamic = false) {
                SettingsPage("外观与控制") { bottomInset ->
                    ShadeScreen(bottomInset, navigationOptions = { dev.local.sunwindowdemo.features.navbar.NavbarOptions() })
                }
            }
        }
        compose.onNodeWithText("小白条沉浸").performScrollTo()
    }

    @Test fun oneImmersiveSwitchDefaultsOffAndPersistsWithoutAppRules() {
        showAppearance()
        compose.onAllNodesWithText("小白条沉浸").assertCountEquals(1)
        compose.onNodeWithText("小白条沉浸").assertIsOff()
        compose.onNodeWithText("保留原生手势条，取消底部占位").assertDoesNotExist()
        compose.onNodeWithText("逐应用设置").assertDoesNotExist()
        compose.onNodeWithText("搜索应用、包名或 Activity").assertDoesNotExist()
        compose.onNodeWithText("启用导航栏适配").assertDoesNotExist()
        compose.onNodeWithText("小白条沉浸").performClick()
        compose.onNodeWithText("小白条沉浸").assertIsOn()
        compose.runOnIdle { assertTrue(NavbarStore.preferences(context).getBoolean("enabled", false)) }
        compose.onNodeWithText("小白条沉浸").performClick()
        compose.onNodeWithText("小白条沉浸").assertIsOff()
        compose.runOnIdle { assertFalse(NavbarStore.preferences(context).getBoolean("enabled", false)) }
    }

    @Test fun bottomStyleDefaultsOffAndRemembersItsValueWhenImmersionIsDisabled() {
        showAppearance()
        val immersion = compose.onNodeWithText("小白条沉浸")
        val style = compose.onNodeWithText("贴底样式")
        style.assertDoesNotExist()
        immersion.performClick()
        style.performScrollTo().assertIsOff()
        style.performClick()
        style.assertIsOn()
        val width = compose.onNodeWithContentDescription("小白条宽度")
        val height = compose.onNodeWithContentDescription("小白条高度")
        width.performScrollTo().assert(SemanticsMatcher.expectValue(
            SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(35f, 10f..75f)))
        height.performScrollTo().assert(SemanticsMatcher.expectValue(
            SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(6f, 0f..6f, 5)))
        immersion.performScrollTo().performClick()
        style.assertDoesNotExist()
        width.assertDoesNotExist()
        height.assertDoesNotExist()
        immersion.performClick()
        style.performScrollTo().assertIsOn()
    }

    @Test fun externalPreferenceChangesRefreshTheSwitch() {
        NavbarStore.setEnabled(context, true)
        showAppearance()
        compose.onNodeWithText("小白条沉浸").assertIsOn()
        compose.runOnIdle { NavbarStore.setEnabled(context, false) }
        compose.onNodeWithText("小白条沉浸").assertIsOff()
        compose.runOnIdle { NavbarStore.setEnabled(context, true) }
        compose.onNodeWithText("小白条沉浸").assertIsOn()
    }

    @Test fun opacityControlsClampOnlyTheEditedValueAndReset() {
        NavbarStore.setEnabled(context, true)
        NavbarStore.setBottomStyle(context, true)
        showAppearance()
        val idle = compose.onNodeWithContentDescription("闲置不透明度")
        val active = compose.onNodeWithContentDescription("默认不透明度")
        idle.performScrollTo().assert(SemanticsMatcher.expectValue(
            SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(30f, 0f..100f)))
        active.performScrollTo().assert(SemanticsMatcher.expectValue(
            SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(65f, 0f..100f)))
        idle.performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(80f) }
        compose.runOnIdle {
            org.junit.Assert.assertEquals(NavbarStore.HandleOpacity(65, 65), NavbarStore.handleOpacity(NavbarStore.preferences(context)))
            org.junit.Assert.assertEquals("闲置不透明度不能高于默认不透明度", org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
        }
        active.performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(50f) }
        compose.runOnIdle {
            org.junit.Assert.assertEquals(NavbarStore.HandleOpacity(65, 65), NavbarStore.handleOpacity(NavbarStore.preferences(context)))
            org.junit.Assert.assertEquals("默认不透明度不能低于闲置不透明度", org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
        }
        compose.onNodeWithText("恢复默认不透明度").performScrollTo().performClick()
        compose.runOnIdle {
            org.junit.Assert.assertEquals(NavbarStore.DEFAULT_OPACITY, NavbarStore.handleOpacity(NavbarStore.preferences(context)))
        }
    }
    @Test fun opacityDragStopsAtBoundaryAndNotifiesOnceOnRelease() {
        NavbarStore.setEnabled(context, true)
        NavbarStore.setBottomStyle(context, true)
        showAppearance()
        val idle = compose.onNodeWithContentDescription("闲置不透明度").performScrollTo()
        org.robolectric.shadows.ShadowToast.reset()
        idle.performTouchInput {
            down(center)
            moveTo(androidx.compose.ui.geometry.Offset(width * .8f, centerY))
            moveTo(androidx.compose.ui.geometry.Offset(width * .95f, centerY))
        }
        compose.runOnIdle {
            org.junit.Assert.assertEquals(0, org.robolectric.shadows.ShadowToast.shownToastCount())
            org.junit.Assert.assertEquals(NavbarStore.DEFAULT_OPACITY, NavbarStore.handleOpacity(NavbarStore.preferences(context)))
        }
        idle.assert(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(65f, 0f..100f)))
        idle.performTouchInput { up() }
        compose.runOnIdle {
            org.junit.Assert.assertEquals(1, org.robolectric.shadows.ShadowToast.shownToastCount())
            org.junit.Assert.assertEquals(NavbarStore.HandleOpacity(65, 65), NavbarStore.handleOpacity(NavbarStore.preferences(context)))
            NavbarStore.setIdleOpacity(context, 0)
            NavbarStore.setActiveOpacity(context, 0)
            NavbarStore.setIdleOpacity(context, 100)
            org.junit.Assert.assertEquals(NavbarStore.HandleOpacity(0, 0), NavbarStore.handleOpacity(NavbarStore.preferences(context)))
            NavbarStore.setActiveOpacity(context, 100)
            NavbarStore.setIdleOpacity(context, 100)
            NavbarStore.setActiveOpacity(context, 0)
            org.junit.Assert.assertEquals(NavbarStore.HandleOpacity(100, 100), NavbarStore.handleOpacity(NavbarStore.preferences(context)))
        }
    }

}
