package dev.local.sunwindowdemo

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.ui.platform.LocalView
import org.robolectric.util.ReflectionHelpers
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import dev.local.sunwindowdemo.core.ui.*
import dev.local.sunwindowdemo.home.HostRestartActions
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w412dp-h915dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsAppearanceTest {
    @get:Rule val compose = createRobolectricComposeRule()

    private fun verify(dark: Boolean, name: String, collapsible: Boolean = true) {
        lateinit var view: View
        var background = 0
        var row = 0
        var backs = 0
        compose.setContent {
            view = LocalView.current
            ComplementsTheme(dark = dark, dynamic = false) {
                background = MaterialTheme.colorScheme.surfaceContainer.toArgb()
                row = MaterialTheme.colorScheme.surfaceBright.toArgb()
                SettingsPage("外观与控制", onBack = { backs++ }, actions = { HostRestartActions() }) { inset ->
                    LazyColumn(Modifier.fillMaxSize().testTag("settings-list"),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = inset)) {
                        item { SettingsGroup { SettingRow("控制中心", onClick = {}) } }
                        items(24) { index -> SettingsGroup { SettingRow("设置 $index", onClick = {}) } }
                    }
                }
            }
        }
        fun capturePage(suffix: String) {
            val pixels = draw(view)
            val title = compose.onNodeWithTag("page-title-外观与控制").fetchSemanticsNode().boundsInRoot
            assertEquals(background, pixels.getPixel(pixels.width - 2, title.center.y.toInt()))
            assertTrue((0 until pixels.height).any { pixels.getPixel(pixels.width / 2, it) == row })
            save(pixels, "$name-$suffix")
        }
        capturePage("expanded")
        if (collapsible) {
            compose.onNodeWithTag("settings-list").performTouchInput { swipeUp() }
            capturePage("collapsed")
        }
        compose.onNodeWithContentDescription("重启菜单").performClick()
        compose.onNodeWithText("执行所选").assertIsNotEnabled()
        compose.onNodeWithText("重启桌面").performClick()
        compose.onNodeWithText("执行所选").assertIsEnabled()
        val popup = compose.runOnIdle {
            val global = ReflectionHelpers.callStaticMethod<Any>(Class.forName("android.view.WindowManagerGlobal"), "getInstance")
            ReflectionHelpers.callInstanceMethod<List<View>>(global, "getWindowViews").last()
        }
        save(draw(popup), "$name-menu")
        compose.onNodeWithText("重启桌面").performClick()
        compose.onNodeWithText("执行所选").assertIsNotEnabled()
        // Exercise popup dismissal without executing a host restart.
        compose.runOnIdle {
            assertTrue(popup.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK)))
            assertTrue(popup.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK)))
        }
        compose.onNode(isPopup()).assertDoesNotExist()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.runOnIdle { assertEquals(1, backs) }
    }

    private fun draw(view: View): Bitmap = compose.runOnIdle {
        Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }

    private fun save(bitmap: android.graphics.Bitmap, name: String) {
        val dir = File(requireNotNull(System.getProperty("nativecomplements.screenshots")))
        dir.mkdirs()
        File(dir, "expressive-$name.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun lightColorsAndMenuSelection() = verify(false, "light")
    @Test fun darkColorsAndMenuSelection() = verify(true, "dark")
    @Test @Config(qualifiers = "zh-rCN-w915dp-h412dp-land-420dpi")
    fun landscapeMenuAndBack() = verify(false, "landscape", false)
}
