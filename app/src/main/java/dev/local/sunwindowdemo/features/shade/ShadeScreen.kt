package dev.local.sunwindowdemo.features.shade

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.local.sunwindowdemo.core.ui.GroupTitle
import dev.local.sunwindowdemo.core.ui.SettingsGroup
import dev.local.sunwindowdemo.core.ui.SliderRow
import dev.local.sunwindowdemo.core.ui.ToggleRow
import dev.local.sunwindowdemo.core.IconAppearance

enum class ShadeSection { DesktopDisplay, Controls }

@Composable
fun ShadeScreen(bottomInset: Dp = 0.dp, desktopExtras: @Composable () -> Unit = {}, displayExtras: @Composable () -> Unit = {},
                section: ShadeSection = ShadeSection.DesktopDisplay, navigationOptions: @Composable () -> Unit = {}) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(ShadeStore.read(context).getBoolean("enabled")) }
    var appVolume by remember { mutableStateOf(ShadeStore.read(context).getBoolean("appVolume")) }
    var bluetoothCenter by remember { mutableStateOf(ShadeStore.bluetoothOption(context, ShadeStore.BLUETOOTH_CENTER)) }
    var bluetoothPopup by remember { mutableStateOf(ShadeStore.bluetoothOption(context, ShadeStore.BLUETOOTH_POPUP)) }
    var volumePercentage by remember { mutableStateOf(ShadeStore.appVolumePercentage(context)) }
    var drawerMonet by remember { mutableStateOf(ShadeStore.drawerMonet(context)) }
    var coverMonet by remember { mutableStateOf(ShadeStore.coverMonet(context)) }
    var lockscreenDoubleTapSleep by remember { mutableStateOf(ShadeStore.lockscreenDoubleTapSleep(context)) }
    var hideUdfpsBackground by remember { mutableStateOf(ShadeStore.hideUdfpsBackground(context)) }
    var hideUdfpsForeground by remember { mutableStateOf(ShadeStore.hideUdfpsForeground(context)) }
    var udfpsSize by remember { mutableIntStateOf(ShadeStore.udfpsSize(context)) }
    var desktopDoubleTapSleep by remember { mutableStateOf(ShadeStore.desktopDoubleTapSleep(context)) }
    var systemThemed by remember(context) { mutableStateOf(IconAppearance.systemThemed(context)) }
    var offset by remember { mutableIntStateOf(ShadeStore.offset(context)) }
    var notificationIconScale by remember { mutableIntStateOf(ShadeStore.iconScale(context, true)) }
    var systemIconScale by remember { mutableIntStateOf(ShadeStore.iconScale(context, false)) }
    var signalDisplay by remember { mutableStateOf(ShadeStore.read(context).getBoolean("signalDisplay")) }
    val support = shadeHostSupport(section, false)
    val mediaTile = remember(context) {
        QsMediaVolumeTile.supports(context.getSystemService(android.media.AudioManager::class.java))
    }
    var mergeSignalIcons by remember { mutableStateOf(ShadeStore.mergeSignalIcons(context)) }
    var floatingCallRefresh by remember { mutableStateOf(ShadeStore.floatingCallRefresh(context)) }
    DisposableEffect(context) {
        val prefs = ShadeStore.preferences(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            enabled = ShadeStore.read(context).getBoolean("enabled")
            appVolume = ShadeStore.read(context).getBoolean("appVolume")
            volumePercentage = ShadeStore.appVolumePercentage(context)
            bluetoothCenter = ShadeStore.bluetoothOption(context, ShadeStore.BLUETOOTH_CENTER)
            bluetoothPopup = ShadeStore.bluetoothOption(context, ShadeStore.BLUETOOTH_POPUP)
            drawerMonet = ShadeStore.drawerMonet(context)
            coverMonet = ShadeStore.coverMonet(context)
            desktopDoubleTapSleep = ShadeStore.desktopDoubleTapSleep(context)
            lockscreenDoubleTapSleep = ShadeStore.lockscreenDoubleTapSleep(context)
            hideUdfpsBackground = ShadeStore.hideUdfpsBackground(context)
            hideUdfpsForeground = ShadeStore.hideUdfpsForeground(context)
            udfpsSize = ShadeStore.udfpsSize(context)
            offset = ShadeStore.offset(context)
            notificationIconScale = ShadeStore.iconScale(context, true)
            systemIconScale = ShadeStore.iconScale(context, false)
            signalDisplay = ShadeStore.read(context).getBoolean("signalDisplay")
            mergeSignalIcons = ShadeStore.mergeSignalIcons(context)
            floatingCallRefresh = ShadeStore.floatingCallRefresh(context)
        }
        val icons = context.createDeviceProtectedStorageContext().getSharedPreferences(IconAppearance.ICON_PREFS, 0)
        val themeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            systemThemed = IconAppearance.systemThemed(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        icons.registerOnSharedPreferenceChangeListener(themeListener)
        onDispose {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
            icons.unregisterOnSharedPreferenceChangeListener(themeListener)
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 24.dp + bottomInset)) {
        if (section == ShadeSection.DesktopDisplay) {
            GroupTitle("桌面")
            SettingsGroup {
                ToggleRow("双击桌面锁屏", value = desktopDoubleTapSleep) {
                    ShadeStore.setDesktopDoubleTapSleep(context, it)
                }
                desktopExtras()
                ToggleRow("抽屉莫奈图标",
                    value = drawerMonet && systemThemed, enabled = systemThemed) { ShadeStore.setDrawerMonet(context, it) }
                ToggleRow("遮罩莫奈图标", value = coverMonet && systemThemed, enabled = systemThemed) { ShadeStore.setCoverMonet(context, it) }
                navigationOptions()
            }
            GroupTitle("锁屏")
            SettingsGroup {
                ToggleRow("双击锁屏空白处息屏", value = lockscreenDoubleTapSleep) {
                    ShadeStore.setLockscreenDoubleTapSleep(context, it)
                }
                if (support has ShadeHostStatus.FINGERPRINT) {
                    ToggleRow("隐藏屏下指纹背景", value = hideUdfpsBackground) {
                        ShadeStore.setUdfpsHidden(context, false, it)
                    }
                    ToggleRow("移除屏下指纹前景图标",
                        value = hideUdfpsForeground) { ShadeStore.setUdfpsHidden(context, true, it) }
                    if (support has ShadeHostStatus.FINGERPRINT_SIZE && !hideUdfpsBackground && !hideUdfpsForeground) {
                        SliderRow("指纹背景大小",
                            value = udfpsSize, range = LockscreenFingerprintLayers.MIN_SIZE..LockscreenFingerprintLayers.MAX_SIZE,
                            unit = "%") { ShadeStore.setUdfpsSize(context, it) }
                    }
                }
            }
            if (android.os.Build.VERSION.SDK_INT == 37 &&
                android.os.Process.myUserHandle() == android.os.UserHandle.getUserHandleForUid(android.os.Process.SYSTEM_UID)) {
                GroupTitle("显示")
                SettingsGroup {
                    ToggleRow("视频悬浮窗保持高刷",
                        value = floatingCallRefresh) { ShadeStore.setFloatingCallRefresh(context, it) }
                    displayExtras()
                    OutdoorRefreshOptions(shadeHostSupport(section, true))
                }
            }
        }
        if (section == ShadeSection.Controls) {
            GroupTitle("状态栏")
            SettingsGroup {
                ToggleRow("信号显示调整", value = signalDisplay) { ShadeStore.setSignalDisplay(context, it) }
                if (support has ShadeHostStatus.SIGNAL) {
                    ToggleRow("合并信号图标", value = mergeSignalIcons) { ShadeStore.setMergeSignalIcons(context, it) }
                }
                SliderRow("通知图标大小", value = notificationIconScale, range = 80..120, unit = "%") {
                    ShadeStore.setIconScale(context, true, it)
                }
                SliderRow("系统状态图标大小", value = systemIconScale, range = 80..120, unit = "%") {
                    ShadeStore.setIconScale(context, false, it)
                }
                SliderRow("图标垂直位置", value = offset, range = -32..32, unit = " dp") {
                    ShadeStore.setOffset(context, it)
                }
            }
            GroupTitle("控制中心")
            SettingsGroup {
                ToggleRow("横屏双栏", value = enabled) { ShadeStore.setEnabled(context, it) }
                if (android.os.Build.VERSION.SDK_INT == 37 &&
                    android.os.Process.myUserHandle() == android.os.UserHandle.getUserHandleForUid(android.os.Process.SYSTEM_UID)) {
                    ToggleRow("蓝牙设备中心", value = bluetoothCenter) {
                        ShadeStore.setBluetoothOption(context, ShadeStore.BLUETOOTH_CENTER, it)
                    }
                    ToggleRow("耳机连接弹窗", value = bluetoothPopup) {
                        ShadeStore.setBluetoothOption(context, ShadeStore.BLUETOOTH_POPUP, it)
                    }
                }
            }
            if (support has ShadeHostStatus.SLIDERS || mediaTile) QsSliderSettings(support, mediaTile)
            QsGridSettings(support)
            if (support has ShadeHostStatus.MIXER) {
                GroupTitle("音量")
                SettingsGroup {
                    ToggleRow("独立应用音量", value = appVolume) {
                        ShadeStore.setAppVolume(context, it)
                    }
                    ToggleRow("显示音量百分比", value = volumePercentage, enabled = appVolume) {
                        ShadeStore.setAppVolumePercentage(context, it)
                    }
                }
            }
        }
    }
}

internal infix fun Int.has(flag: Int): Boolean = this and flag != 0

@Composable
private fun shadeHostSupport(section: ShadeSection, display: Boolean): Int {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var support by remember(context, section, display) { mutableIntStateOf(0) }
    DisposableEffect(context, lifecycle, section, display) {
        var generation = 0
        fun refresh() {
            val requested = ++generation
            ShadeHostStatus.read(context, display) { value -> if (requested == generation) support = value }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh()
            if (event == Lifecycle.Event.ON_PAUSE) generation++
        }
        lifecycle.addObserver(observer)
        onDispose {
            generation++
            lifecycle.removeObserver(observer)
        }
    }
    return support
}
