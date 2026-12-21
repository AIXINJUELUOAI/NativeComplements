package dev.local.sunwindowdemo.features.background

import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.local.sunwindowdemo.LaunchableApp
import dev.local.sunwindowdemo.core.ui.AppListIcon
import dev.local.sunwindowdemo.core.ui.AppListImage
import dev.local.sunwindowdemo.core.ui.AppQueryField
import dev.local.sunwindowdemo.core.ui.IconToggleRow
import dev.local.sunwindowdemo.core.ui.LocalAppQuery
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
                    .filter { BackgroundStore.startupEligible(it) && UserHandle.getUserHandleForUid(it.applicationInfo!!.uid) == Process.myUserHandle() }
                    .mapNotNull { it.applicationInfo }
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

internal class StartupPageState(
    val snapshot: BackgroundStore.StartupView?,
    val selected: MutableLongState,
    val refresh: () -> Unit,
) {
    val profile get() = snapshot?.profiles()?.firstOrNull { it.serial() == selected.longValue }
}

@Composable
internal fun rememberStartupPageState(): StartupPageState {
    val context = LocalContext.current
    var statusChanged by remember { mutableIntStateOf(0) }
    val selected = rememberSaveable { mutableLongStateOf(-1L) }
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
        value = snapshot ?: BackgroundStore.StartupView.unconfirmed()
    }
    val state = StartupPageState(startup, selected) { statusChanged++ }
    LaunchedEffect(startup, selected.longValue) {
        if (startup?.userName() != null && selected.longValue >= 0 && state.profile == null) selected.longValue = -1
    }
    return state
}

@Composable
internal fun StartupUserMenu(state: StartupPageState, pageTitle: String) {
    val snapshot = state.snapshot
    val profiles = snapshot?.profiles().orEmpty()
    val localName = snapshot?.userName()?.takeIf { it.isNotBlank() } ?: "本用户"
    fun name(profile: BackgroundStore.ProfileView): String = profile.name()?.takeIf { it.isNotBlank() } ?: "用户 ${profile.user()}"
    val title = "选择用户: ${state.profile?.let(::name) ?: localName}"
    val collapsedTitle = rememberTextMeasurer().measure(AnnotatedString(pageTitle),
        style = MaterialTheme.typography.titleLarge, maxLines = 1).size.width
    val titleWidth = with(LocalDensity.current) { collapsedTitle.toDp() }
    // Keep room for the back button and collapsed page title; the name uses only what it needs.
    val chrome = if (profiles.isEmpty()) 24.dp else 48.dp
    val labelWidth = (LocalConfiguration.current.screenWidthDp.dp - 64.dp - titleWidth - chrome)
        .coerceAtLeast(20.dp)
    if (profiles.isEmpty()) {
        Text(title, Modifier.padding(horizontal = 12.dp).widthIn(max = labelWidth),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        return
    }
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) {
            Text(title, Modifier.widthIn(max = labelWidth), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Default.KeyboardArrowDown, contentDescription = "切换用户")
        }
        Box(Modifier.align(Alignment.BottomEnd)) {
            val colors = MaterialTheme.colorScheme
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier.widthIn(max = 224.dp).padding(horizontal = 6.dp),
                shape = RoundedCornerShape(20.dp),
                containerColor = colors.surfaceBright,
                tonalElevation = 0.dp,
            ) {
                val users = listOf(-1L to localName) + profiles.map { it.serial() to name(it) }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((serial, label) in users) {
                        val selected = state.selected.longValue == serial
                        val row = Modifier.heightIn(min = 56.dp).clip(RoundedCornerShape(12.dp))
                        DropdownMenuItem(
                            modifier = if (selected) row.background(colors.surfaceContainerHighest) else row,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                            text = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            trailingIcon = {
                                if (selected) Icon(Icons.Default.Check, contentDescription = "当前用户",
                                    modifier = Modifier.size(20.dp), tint = colors.onSurfaceVariant)
                                else Spacer(Modifier.size(20.dp))
                            },
                            onClick = {
                                state.selected.longValue = serial
                                expanded = false
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun StartupScreen(apps: List<LaunchableApp>, loaded: Boolean, bottom: Dp, state: StartupPageState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    val eligible by appCatalog(apps, startupOnly = true)
    val snapshot = state.snapshot
    val profile = state.profile
    val profileCatalog = rememberStartupProfileCatalog(profile)
    val listed = if (state.selected.longValue >= 0) profileCatalog?.apps else eligible
    val status = profile?.status() ?: snapshot?.status()
    val allowed = profile?.allowed() ?: snapshot?.allowed().orEmpty()
    val inputMethod = if (profile != null) profile.inputMethod() else snapshot?.inputMethod()
    val controlsAvailable = status != StartupControl.Arbitration.THANOX
    val groups = remember(listed, status, allowed, inputMethod) {
        val (enabledApps, blocked) = if (snapshot == null) emptyList<LaunchableApp>() to emptyList()
            else listed.orEmpty().partition { it.packageName in allowed || it.packageName == inputMethod }
        if (status == StartupControl.Arbitration.UNKNOWN) {
            linkedMapOf("已开启 %d 个应用" to enabledApps, "已关闭 %d 个应用" to blocked)
        } else {
            linkedMapOf("允许 %d 个应用自启动" to enabledApps, "禁止 %d 个应用自启动" to blocked)
        }
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.padding(horizontal = 32.dp, vertical = 4.dp)) {
            AppQueryField(query, autoFocus = false) { query = it }
        }
        CompositionLocalProvider(LocalAppQuery provides query) {
            key(state.selected.longValue) {
                AppListPicker(listed.orEmpty(), title = null, bottomInset = bottom,
                    loaded = loaded && listed != null && snapshot != null, modifier = Modifier.weight(1f),
                    groups = groups, header = {
                        when (status) {
                            StartupControl.Arbitration.THANOX -> SettingsGroup { SettingRow("Thanox 已激活") }
                            StartupControl.Arbitration.UNKNOWN -> SettingsGroup { SettingRow("宿主状态待确认") }
                            else -> Unit
                        }
                    }) { app ->
                    val icon = rememberStartupAppIcon(app, profileCatalog)
                    IconToggleRow(app.label, subtitle = if (app.packageName == inputMethod) "当前输入法 · 允许自启动" else null,
                        value = app.packageName in allowed, enabled = controlsAvailable,
                        onChange = { enabled ->
                            scope.launch {
                                val saved = withContext(Dispatchers.IO) {
                                    runCatching {
                                        if (profile == null) {
                                            BackgroundStore.setAutostart(context, app.packageName, enabled)
                                            true
                                        } else BackgroundStore.setProfileAutostart(context, profile, app.packageName, enabled)
                                    }.getOrDefault(false)
                                }
                                if (!saved) Toast.makeText(context, "保存失败", Toast.LENGTH_SHORT).show()
                                state.refresh()
                            }
                        }) { AppListImage(icon, clipIcon = profile == null) }
                }
            }
        }
    }
}
