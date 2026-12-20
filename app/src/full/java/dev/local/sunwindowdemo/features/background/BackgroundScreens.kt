package dev.local.sunwindowdemo.features.background

import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.local.sunwindowdemo.LaunchableApp
import dev.local.sunwindowdemo.core.ui.AppListIcon
import dev.local.sunwindowdemo.core.ui.IconToggleRow
import dev.local.sunwindowdemo.core.ui.SettingRow
import dev.local.sunwindowdemo.core.ui.SettingsGroup
import dev.local.sunwindowdemo.core.ui.SliderRow
import dev.local.sunwindowdemo.core.ui.ToggleRow
import dev.local.sunwindowdemo.core.ui.AppListPicker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun <T> backgroundSettings(read: (android.content.Context) -> T): T {
    val context = LocalContext.current
    val reader by rememberUpdatedState(read)
    var settings by remember(context) { mutableStateOf(read(context)) }
    DisposableEffect(context) {
        val prefs = BackgroundStore.prefs(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            settings = reader(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        settings = reader(context)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return settings
}

@Composable
fun BackgroundWakeLockScreen(apps: List<LaunchableApp>, loaded: Boolean, bottom: Dp) {
    val context = LocalContext.current
    val rules = backgroundSettings { BackgroundStore.wakeLockSettings(it) }
    val eligible by appCatalog(apps)
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    AppListPicker(eligible.orEmpty(), "第三方应用", bottom, loaded = loaded && eligible != null,
        modifier = Modifier.widthIn(max = 680.dp), header = {
            SettingsGroup {
                ToggleRow("限制后台唤醒锁", "适用于所有受支持的第三方应用", rules.enabled()) {
                    BackgroundStore.wakeLocksEnabled(context, it)
                }
            }
        }
    ) { app ->
        val rule = rules.rule(app.packageName)
        val open = expanded == app.packageName
        fun save(rule: BackgroundStore.WakeLockRule?) = BackgroundStore.wakeLockRule(context, app.packageName, rule)
        SettingsGroup {
            val status = when {
                rule == null -> "已豁免"
                rules.overrides().containsKey(app.packageName) -> "自定义"
                else -> "默认规则"
            }
            SettingRow(app.label, status, onClick = { expanded = if (open) null else app.packageName },
                leading = { AppListIcon(app) })
            if (open) {
                ToggleRow("限制此应用", value = rule != null) {
                    save(if (it) BackgroundStore.DEFAULT_WAKE_LOCK_RULE else null)
                }
            }
            if (open && rule != null) {
                SliderRow("退到后台后等待", value = rule.delaySeconds(), range = 0..120, unit = " 秒", steps = 23) {
                    save(BackgroundStore.WakeLockRule(it, rule.budgetSeconds(), rule.periodSeconds()))
                }
                val maxBudget = minOf(60, rule.periodSeconds() - 1)
                SliderRow("每周期可保持清醒", value = rule.budgetSeconds(), range = 1..maxBudget, unit = " 秒",
                    steps = maxBudget - 2) {
                    save(BackgroundStore.WakeLockRule(rule.delaySeconds(), it, rule.periodSeconds()))
                }
                SliderRow("周期长度", value = rule.periodSeconds(), range = 30..300, unit = " 秒", steps = 8) {
                    save(BackgroundStore.WakeLockRule(rule.delaySeconds(), minOf(rule.budgetSeconds(), it - 1), it))
                }
            }
        }
    }
}

@Composable
private fun appCatalog(apps: List<LaunchableApp>, startupOnly: Boolean = false): State<List<LaunchableApp>?> {
    val context = LocalContext.current
    return produceState<List<LaunchableApp>?>(null, apps, context, startupOnly) {
        value = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val registered = apps.associateBy { it.packageName }
            val flags = PackageManager.MATCH_DIRECT_BOOT_AWARE or PackageManager.MATCH_DIRECT_BOOT_UNAWARE
            val candidates = if (startupOnly) {
                pm.getInstalledPackages(flags).mapNotNull { pkg -> pkg.applicationInfo?.let { it.uid to pkg } }
                    .groupBy({ it.first }, { it.second }).values.mapNotNull { it.singleOrNull() }
                    .filter { BackgroundStore.startupEligible(it) }.mapNotNull { it.applicationInfo }
            } else {
                pm.getInstalledApplications(0).groupBy { it.uid }.values.mapNotNull { it.singleOrNull() }
                    .filter { BackgroundStore.eligible(it) }
            }
            val collator = java.text.Collator.getInstance()
            candidates.map { info ->
                registered[info.packageName] ?: LaunchableApp(info.packageName,
                    runCatching { info.loadLabel(pm).toString() }.getOrDefault(info.packageName),
                    null)
            }.sortedWith(compareBy(collator) { it.label })
        }
    }
}

@Composable
fun StartupScreen(apps: List<LaunchableApp>, loaded: Boolean, bottom: Dp) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val eligible by appCatalog(apps, startupOnly = true)
    var statusChanged by remember { mutableIntStateOf(0) }
    val resolve = context.contentResolver
    DisposableEffect(resolve) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { statusChanged++ }
        }
        resolve.registerContentObserver(BackgroundStore.STARTUP_STATUS_URI, false, observer)
        resolve.registerContentObserver(BackgroundStore.URI, false, observer)
        resolve.notifyChange(BackgroundStore.URI, null)
        onDispose { resolve.unregisterContentObserver(observer) }
    }
    val startup by produceState<BackgroundStore.StartupView?>(null, resolve, statusChanged) {
        val snapshot = withContext(Dispatchers.IO) { runCatching { BackgroundStore.startupView(context) }.getOrNull() }
        value = snapshot ?: value ?: BackgroundStore.StartupView.unconfirmed()
    }
    val snapshot = startup
    val controlsAvailable = snapshot?.status() != StartupControl.Arbitration.THANOX
    val groups = remember(eligible, snapshot) {
        val (allowed, blocked) = if (snapshot == null) emptyList<LaunchableApp>() to emptyList()
            else eligible.orEmpty().partition { snapshot.effectivelyAllowed(it.packageName) }
        if (snapshot?.status() == StartupControl.Arbitration.UNKNOWN) {
            linkedMapOf("已开启 %d 个应用" to allowed, "已关闭 %d 个应用" to blocked)
        } else {
            linkedMapOf("允许 %d 个应用自启动" to allowed, "禁止 %d 个应用自启动" to blocked)
        }
    }
    AppListPicker(eligible.orEmpty(), title = null, bottomInset = bottom, loaded = loaded && eligible != null && snapshot != null,
        modifier = Modifier.widthIn(max = 680.dp), groups = groups, header = {
            when (snapshot?.status()) {
                StartupControl.Arbitration.THANOX -> SettingsGroup { SettingRow("Thanox 已激活") }
                StartupControl.Arbitration.UNKNOWN -> SettingsGroup { SettingRow("宿主状态待确认") }
                else -> Unit
            }
        }) { app ->
        val inputMethod = app.packageName == snapshot?.inputMethod()
        IconToggleRow(app.label, subtitle = if (inputMethod) "当前输入法 · 允许自启动" else null,
            value = snapshot?.allowed()?.contains(app.packageName) == true, enabled = controlsAvailable,
            onChange = { enabled ->
                scope.launch {
                    withContext(Dispatchers.IO) {
                        runCatching { BackgroundStore.setAutostart(context, app.packageName, enabled) }
                    }
                    statusChanged++
                }
            }) { AppListIcon(app) }
    }
}
