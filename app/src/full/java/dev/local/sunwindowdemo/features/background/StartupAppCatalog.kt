package dev.local.sunwindowdemo.features.background

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import dev.local.sunwindowdemo.LaunchableApp
import dev.local.sunwindowdemo.core.ui.appListIconBitmap
import dev.local.sunwindowdemo.core.ui.rasterizeAppIcon
import java.text.Collator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One verified profile and package snapshot. Its bitmaps are only loaded for visible rows. */
internal class StartupProfileCatalog private constructor(
    private val context: Context,
    private val profile: StartupControl.User,
    private val installed: Map<String, ApplicationInfo>,
    val apps: List<LaunchableApp>,
) {
    private val icons = LruCache<String, Bitmap>(128)

    fun icon(pkg: String): Bitmap? {
        val info = installed[pkg] ?: return null
        if (!BackgroundStore.profileAccessible(context, profile.id(), profile.serial())) return null
        return icons.get(pkg) ?: runCatching {
            val pm = context.packageManager
            // The framework can badge a mutable BitmapDrawable in place. Give it our own copy.
            val bitmap = rasterizeAppIcon(context, info.loadUnbadgedIcon(pm))
            val badged = pm.getUserBadgedIcon(BitmapDrawable(context.resources, bitmap), StartupUserAccess.handle(profile.id()))
            if (badged is BitmapDrawable && badged.bitmap === bitmap) bitmap else rasterizeAppIcon(context, badged)
        }.getOrNull()?.takeIf {
            BackgroundStore.profileAccessible(context, profile.id(), profile.serial())
        }?.also { icons.put(pkg, it) }
    }

    companion object {
        suspend fun load(context: Context, launcher: LauncherApps?, profile: BackgroundStore.ProfileView): StartupProfileCatalog {
            val identity = StartupControl.User(profile.user(), profile.serial())
            fun accessible() = BackgroundStore.profileAccessible(context, identity.id(), identity.serial())
            fun unavailable() = StartupProfileCatalog(context, identity, emptyMap(), emptyList())
            if (!accessible()) return unavailable()

            val target = StartupUserAccess.handle(identity.id())
            val installed = HashMap<String, ApplicationInfo>()
            val pm = context.packageManager
            val apps = profile.packages().map { pkg ->
                currentCoroutineContext().ensureActive()
                val info = runCatching { launcher?.getApplicationInfo(pkg, StartupUserAccess.PACKAGE_FLAGS, target) }
                    .getOrNull()?.takeIf {
                        it.packageName == pkg && it.uid >= 0 && UserHandle.getUserHandleForUid(it.uid) == target &&
                            (it.flags and ApplicationInfo.FLAG_INSTALLED) != 0
                    }
                if (info != null) installed[pkg] = info
                val label = runCatching { info?.loadLabel(pm)?.toString() }.getOrNull()
                LaunchableApp(pkg, label?.takeIf { it.isNotBlank() } ?: pkg)
            }.sortedWith(compareBy(Collator.getInstance()) { it.label })
            return if (accessible()) StartupProfileCatalog(context, identity, installed, apps) else unavailable()
        }
    }
}

@Composable
internal fun rememberStartupProfileCatalog(profile: BackgroundStore.ProfileView?): StartupProfileCatalog? {
    if (profile == null) return null
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val launcher = remember(context) { context.getSystemService(LauncherApps::class.java) }
    val user = remember(profile.user()) { StartupUserAccess.handle(profile.user()) }
    var changes by remember(launcher, user, profile.serial()) { mutableIntStateOf(0) }
    DisposableEffect(launcher, user, profile.serial()) {
        val callback = object : LauncherApps.Callback() {
            private fun changed(target: UserHandle) {
                if (target == user) changes++
            }
            override fun onPackageAdded(packageName: String, user: UserHandle) = changed(user)
            override fun onPackageRemoved(packageName: String, user: UserHandle) = changed(user)
            override fun onPackageChanged(packageName: String, user: UserHandle) = changed(user)
            override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = changed(user)
            override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = changed(user)
        }
        val listening = launcher != null && runCatching {
            launcher.registerCallback(callback, Handler(Looper.getMainLooper()))
        }.isSuccess
        onDispose {
            if (listening) runCatching { launcher?.unregisterCallback(callback) }
        }
    }
    return key(context, configuration, user, profile.serial(), profile.packages(), changes) {
        produceState<StartupProfileCatalog?>(null) {
            value = withContext(Dispatchers.IO) { StartupProfileCatalog.load(context, launcher, profile) }
        }.value
    }
}

@Composable
internal fun rememberStartupAppIcon(app: LaunchableApp, profile: StartupProfileCatalog?): ImageBitmap? {
    val context = LocalContext.current
    return key(context, app, profile) {
        produceState<ImageBitmap?>(null) {
            value = withContext(Dispatchers.IO) {
                val bitmap = if (profile == null) appListIconBitmap(context, app) else profile.icon(app.packageName)
                bitmap?.asImageBitmap()
            }
        }.value
    }
}
