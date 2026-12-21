package dev.local.sunwindowdemo

import android.app.Activity
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ProviderInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.view.View
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import dev.local.sunwindowdemo.core.ui.ComplementsTheme
import dev.local.sunwindowdemo.features.background.BackgroundProvider
import dev.local.sunwindowdemo.features.background.BackgroundStore
import dev.local.sunwindowdemo.features.background.StartupControl
import dev.local.sunwindowdemo.features.background.StartupPageState
import dev.local.sunwindowdemo.features.background.StartupUserMenu
import dev.local.sunwindowdemo.features.edgetouch.EdgeTouchScreen
import dev.local.sunwindowdemo.features.edgetouch.EdgeTouchStore
import dev.local.sunwindowdemo.features.floatingwindow.ui.GestureScreen
import dev.local.sunwindowdemo.features.floatingwindow.ui.WindowScreen
import dev.local.sunwindowdemo.features.suggestions.SuggestionScreen
import dev.local.sunwindowdemo.features.suggestions.SuggestionRules
import dev.local.sunwindowdemo.features.suggestions.SuggestionStore
import dev.local.sunwindowdemo.home.HomeScreen
import dev.local.sunwindowdemo.navigation.ModuleApp
import dev.local.sunwindowdemo.navigation.Page
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowBinder
import org.robolectric.shadows.ShadowContentResolver
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w412dp-h915dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ManagementUiTest {
    @get:Rule val compose = createRobolectricComposeRule()
    private lateinit var captureView: View

    @Test fun nativeEdgeSwitchAppearsOnlyAfterCheckAndScreenOverlayControlIsGone() {
        val prefs = EdgeTouchStore.preferences(compose.activity)
        compose.setContent { ComplementsTheme(dynamic = false) { EdgeTouchScreen() } }
        compose.onNodeWithText("检验原厂防误触").assertIsDisplayed()
        compose.onNodeWithText("启用原厂防误触").assertDoesNotExist()
        compose.onNodeWithText("显示实际禁触区").assertDoesNotExist()
        compose.runOnIdle { prefs.edit().putString("native_checked", android.os.Build.FINGERPRINT).commit() }
        compose.onNodeWithText("启用原厂防误触").assertIsDisplayed()
    }

    @Test fun startupListExcludesSystemAppsAndThanoxTurnsSavedSwitchOff() {
        val context = compose.activity
        val pkg = "test.background.example"
        val resolve = context.contentResolver
        val uri = BackgroundStore.URI
        val provider = BackgroundProvider().apply {
            attachInfo(context, ProviderInfo().apply { authority = uri.authority })
            ShadowContentResolver.registerProviderInternal(uri.authority, this)
        }
        Settings.Global.putInt(resolve, Settings.Global.BOOT_COUNT, 42)
        BackgroundStore.prefs(context).edit().clear().putBoolean("enabled", true).commit()
        Shadows.shadowOf(context.packageManager).installPackage(PackageInfo().apply {
            packageName = pkg
            firstInstallTime = 1
            applicationInfo = ApplicationInfo().apply {
                packageName = pkg; uid = 12000; processName = pkg; nonLocalizedLabel = "后台测试应用"
            }
        })
        mapOf(
            "系统测试应用" to ApplicationInfo.FLAG_SYSTEM,
            "预装更新测试应用" to ApplicationInfo.FLAG_UPDATED_SYSTEM_APP,
            "持久测试应用" to ApplicationInfo.FLAG_PERSISTENT,
            "共享测试应用" to 0,
        ).entries.forEachIndexed { index, (label, flags) ->
            val excluded = "test.background.excluded$index"
            Shadows.shadowOf(context.packageManager).installPackage(PackageInfo().apply {
                packageName = excluded
                firstInstallTime = 1
                if (flags == 0) sharedUserId = "test.background.shared"
                applicationInfo = ApplicationInfo().apply {
                    packageName = excluded; uid = 12001 + index; this.flags = flags; nonLocalizedLabel = label
                }
            })
        }
        val controller = WindowController(context)
        val label = "后台测试应用"
        val row = compose.onNodeWithText(label)
        fun report(status: String, inputMethod: String? = null) = compose.runOnIdle {
            ShadowBinder.setCallingUid(Process.SYSTEM_UID)
            val extras = inputMethod?.let { Bundle().apply { putString("input_method", it) } }
            try { provider.call("report_startup_status", status, extras) }
            finally { ShadowBinder.setCallingUid(context.applicationInfo.uid) }
        }
        ShadowBinder.setCallingUid(context.applicationInfo.uid)
        try {
            compose.setContent {
                ComplementsTheme(dynamic = false) {
                    ModuleApp(controller, Page.Startup, {}, back = {})
                }
            }
            compose.onNodeWithText("后台管理").assertDoesNotExist()
            compose.onNodeWithTag("page-title-自启动管理").assertIsDisplayed()
            compose.waitUntil(10_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("宿主状态待确认").assertExists()
            listOf("后台运行", "高级设置", "关联启动", "启用自启动控制", "系统测试应用",
                "预装更新测试应用", "持久测试应用", "共享测试应用").forEach { excluded ->
                compose.onNodeWithText(excluded).assertDoesNotExist()
            }
            compose.onNode(hasSetTextAction()).assertIsDisplayed().performClick().performTextInput(" test.BACKGROUND ")
            row.assertExists()
            compose.onNode(hasSetTextAction()).performTextClearance()
            compose.onNodeWithTag("page-title-自启动管理").assertIsDisplayed()
            report("AVAILABLE", pkg)
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText("当前输入法 · 允许自启动").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("允许 1 个应用自启动").assertExists()
            row.assertIsEnabled().assertIsOff()
            report("AVAILABLE")
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText("禁止 1 个应用自启动").fetchSemanticsNodes().isNotEmpty()
            }
            row.assertIsEnabled().assertIsOff().performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText("允许 1 个应用自启动").fetchSemanticsNodes().isNotEmpty()
            }
            row.assertIsOn()
            report("THANOX")
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText("Thanox 已激活").fetchSemanticsNodes().isNotEmpty()
            }
            row.assertIsOff().assertIsNotEnabled()
            assertFalse(pkg in BackgroundStore.startupSettings(context).allowed())
            report("AVAILABLE")
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText("Thanox 已激活").fetchSemanticsNodes().isEmpty()
            }
            compose.onNodeWithText("宿主状态待确认").assertDoesNotExist()
            row.assertIsOff().assertIsEnabled()
            compose.onNodeWithText("禁止 1 个应用自启动").assertExists()
        } finally {
            ShadowBinder.setCallingUid(Process.myUid())
            controller.close()
        }
    }

    @Test fun startupUserMenuShowsActualNamesAndBecomesReadOnlyForOneUser() {
        val available = StartupControl.Arbitration.AVAILABLE
        val clone = BackgroundStore.ProfileView(10, 17, "测试分身", emptyList(), available, emptySet(), null)
        var profiles by mutableStateOf(listOf(clone))
        compose.setContent {
            ComplementsTheme(dynamic = false) {
                val selected = remember { mutableLongStateOf(-1) }
                val view = BackgroundStore.StartupView(available, emptySet(), null, "测试用户", profiles)
                StartupUserMenu(StartupPageState(view, selected) {}, "自启动管理")
            }
        }
        compose.onNodeWithText("选择用户: 测试用户").assertHasClickAction().performClick()
        compose.onNodeWithText("测试分身").assertIsDisplayed().performClick()
        compose.onNodeWithText("选择用户: 测试分身").assertIsDisplayed()
        compose.runOnIdle { profiles = emptyList() }
        compose.onNodeWithContentDescription("切换用户").assertDoesNotExist()
        compose.onNodeWithText("选择用户: 测试用户").assertHasNoClickAction()
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        val directory = File(requireNotNull(System.getProperty("nativecomplements.screenshots")))
        directory.mkdirs()
        compose.runOnIdle {
            val view = captureView.rootView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test fun homeHasOnlyImplementedFeatureAndNavigates() {
        var selected = false
        var harassmentSelected = false
        compose.setContent {
            captureView = LocalView.current
            ComplementsTheme(dynamic = false) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 32.dp)) {
                        androidx.compose.material3.Text("类原生补全", style = MaterialTheme.typography.headlineLarge, modifier = Modifier.padding(12.dp, 20.dp, 12.dp, 28.dp))
                        HomeScreen(onWindow = { selected = true }, onAbout = {}, onHarassment = { harassmentSelected = true })
                    }
                }
            }
        }
        compose.onNodeWithText("游戏工具").assertDoesNotExist()
        compose.onNodeWithText("小窗").assertIsDisplayed()
        compose.onNodeWithText("来电拦截").assertDoesNotExist()
        compose.onNodeWithText("短信拦截").assertDoesNotExist()
        compose.onNodeWithText("骚扰拦截").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(harassmentSelected) }
        screenshot("home-light")
        compose.onNodeWithText("小窗").performClick()
        compose.runOnIdle { assertTrue(selected) }
    }

    @Test fun harassmentPageNavigatesToExistingSettingsAndRecords() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val controller = WindowController(activity.get())
        var selected: Page? = null
        var wentBack = false
        try {
            compose.setContent {
                ComplementsTheme(dynamic = false) {
                    ModuleApp(controller, Page.Harassment, { selected = it }, { wentBack = true })
                }
            }
            compose.onNodeWithTag("page-title-骚扰拦截").assertIsDisplayed()
            listOf("来电拦截" to Page.Calls, "短信拦截" to Page.Sms,
                "来电记录" to Page.Records, "短信记录" to Page.SmsRecords).forEach { (label, page) ->
                compose.onNodeWithText(label).performScrollTo().performClick()
                compose.runOnIdle { assertEquals(page, selected) }
            }
            compose.onNodeWithContentDescription("返回").performClick()
            compose.runOnIdle { assertTrue(wentBack) }
        } finally {
            controller.close(); activity.destroy()
        }
    }

    @Test fun windowPageOffersSettingsWithoutDeveloperTools() {
        var page: Page? = null
        compose.setContent {
            captureView = LocalView.current
            ComplementsTheme(dynamic = false) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                        androidx.compose.material3.Text("小窗设置", style = MaterialTheme.typography.headlineLarge, modifier = Modifier.padding(12.dp, 24.dp, 12.dp, 28.dp))
                        WindowScreen(WindowPreferences(), { page = it }, {})
                    }
                }
            }
        }
        screenshot("window-light")
        compose.onNodeWithText("小窗入口与菜单").performClick()
        compose.runOnIdle { assertEquals(Page.Gestures, page) }
        compose.onNodeWithText("快捷应用").assertDoesNotExist()
        compose.onNodeWithText("诊断与恢复").assertDoesNotExist()
        compose.onNodeWithText("启用小窗").assertExists()
    }

    @Test fun gesturePageOffersCornerEntryWithoutRetiredToggles() {
        compose.setContent {
            ComplementsTheme(dynamic = false) {
                Surface {
                    Column {
                        GestureScreen(WindowPreferences(), { _, _ -> }, { _, _ -> })
                    }
                }
            }
        }
        compose.onNodeWithText("角落滑动呼出").assertDoesNotExist()
        compose.onNodeWithText("角落热区边长").assertExists()
        compose.onNodeWithText("菜单背景模糊").assertExists()
        compose.onNodeWithText("长侧滑打开小窗").assertDoesNotExist()
        compose.onNodeWithText("关闭顶部提示").assertDoesNotExist()
    }

    @Test fun suggestionPageUsesIconListAndButtonSheet() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val controller = WindowController(activity.get())
        try {
            compose.setContent {
                captureView = LocalView.current
                ComplementsTheme(dynamic = false) {
                    Surface(color = MaterialTheme.colorScheme.background) {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
                            SuggestionScreen(controller.apps, controller.catalogLoaded, onSupportedApps = {})
                        }
                    }
                }
            }
            compose.onNodeWithText("启用快捷建议").assertExists()
            compose.onNodeWithText("手电筒").assertExists()
            compose.onNodeWithText("本次常亮").assertExists()
            compose.onNodeWithText("蓝牙音频设备").assertExists()
            compose.onNodeWithText("验证码填充").assertExists()
            compose.onNodeWithText("链接与分享口令").assertExists()
            compose.onNodeWithText("地址与地点").assertExists()
            compose.onNodeWithText("屏幕旋转").assertExists()
            compose.onNodeWithText("以小窗打开").assertExists()
            compose.onNodeWithText("短信读取").assertDoesNotExist()
            screenshot("suggestion-page")
            compose.onNodeWithText("按钮显示").performScrollTo().performClick()
            compose.onNodeWithText("显示时长").assertExists()
            compose.onNodeWithText("按钮大小").assertExists()
        } finally {
            controller.close(); activity.destroy()
        }
    }

    @Test fun suggestionLinksNavigateToCatalogAndBackWithoutChangingSwitch() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val context = activity.get()
        val controller = WindowController(context)
        SuggestionStore.preferences(context).edit().putBoolean("links", true).commit()
        var page by mutableStateOf(Page.Suggestions)
        try {
            compose.setContent {
                ComplementsTheme(dynamic = false) {
                    ModuleApp(controller, page, { page = it }, { page = Page.Suggestions })
                }
            }
            compose.onNodeWithContentDescription("链接与分享口令").performScrollTo().assertIsOn().performClick()
            compose.runOnIdle {
                assertEquals(Page.Suggestions, page)
                assertFalse(SuggestionStore.read(context).getBoolean("links"))
            }
            compose.onNodeWithText("链接与分享口令").performScrollTo().performClick()
            compose.runOnIdle {
                assertEquals(Page.SuggestionApps, page)
                assertFalse(SuggestionStore.read(context).getBoolean("links"))
                assertTrue(controller.apps.none { installed -> SuggestionRules.catalog().any { it.packageName() == installed.packageName } })
            }
            compose.onNodeWithTag("page-title-链接与分享口令").assertExists()
            compose.onNodeWithText("仅展示适配范围", substring = true).assertDoesNotExist()
            compose.onNodeWithText("使用本地启发式", substring = true).assertDoesNotExist()
            SuggestionRules.catalog().forEach { app ->
                compose.onNodeWithText(app.displayName()).performScrollTo().assertIsDisplayed()
                val support = if (app.supportsShareText()) "链接与分享口令/文本" else "链接"
                compose.onNodeWithText("$support\n${app.domains().joinToString("、")}").performScrollTo().assertIsDisplayed()
            }
            compose.onNodeWithText("大众点评").assertDoesNotExist()
            compose.onNodeWithContentDescription("返回").performClick()
            compose.runOnIdle { assertEquals(Page.Suggestions, page) }
            compose.onNodeWithContentDescription("链接与分享口令").performScrollTo().assertIsOff().performClick()
            compose.runOnIdle { assertTrue(SuggestionStore.read(context).getBoolean("links")) }
            compose.onNodeWithText("链接与分享口令").performClick()
            compose.onNodeWithContentDescription("返回").performClick()
            compose.onNodeWithContentDescription("链接与分享口令").performScrollTo().assertIsOn()
        } finally {
            SuggestionStore.preferences(context).edit().remove("links").commit()
            controller.close(); activity.destroy()
        }
    }

    @Test fun gestureToggleWritesOriginalPreferenceAndSurvivesReload() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("corner", Context.MODE_PRIVATE).edit().clear().commit()
        val store = WindowPreferenceStore(context)
        compose.setContent {
            captureView = LocalView.current
            var prefs by remember { mutableStateOf(store.read()) }
            ComplementsTheme(dark = true, dynamic = false) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                        androidx.compose.material3.Text("小窗入口与菜单", style = MaterialTheme.typography.headlineLarge, modifier = Modifier.padding(12.dp, 24.dp, 12.dp, 28.dp))
                        GestureScreen(prefs, { key, value -> store.boolean(key, value); prefs = store.read() }, { key, value -> store.number(key, value); prefs = store.read() })
                    }
                }
            }
        }
        compose.onNodeWithText("菜单背景模糊").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(Config(context).menuBlur()); assertTrue(WindowPreferenceStore(context).read().menuBlur) }
        screenshot("gestures-dark")
    }

    @Test fun migratedPreferencesKeepDemoDefaultsOrderAndBounds() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val raw = context.getSharedPreferences("corner", Context.MODE_PRIVATE)
        raw.edit().clear().putInt("heat", 24).putString("apps", "com.test.two,com.test.one").putBoolean("hideRecents", true).commit()
        val store = WindowPreferenceStore(context)
        assertEquals(36, store.read().heat)
        assertEquals(listOf("com.test.two", "com.test.one"), store.read().apps)
        assertTrue(store.read().hideRecents)
        assertEquals(90, store.read().selectionDistance)
        assertEquals(false, store.read().doubleClose)
        store.number("heat", 100)
        assertEquals(72, Config(context).heat())
        store.apps(listOf("com.test.one", "com.test.one", "bad", "com.test.two", "com.test.three", "com.test.four", "com.test.five", "com.test.six"))
        assertEquals(listOf("com.test.one", "com.test.two", "com.test.three", "com.test.four", "com.test.five", "com.test.six"), Config(context).apps())
        store.blocked(setOf("com.test.one"))
        assertEquals(setOf("com.test.one"), Config(context).blocked())
    }
}
