@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.local.sunwindowdemo.features.multiapp

import android.content.Context
import android.content.pm.LauncherApps
import android.os.Bundle
import android.os.Process
import android.os.UserManager
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.os.bundleOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.local.sunwindowdemo.LaunchableApp
import dev.local.sunwindowdemo.core.ui.AppListIcon
import dev.local.sunwindowdemo.core.ui.AppListImage
import dev.local.sunwindowdemo.core.ui.AppListPicker
import dev.local.sunwindowdemo.core.ui.SettingRow
import dev.local.sunwindowdemo.core.ui.SettingsGroup
import dev.local.sunwindowdemo.core.ui.SettingsMenu
import dev.local.sunwindowdemo.core.ui.rasterizeAppIcon
import dev.local.sunwindowdemo.core.ui.rasterizeBadgedAppIcon
import dev.local.sunwindowdemo.features.multiapp.MultiAppChannel.Action
import dev.local.sunwindowdemo.features.multiapp.MultiAppControl.ProfileCleanup
import dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Status
import dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Install
import dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Instance
import dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Snapshot
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

@Composable
internal fun MultiAppScreen(apps: List<LaunchableApp>, loaded: Boolean, bottom: Dp) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<Snapshot?>(null) }
    var generation by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var remove by remember { mutableStateOf<Instance?>(null) }
    var styles by remember { mutableStateOf(false) }

    DisposableEffect(context, lifecycle) {
        val watch = runCatching { MultiAppWatch.connect(context, { generation++ }, { generation++ }) }.getOrNull()
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) generation++ }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            watch?.close()
        }
    }
    LaunchedEffect(generation, busy) {
        if (busy) return@LaunchedEffect
        delay(80)
        val result = multiAppRequest(context, Action.READ)
        snapshot = result.snapshot()
        loading = false
    }
    val source by produceState<Map<String, Install>?>(null, apps, generation) {
        value = withContext(Dispatchers.IO) {
            val users = context.getSystemService(UserManager::class.java)
            val serial = users?.getSerialNumberForUser(Process.myUserHandle()) ?: -1
            if (serial < 0) emptyMap() else apps.mapNotNull { app ->
                val info = runCatching { MultiAppPlatform.packageInfo(context, app.packageName) }.getOrNull()
                MultiAppPlatform.identity(info, MultiAppPlatform.user(Process.myUid()), serial)
                    ?.let { it.pkg() to it }
            }.toMap()
        }
    }
    val current = snapshot
    val catalog = remember(apps, source, current) {
        val originals = apps.filter { source?.containsKey(it.packageName) == true }
        val known = originals.mapTo(HashSet()) { it.packageName }
        val extra = current?.instances().orEmpty().map { it.install().pkg() }.distinct()
            .filterNot(known::contains).map { LaunchableApp(it, it) }
        originals + extra
    }
    val copies = remember(current) { current?.instances().orEmpty().groupBy { it.install().pkg() } }

    fun mutate(action: Action, args: Bundle) {
        if (busy) return
        busy = true
        scope.launch {
            val result = multiAppRequest(context, action, args)
            snapshot = result.snapshot()
            busy = false
            operationMessage(result)?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
        }
    }

    AppListPicker(catalog, title = null, bottomInset = bottom, loaded = loaded && source != null && !loading,
        groups = linkedMapOf("已多开 · %d" to catalog.filter { !copies[it.packageName].isNullOrEmpty() },
            "应用 · %d" to catalog.filter { copies[it.packageName].isNullOrEmpty() }),
        header = {
            SettingsGroup {
                Box {
                    SettingRow("分身角标", onClick = if (current != null && !busy) ({ styles = true }) else null,
                        trailing = { Text(if (current?.numbered() == false) "原生" else "编号",
                            color = MaterialTheme.colorScheme.onSurfaceVariant) })
                    SettingsMenu(styles, onDismissRequest = { styles = false }) {
                        for (numbered in listOf(false, true)) {
                            DropdownMenuItem(text = { Text(if (numbered) "编号" else "原生") }, onClick = {
                                styles = false
                                if (current != null && current.numbered() != numbered) {
                                    mutate(Action.STYLE, bundleOf("owner" to current.owner(), "numbered" to numbered))
                                }
                            })
                        }
                    }
                }
                if (!loading && current == null) {
                    SettingRow("系统服务待就绪", trailing = { TextButton(onClick = { generation++ }) { Text("重试") } })
                }
            }
        }) { app ->
        SettingRow(app.label, onClick = { selected = app.packageName }, leading = {
            if (source?.containsKey(app.packageName) == true) AppListIcon(app)
            else AppListImage(null, clipIcon = false)
        }, trailing = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                val number = copies[app.packageName]?.size ?: 0
                if (number > 0) Text("$number 个分身", style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        })
    }

    val app = catalog.firstOrNull { it.packageName == selected }
    if (app != null) {
        val original = source?.get(app.packageName)
        val instances = current?.instances(app.packageName).orEmpty()
        fun open(target: Install, user: Int) {
            if (busy) return
            scope.launch {
                if (!openInstance(context, target, user)) {
                    Toast.makeText(context, "应用暂时无法打开", Toast.LENGTH_SHORT).show()
                    generation++
                }
            }
        }
        ModalBottomSheet(onDismissRequest = { if (!busy) selected = null }) {
            LazyColumn(
                contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    Text(app.label, style = MaterialTheme.typography.headlineSmall, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                }
                if (original != null) item {
                    SettingsGroup {
                        SettingRow("原应用", onClick = if (busy) null else ({ open(original, MultiAppPlatform.user(Process.myUid())) }),
                            leading = { AppListIcon(app) }, trailing = {
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
                            })
                    }
                }
                items(instances, key = { it.install().serial() }) { instance ->
                    val profile = current?.profile(instance.install().serial())
                    val title = if (instance.managed()) "分身 ${instance.number()}" else "分身（用户 ${profile?.user()}）"
                    val ready = profile?.ready() == true
                    SettingsGroup {
                        SettingRow(title, onClick = if (ready && !busy) ({ open(instance.install(), profile!!.user()) }) else null,
                            leading = { MultiAppIcon(instance, profile, current?.numbered() == true) },
                            trailing = {
                                if (!ready) Text("未就绪", color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelMedium)
                                if (instance.managed()) IconButton(enabled = !busy, onClick = { remove = instance }) {
                                    Icon(Icons.Filled.Delete, "移除$title", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            })
                    }
                }
                item {
                    val canAdd = original != null && current?.canAdd(app.packageName) == true
                    Button(
                        onClick = {
                            if (original != null && current != null) {
                                val args = MultiAppChannel.target(original)
                                args.putString("observed", current.observed(app.packageName))
                                mutate(Action.ADD, args)
                            }
                        },
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        enabled = canAdd && !busy,
                    ) {
                        Text(if (current != null && original != null && !canAdd && current.installAllowed())
                            "分身资料已达上限" else "添加分身")
                    }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                }
            }
        }
        remove?.let { instance ->
            AlertDialog(onDismissRequest = { remove = null },
                title = { Text("移除${app.label}的分身 ${instance.number()}？") },
                text = { Text("此分身及其应用数据将被删除。若资料内没有其他分身或单独安装的应用，也会移除该资料。") },
                dismissButton = { TextButton(onClick = { remove = null }) { Text("取消") } },
                confirmButton = {
                    TextButton(onClick = {
                        remove = null
                        mutate(Action.REMOVE, MultiAppChannel.target(instance.install()))
                    }) { Text("移除", color = MaterialTheme.colorScheme.error) }
                })
        }
    }
}

private suspend fun multiAppRequest(context: Context, action: Action, args: Bundle = Bundle.EMPTY) =
    suspendCancellableCoroutine<MultiAppChannel.Result> { pending ->
        MultiAppChannel.request(context, action, args) { if (pending.isActive) pending.resume(it) }
    }

private suspend fun openInstance(context: Context, install: Install, user: Int): Boolean {
    return try {
        val launcher = context.getSystemService(LauncherApps::class.java) ?: return false
        val handle = MultiAppPlatform.handle(user)
        val users = context.getSystemService(UserManager::class.java) ?: return false
        val target = withContext(Dispatchers.IO) {
            if (users.getSerialNumberForUser(handle) != install.serial()) return@withContext null
            launcher.getActivityList(install.pkg(), handle)
                .firstOrNull { it.user == handle && it.applicationInfo.uid == install.uid() }
                ?.takeIf { users.getSerialNumberForUser(handle) == install.serial() }
        } ?: return false
        launcher.startMainActivity(target.componentName, handle, null, null)
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: RuntimeException) {
        false
    }
}

@Composable
private fun MultiAppIcon(instance: Instance, profile: MultiAppControl.Profile?, numbered: Boolean) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val background = MaterialTheme.colorScheme.primary.toArgb()
    val foreground = MaterialTheme.colorScheme.onPrimary.toArgb()
    val image = key(context, configuration, instance, profile, numbered, background, foreground) {
        produceState<ImageBitmap?>(null) {
            if (profile == null) return@produceState
            value = withContext(Dispatchers.IO) {
                runCatching {
                    val user = MultiAppPlatform.handle(profile.user())
                    val users = context.getSystemService(UserManager::class.java) ?: return@runCatching null
                    if (users.getSerialNumberForUser(user) != profile.serial()) return@runCatching null
                    val launcher = context.getSystemService(LauncherApps::class.java) ?: return@runCatching null
                    val info = launcher.getApplicationInfo(instance.install().pkg(), 0, user)
                    if (info.uid != instance.install().uid()) return@runCatching null
                    val source = info.loadUnbadgedIcon(context.packageManager)
                    val bitmap = if (numbered && instance.managed()) {
                        rasterizeAppIcon(context, source).also { icon ->
                            val size = (icon.width * .444f).toInt()
                            MultiAppBadge(instance.number(), background, foreground).apply {
                                setBounds(icon.width - size, icon.height - size, icon.width, icon.height)
                                draw(android.graphics.Canvas(icon))
                            }
                        }
                    } else rasterizeBadgedAppIcon(context, source, user)
                    bitmap.asImageBitmap().takeIf { users.getSerialNumberForUser(user) == profile.serial() }
                }.getOrNull()
            }
        }.value
    }
    AppListImage(image, clipIcon = false)
}

private fun operationMessage(result: MultiAppChannel.Result): String? = when (result.status()) {
    Status.OK -> when (result.cleanup()) {
        ProfileCleanup.RESTRICTED -> "分身已移除，系统暂不允许移除资料"
        ProfileCleanup.UNAVAILABLE -> "分身已移除，资料清理不可用"
        ProfileCleanup.UNKNOWN -> "分身已移除，资料清理结果待确认"
        else -> null
    }
    Status.NO_SLOT -> "分身资料已达上限"
    Status.RESTRICTED -> "系统暂不允许此操作"
    Status.STALE -> "应用状态已变化，请重新选择"
    Status.FAILED -> "操作未完成"
    Status.UNKNOWN -> "操作结果待确认"
    Status.UNAVAILABLE -> "系统服务待就绪"
}
