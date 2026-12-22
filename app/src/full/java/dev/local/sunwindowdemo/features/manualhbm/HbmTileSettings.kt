package dev.local.sunwindowdemo.features.manualhbm

import android.content.ComponentName
import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.local.sunwindowdemo.core.RootCommand
import dev.local.sunwindowdemo.core.ui.ToggleRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun HbmTileSettings() {
    if (Build.VERSION.SDK_INT != 37) return
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var supported by remember(context) { mutableStateOf(false) }
    var added by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    DisposableEffect(context, lifecycle) {
        var generation = 0
        val handler = Handler(Looper.getMainLooper())
        fun refresh() {
            if (busy) return
            val requested = ++generation
            runCatching {
                HbmControl.request(context, handler, false) { reply ->
                    if (requested == generation && !busy) {
                        supported = reply.state() in HbmControl.OFF..HbmControl.PROTECTED && reply.listed() != null
                        reply.listed()?.let { added = it }
                    }
                }
            }.onFailure { supported = false }
        }
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) = refresh()
        }
        val resume = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh()
            if (event == Lifecycle.Event.ON_PAUSE) generation++
        }
        context.contentResolver.registerContentObserver(Settings.Secure.getUriFor("sysui_qs_tiles"), false, observer)
        lifecycle.addObserver(resume)
        onDispose {
            generation++
            lifecycle.removeObserver(resume)
            context.contentResolver.unregisterContentObserver(observer)
        }
    }
    if (!supported) return
    ToggleRow("手动峰值亮度", value = added, enabled = !busy) { enabled ->
        busy = true
        scope.launch {
            val succeeded = runCatching {
                withContext(Dispatchers.IO) { HbmTiles.set(context, enabled) }
            }.getOrDefault(false)
            if (succeeded) added = enabled
            busy = false
            Toast.makeText(context, if (succeeded) {
                if (enabled) "已加入磁贴" else "已移除磁贴"
            } else "磁贴操作未完成", Toast.LENGTH_SHORT).show()
        }
    }
}

internal object HbmTiles {
    private fun component(context: Context) = ComponentName(context, HbmTileService::class.java)
    internal fun listed(tiles: String, target: ComponentName): Boolean = HbmControl.listed(tiles, target)
    fun read(context: Context): Boolean = listed(RootCommand.run(context,
        "settings --user ${Process.myUid() / 100000} get secure sysui_qs_tiles"), component(context))

    suspend fun set(context: Context, enabled: Boolean): Boolean {
        val user = Process.myUid() / 100000
        val foreground = RootCommand.run(context, "am get-current-user").trim().toInt()
        check(foreground == user) { "当前用户不匹配" }
        if (!enabled) HbmControl.stop(context)
        val operation = if (enabled) "add-tile" else "remove-tile"
        RootCommand.run(context, "cmd statusbar $operation '${component(context).flattenToString()}'")
        repeat(20) {
            if (read(context) == enabled) return true
            delay(100)
        }
        return false
    }
}
