package dev.local.sunwindowdemo.features.bluetooth

import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.core.view.children
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.platform.LocalDensity
import dev.local.sunwindowdemo.createRobolectricComposeRule
import dev.local.sunwindowdemo.core.ui.ComplementsTheme
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w412dp-h915dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BluetoothLayoutTest {
    @Test fun expandedCardOwnsTheRefreshSelection() {
        val adapter = BluetoothAdapter.getDefaultAdapter()
        val first = adapter.getRemoteDevice("00:11:22:33:44:51")
        val second = adapter.getRemoteDevice("00:11:22:33:44:52")
        fun row(key: android.bluetooth.BluetoothDevice, name: String, active: Boolean) = BluetoothPanel.Row(
            key, BluetoothPanel.Device(name, 80, null, null, null, EarbudModel.OPPO_AIR4_PRO,
                true, true, active), null, false, "")
        val rows = mutableStateOf(listOf(row(first, "First", true), row(second, "Second", false)))
        val selections = mutableListOf<android.bluetooth.BluetoothDevice?>()
        compose.setContent {
            ComplementsTheme(dynamic = false) {
                Center(rows.value, changeMode = { _, _ -> }, selectionChanged = { selections.add(it) })
            }
        }
        compose.runOnIdle { assertEquals(listOf(first), selections) }
        compose.onNodeWithText("Second").performClick()
        compose.runOnIdle { assertEquals(second, selections.last()) }
        compose.onNodeWithText("Second").performClick()
        compose.runOnIdle {
            assertNull(selections.last())
            rows.value = listOf(row(first, "First", true))
        }
        compose.runOnIdle { assertEquals(listOf(first, second, null), selections) }
        compose.onNodeWithText("First").performClick()
        compose.runOnIdle { assertEquals(first, selections.last()) }
        compose.runOnIdle { rows.value = emptyList() }
        compose.runOnIdle { assertNull(selections.last()) }
    }

    @get:Rule val compose = createRobolectricComposeRule()
    private lateinit var view: View
    private val device = BluetoothPanel.Device("OPPO Enco Air4 Pro", 100,
        BluetoothPanel.Charge(100, false), BluetoothPanel.Charge(100, false),
        BluetoothPanel.Charge(100, false), EarbudModel.OPPO_AIR4_PRO, true, true, true)

    private fun show(popup: Boolean, caseCharge: BluetoothPanel.Charge? = device.box()) {
        val key = BluetoothAdapter.getDefaultAdapter().getRemoteDevice("00:11:22:33:44:55")
        var requested: EarbudControl.Mode? = null
        val initial = BluetoothPanel.Device(device.name(), -1, null, null, null, EarbudModel.OPPO_AIR4_PRO, true, true, true)
        val arrival = mutableStateOf(BluetoothPanel.Row(key, initial, null, true, ""))
        compose.setContent {
            view=LocalView.current
            ComplementsTheme(dynamic=false) {
                Box(Modifier.fillMaxSize().padding(horizontal = 10.dp),
                    contentAlignment = if (popup) Alignment.BottomCenter else Alignment.Center) {
                    Surface(shape = if (popup) RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)
                        else MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Box(Modifier.fillMaxWidth().heightIn(max=394.dp)) {
                            if (popup) {
                                Arrival(arrival.value, false,
                                    { selectedDevice, mode ->
                                        assertEquals(key, selectedDevice)
                                        requested = mode.mode()
                                    }, {})
                            } else Center(listOf(BluetoothPanel.Row(key, BluetoothPanel.Device(device.name(), device.battery(),
                                device.left(), caseCharge, device.right(), EarbudModel.SYSTEM_TWS, true, true, false), null, false, "")), { _, _ -> })
                        }
                    }
                }
            }
        }
        if (popup) {
            compose.onNodeWithText(device.name()).assertIsDisplayed()
            compose.onNodeWithText("完成").assertIsDisplayed()
            compose.onNodeWithText(EarbudControl.Mode.OFF.title).assertIsDisplayed().assertIsNotSelected().assertIsNotEnabled()
            compose.onAllNodesWithText("—").assertCountEquals(3)
            val topBefore = compose.onNodeWithText("完成").fetchSemanticsNode().boundsInRoot.top
            val titleBefore = compose.onNodeWithText(device.name()).fetchSemanticsNode().boundsInRoot.top
            compose.runOnIdle {
                arrival.value = BluetoothPanel.Row(key, device, null, false, EarbudControl.MODE_UNAVAILABLE)
            }
            compose.onNodeWithText(EarbudControl.Mode.OFF.title).assertIsNotSelected().assertIsNotEnabled()
            compose.onNodeWithText(EarbudControl.MODE_UNAVAILABLE).assertDoesNotExist()
            assertEquals(titleBefore, compose.onNodeWithText(device.name()).fetchSemanticsNode().boundsInRoot.top, 1f)
            val charging = device.withBattery(EarbudControl.Battery(BluetoothPanel.Charge(100, true), null, null))
            compose.runOnIdle {
                arrival.value = BluetoothPanel.Row(key, charging, EarbudControl.NoiseSetting(EarbudControl.Mode.OFF), false, "")
            }
            assertEquals(titleBefore, compose.onNodeWithText(device.name()).fetchSemanticsNode().boundsInRoot.top, 1f)
            assertEquals(topBefore, compose.onNodeWithText("完成").fetchSemanticsNode().boundsInRoot.top, 1f)
            compose.onNodeWithText(EarbudControl.Mode.OFF.title).assertIsSelected()
            compose.onNodeWithText(EarbudControl.Mode.TRANSPARENCY.title).assertIsDisplayed().performClick()
            compose.runOnIdle { assertEquals(EarbudControl.Mode.TRANSPARENCY, requested) }
            compose.runOnIdle {
                arrival.value = BluetoothPanel.Row(key, charging, EarbudControl.NoiseSetting(EarbudControl.Mode.OFF),
                    false, EarbudControl.UNCONFIRMED)
            }
            compose.onNodeWithText(EarbudControl.Mode.OFF.title).assertIsSelected().assertIsNotEnabled()
            compose.onNodeWithText(EarbudControl.Mode.TRANSPARENCY.title).assertIsNotEnabled()
            compose.onNodeWithText(EarbudControl.UNCONFIRMED).assertDoesNotExist()
            assertEquals(topBefore, compose.onNodeWithText("完成").fetchSemanticsNode().boundsInRoot.top, 1f)
            compose.runOnIdle {
                arrival.value = BluetoothPanel.Row(key, charging, null, true, EarbudControl.UNCONFIRMED)
            }
            compose.onNodeWithText(EarbudControl.Mode.OFF.title).assertIsNotSelected().assertIsNotEnabled()
            compose.runOnIdle {
                arrival.value = BluetoothPanel.Row(key, charging, EarbudControl.NoiseSetting(EarbudControl.Mode.OFF), false, "")
            }
            compose.onNodeWithText(EarbudControl.Mode.OFF.title).assertIsSelected().assertIsEnabled()
            compose.onNodeWithText(EarbudControl.Mode.ANC.title).assertIsEnabled().performClick()
            compose.runOnIdle { assertEquals(EarbudControl.Mode.ANC, requested) }
        } else {
            compose.onNodeWithText(EarbudControl.Mode.TRANSPARENCY.title).assertDoesNotExist()
        }
        if (popup) compose.onNodeWithText("完成").assertIsDisplayed()
        else compose.onNodeWithText("完成").assertDoesNotExist()
        compose.onNodeWithText("OPPO Enco Air4 Pro").assertIsDisplayed()
        compose.onNodeWithText("左耳").assertIsDisplayed()
        if (popup) saveScreenshot("bluetooth-arrival.png")
    }

    private fun saveScreenshot(name: String) {
        compose.waitForIdle()
        val dir=File(requireNotNull(System.getProperty("nativecomplements.screenshots")))
        dir.mkdirs()
        compose.runOnIdle {
            val root=view.rootView
            val bitmap=Bitmap.createBitmap(root.width,root.height,Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            File(dir,name).outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.PNG,100,it)
            }
            bitmap.recycle()
        }
    }
    @Test fun footerFitsNativeSingleLineOn393dpScreen() {
        var width = 0f
        var available = 0f
        compose.setContent {
            val density = LocalDensity.current
            width = rememberTextMeasurer().measure(device.footerText(java.text.NumberFormat.getPercentInstance()),
                TextStyle(fontSize = 14.sp, letterSpacing = 0.14.sp)).size.width.toFloat()
            // The 216dp pill on this screen leaves 148dp after the two 10dp insets and two 24dp icon slots.
            available = with(density) { 148.dp.toPx() }
        }
        compose.runOnIdle { assertTrue("footer width $width > $available", width <= available) }
    }
    @Test fun arrival() { show(true) }
    @Test fun tws5ShowsEffectsForTheConfirmedMode() {
        val key = BluetoothAdapter.getDefaultAdapter().getRemoteDevice("00:11:22:33:44:55")
        val buds = BluetoothPanel.Device("vivo TWS 5", 80, device.left(), null, device.right(),
            EarbudModel.VIVO_TWS_5, true, true, true)
        val confirmed = mutableStateOf(VivoEarbuds.Effect.AUTO.setting())
        var requested: EarbudControl.NoiseSetting? = null
        compose.setContent {
            ComplementsTheme(dynamic = false) {
                Center(listOf(BluetoothPanel.Row(key, buds, confirmed.value, false, "")),
                    changeMode = { _, setting -> requested = setting })
            }
        }
        compose.onNodeWithText("自适应").assertDoesNotExist()
        compose.onNodeWithText("自动调节").assertIsDisplayed()
        compose.onNodeWithText("降噪效果").performClick()
        compose.onNodeWithText("深度降噪").performClick()
        compose.runOnIdle {
            assertEquals(VivoEarbuds.Effect.DEEP.setting(), requested)
            confirmed.value = VivoEarbuds.Effect.DEEP.setting()
        }
        compose.onNodeWithText("深度场景").performClick()
        compose.onNodeWithText("地铁").performClick()
        compose.runOnIdle {
            assertEquals(VivoEarbuds.Effect.METRO.setting(), requested)
            confirmed.value = VivoEarbuds.Effect.STANDARD.setting()
        }
        compose.onNodeWithText("深度场景").assertDoesNotExist()
        compose.onNodeWithText("通透效果").performClick()
        compose.onNodeWithText("人声增强").performClick()
        compose.runOnIdle { assertEquals(VivoEarbuds.Effect.VOICE.setting(), requested) }
    }

    @Test fun centerChangesStrengthAndOnlyExpandsOneDevice() {
        val adapter = BluetoothAdapter.getDefaultAdapter()
        val earbud = adapter.getRemoteDevice("00:11:22:33:44:55")
        val band = adapter.getRemoteDevice("00:11:22:33:44:56")
        val bandName = "Xiaomi Smart Band"
        var requested: EarbudControl.NoiseSetting? = null
        val rows = listOf(
            BluetoothPanel.Row(band, BluetoothPanel.Device(bandName, 48, null, null, null,
                EarbudModel.UNKNOWN, false, false, false), null, false, ""),
            BluetoothPanel.Row(earbud, device, EarbudControl.NoiseSetting(EarbudControl.Mode.ANC,
                EarbudControl.Strength.DEEP), false, ""),
        )
        compose.setContent {
            ComplementsTheme(dynamic = false) {
                view = LocalView.current
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center) {
                    Surface(Modifier.padding(horizontal = 32.dp).widthIn(max = 440.dp),
                        shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Box(Modifier.fillMaxWidth()) {
                            Center(rows, changeMode = { selected, setting ->
                                assertEquals(earbud, selected)
                                requested = setting
                            })
                        }
                    }
                }
            }
        }
        compose.onNodeWithText("左耳").assertIsDisplayed()
        compose.onNodeWithText("降噪强度", substring = true).assertIsDisplayed()
        saveScreenshot("bluetooth-center.png")
        compose.onNodeWithText("降噪强度", substring = true).performClick()
        compose.onNodeWithText("轻度").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(EarbudControl.NoiseSetting(EarbudControl.Mode.ANC, EarbudControl.Strength.LIGHT), requested)
        }
        compose.onNodeWithText(bandName).performClick()
        compose.onNodeWithText("左耳").assertDoesNotExist()
        compose.onNodeWithText("电量  48%").assertIsDisplayed()
        compose.onNodeWithText(bandName).performClick()
        compose.onNodeWithText("电量  48%").assertDoesNotExist()
    }

    @Test fun centerWrapsSingleDeviceWithCaseBatteryUnavailable() {
        show(false, caseCharge = null)
        val heading=compose.onNodeWithText("蓝牙设备中心").fetchSemanticsNode().boundsInRoot
        val done=compose.onNode(hasText("充电仓") and hasText("—")).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        // A single device must not leave the old fixed-height empty middle.
        assertTrue(done.bottom-heading.top < 330 * compose.activity.resources.displayMetrics.density)
    }

    @Test fun centerScrollsThroughTheNativeAlertDialogWithFixedRoundedInsets() {
        val adapter = BluetoothAdapter.getDefaultAdapter()
        val rows = (0..13).map { index ->
            val key = adapter.getRemoteDevice("00:11:22:33:44:" + (10 + index))
            BluetoothPanel.Row(key, BluetoothPanel.Device("设备 $index", 70, null, null, null,
                EarbudModel.UNKNOWN, false, false, false), null, false, "")
        }
        lateinit var dialog: AlertDialog
        lateinit var panel: BluetoothPanel
        compose.runOnUiThread {
            dialog = AlertDialog.Builder(compose.activity, android.R.style.Theme_Material_Light_Dialog_Alert).create()
            panel = BluetoothPanel(dialog, false, false, { _, _ -> }, {}, { throw AssertionError(it) })
            panel.update(rows)
            dialog.show()
            panel.onShown()
        }
        try {
            compose.onNodeWithText("设备 0").assertIsDisplayed()
            compose.runOnIdle {
                val decor = dialog.window!!.decorView
                val scroll = checkNotNull(findScroll(decor))
                val margin = scroll.layoutParams as ViewGroup.MarginLayoutParams
                val gutter = (16 * scroll.resources.displayMetrics.density).let { kotlin.math.round(it).toInt() }
                assertEquals(gutter, scroll.paddingLeft)
                assertEquals(gutter, scroll.paddingRight)
                assertEquals(gutter, margin.topMargin)
                assertEquals(gutter, margin.bottomMargin)
                val outline = Outline()
                val rect = Rect()
                scroll.outlineProvider.getOutline(scroll, outline)
                assertTrue(scroll.clipToOutline && outline.getRect(rect))
                assertEquals(Rect(gutter, 0, scroll.width - gutter, scroll.height), rect)
                assertTrue(outline.radius > 0f)
                assertTrue("Expected overflow through the native viewport", scroll.canScrollVertically(1))
                val origin = IntArray(2).also(scroll::getLocationInWindow)
                val offset = IntArray(2).also(decor::getLocationInWindow)
                val top = origin[1] - offset[1] + scroll.height * .2f
                val bottom = origin[1] - offset[1] + scroll.height * .8f
                fun drag(localX: Float, from: Float, to: Float) {
                    val x = origin[0] - offset[0] + localX
                    val down = SystemClock.uptimeMillis()
                    fun event(action: Int, step: Int) {
                        val e = MotionEvent.obtain(down, down + step * 16, action, x, from + (to - from) * step / 8, 0)
                        try { dialog.dispatchTouchEvent(e) } finally { e.recycle() }
                    }
                    event(MotionEvent.ACTION_DOWN, 0)
                    for (step in 1..8) event(MotionEvent.ACTION_MOVE, step)
                    event(MotionEvent.ACTION_CANCEL, 8)
                }
                drag(scroll.width / 2f, bottom, top)
                val scrolled = scroll.scrollY
                assertTrue("Dragging on a device card should scroll without expanding it", scrolled > 0)
                drag(gutter / 2f, top, bottom)
                assertTrue("Dragging from the side gutter should scroll back", scroll.scrollY < scrolled)
            }
            compose.onNodeWithText("电量  70%").assertDoesNotExist()
        } finally {
            compose.runOnUiThread { dialog.dismiss(); panel.close() }
        }
    }

    private fun findScroll(view: View): ScrollView? = when {
        view is ScrollView && view.getChildAt(0) is ComposeView -> view
        view is ViewGroup -> view.children.firstNotNullOfOrNull(::findScroll)
        else -> null
    }
}
