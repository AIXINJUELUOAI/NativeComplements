@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.local.sunwindowdemo.features.background

import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.local.sunwindowdemo.core.ui.SettingsMenu
import dev.local.sunwindowdemo.LaunchableApp
import dev.local.sunwindowdemo.core.ui.AppListIcon
import dev.local.sunwindowdemo.core.ui.GroupTitle
import dev.local.sunwindowdemo.core.ui.Hint
import dev.local.sunwindowdemo.core.ui.LocalAppQuery
import dev.local.sunwindowdemo.core.ui.SettingRow
import dev.local.sunwindowdemo.core.ui.SettingsGroup
import dev.local.sunwindowdemo.core.ui.SliderRow
import dev.local.sunwindowdemo.core.ui.ToggleRow
import dev.local.sunwindowdemo.features.background.BackgroundPolicy.*
import dev.local.sunwindowdemo.features.gamemode.AppListPicker
import kotlinx.coroutines.Dispatchers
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
    val eligible by appCatalog(apps, manageable = true)
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    AppListPicker(eligible.orEmpty(), "第三方应用", bottom, loaded = loaded && eligible != null,
        modifier = Modifier.widthIn(max = 680.dp).padding(horizontal = 16.dp), header = {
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
fun BackgroundAppActions(pkg: String) {
    val context = LocalContext.current
    var shown by remember(pkg) { mutableStateOf(false) }
    Box {
        IconButton(onClick = { shown = true }) {
            Icon(Icons.Default.MoreVert, "批量设置进程")
        }
        SettingsMenu(shown, onDismissRequest = { shown = false }) {
            DropdownMenuItem(shape = MenuDefaults.standaloneItemShape,
                colors = MenuDefaults.selectableItemColors(), text = { Text("全部放行") }, onClick = {
                shown = false
                BackgroundStore.batch(context, pkg, Action.ALLOW)
            })
            DropdownMenuItem(shape = MenuDefaults.standaloneItemShape,
                colors = MenuDefaults.selectableItemColors(), text = { Text("全部冻结") }, onClick = {
                shown = false
                BackgroundStore.batch(context, pkg, Action.FREEZE)
            })
            DropdownMenuItem(shape = MenuDefaults.standaloneItemShape,
                colors = MenuDefaults.selectableItemColors(), text = { Text("恢复默认") }, onClick = {
                shown = false
                BackgroundStore.batch(context, pkg, null)
            })
        }
    }
}

@Composable
private fun appCatalog(apps: List<LaunchableApp>, manageable: Boolean): State<List<LaunchableApp>?> {
    val context = LocalContext.current
    return produceState<List<LaunchableApp>?>(null, apps, context, manageable) {
        value = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val registered = apps.associateBy { it.packageName }
            val installed = pm.getInstalledApplications(0)
            val candidates = if (manageable) installed.groupBy { it.uid }.values.mapNotNull { it.singleOrNull() } else installed
            candidates.filter { if (manageable) BackgroundStore.eligible(it) else BackgroundStore.userInstalled(it) }.map { info ->
                registered[info.packageName] ?: LaunchableApp(info.packageName,
                    runCatching { info.loadLabel(pm).toString() }.getOrDefault(info.packageName),
                    null)
            }
        }
    }
}

@Composable
fun BackgroundList(apps: List<LaunchableApp>, loaded: Boolean, bottom: Dp, openApp: (String) -> Unit) {
    val context = LocalContext.current
    val settings = backgroundSettings { BackgroundStore.settings(it) }
    val eligible by appCatalog(apps, manageable = true)
    AppListPicker(eligible.orEmpty(), title = null, bottomInset = bottom, loaded = loaded && eligible != null,
        modifier = Modifier.widthIn(max = 680.dp).padding(horizontal = 16.dp), header = {
            SettingsGroup {
                ToggleRow("启用后台管理", value = settings.enabled()) { BackgroundStore.enabled(context, it) }
                ToggleRow("启用自启动", value = settings.autostartEnabled()) { BackgroundStore.autostartEnabled(context, it) }
            }
        }
    ) { app ->
        SettingsGroup {
            SettingRow(app.label, onClick = { openApp(app.packageName) }, leading = { AppListIcon(app) })
        }
    }
}

@Composable
fun BackgroundAppScreen(pkg: String?, openAdvanced: (String) -> Unit) {
    val context = LocalContext.current
    if (pkg == null) return
    val settings = backgroundSettings { BackgroundStore.settings(it) }
    val rule = settings.rule(pkg)
    SettingsGroup {
        ToggleRow("自启动", value = rule.autostart()) { BackgroundStore.autostart(context, pkg, it) }
        choiceRow("后台运行", rule.mode(), Mode.entries, ::modeLabel) {
            BackgroundStore.mode(context, pkg, it)
        }
        ToggleRow("保持运行", value = rule.keepActive()) {
            BackgroundStore.keepActive(context, pkg, it)
        }
        SettingRow("高级设置", onClick = { openAdvanced(pkg) })
    }
}

@Composable
fun BackgroundAdvancedScreen(pkg: String?) {
    val context = LocalContext.current
    if (pkg == null) return
    val rule = backgroundSettings { BackgroundStore.settings(it) }.rule(pkg)
    var observed by remember(context, pkg) { mutableStateOf(BackgroundStore.observedProcesses(context, pkg)) }
    DisposableEffect(context, pkg) {
        val prefs = BackgroundStore.prefs(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == BackgroundStore.OBSERVED + pkg) observed = BackgroundStore.observedProcesses(context, pkg)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val processes by produceState<Pair<String, List<String>>?>(null, pkg, context) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val info = context.packageManager.getPackageInfo(pkg, PackageManager.GET_ACTIVITIES or
                    PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS)
                val app = info.applicationInfo ?: return@runCatching null
                if (!BackgroundStore.eligible(app)) return@runCatching null
                val main = app.processName ?: pkg
                main to (listOf(main) + info.activities.orEmpty().mapNotNull { it.processName } +
                    info.services.orEmpty().mapNotNull { it.processName } + info.receivers.orEmpty().mapNotNull { it.processName } +
                    info.providers.orEmpty().mapNotNull { it.processName }).distinct()
            }.getOrNull() ?: ("" to emptyList())
        }
    }
    val details = processes
    if (details == null) {
        LinearProgressIndicator()
        return
    }
    val (main, declared) = details
    if (declared.isEmpty()) {
        Hint("未找到可配置的应用进程。")
        return
    }
    if (rule.mode() == Mode.DENY && BackgroundPolicy.supportsPlaybackOverride(pkg)) {
        SettingsGroup {
            ToggleRow("后台播放保护", value = rule.playbackProtected()) {
                BackgroundStore.protectPlayback(context, pkg, it)
            }
        }
    }
    GroupTitle("进程操作")
    val query = LocalAppQuery.current.trim()
    val others = (declared + observed + rule.actions().keys + rule.retainedProcesses()).toSortedSet()
    others.remove(main)
    val names = (listOf(main) + others).filter { it.contains(query, ignoreCase = true) }
    if (names.isEmpty()) Hint("没有匹配的进程")
    else SettingsGroup {
        val choices = listOf(null, Action.ALLOW, Action.FREEZE)
        for (name in names) key(name) {
            val retained = rule.protectsProcess(name, main)
            choiceRow(name, rule.actions()[name], choices, ::actionLabel,
                currentLabel = actionLabel(BackgroundPolicy.action(rule, pkg, name, main)),
                extra = { dismiss ->
                    DropdownMenuItem(checked = retained, shapes = MenuDefaults.itemShapes(),
                        colors = MenuDefaults.selectableItemColors(),
                        text = { Text("降低进程回收优先级") },
                        leadingIcon = { Checkbox(retained, onCheckedChange = null) },
                        modifier = Modifier.semantics {
                            role = Role.Checkbox
                            toggleableState = ToggleableState(retained)
                        },
                        onCheckedChange = { checked ->
                            dismiss()
                            BackgroundStore.protectProcess(context, pkg, name, main, checked)
                        },
                    )
                }
            ) { BackgroundStore.process(context, pkg, name, it) }
        }
    }
}

@Composable
private fun <T> choiceRow(title: String, current: T, choices: List<T>, label: (T) -> String,
                          currentLabel: String = label(current),
                          extra: @Composable (dismiss: () -> Unit) -> Unit = {}, save: (T) -> Unit) {
    var shown by remember { mutableStateOf(false) }
    Box {
        SettingRow(title, currentLabel, onClick = { shown = true })
        SettingsMenu(shown, onDismissRequest = { shown = false }) {
            choices.forEach { choice -> DropdownMenuItem(selected = choice == current, shapes = MenuDefaults.itemShapes(),
                colors = MenuDefaults.selectableItemColors(), text = { Text(label(choice)) }, onClick = { shown = false; save(choice) }) }
            extra { shown = false }
        }
    }
}

private fun modeLabel(mode: Mode) = when (mode) {
    Mode.SMART -> "智能后台"
    Mode.ALLOW -> "允许后台运行"
    Mode.DENY -> "限制后台运行"
}

private fun actionLabel(action: Action?) = when (action) {
    null -> "跟随应用设置"
    Action.ALLOW -> "放行"
    Action.FREEZE -> "冻结"
}
