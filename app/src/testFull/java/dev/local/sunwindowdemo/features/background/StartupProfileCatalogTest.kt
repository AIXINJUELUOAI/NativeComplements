package dev.local.sunwindowdemo.features.background

import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.UserHandle
import android.os.UserManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowApplicationPackageManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, shadows = [StartupProfileCatalogTest.Badging::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StartupProfileCatalogTest {
    private val context = RuntimeEnvironment.getApplication()
    private val launcher = checkNotNull(context.getSystemService(LauncherApps::class.java))
    private val users = shadowOf(checkNotNull(context.getSystemService(UserManager::class.java)))
    private val clone = StartupUserAccess.handle(10)
    private val pkg = "example.shared.icon"

    @Test fun samePackageUsesTheVerifiedProfilesArtworkAndBadgeWithoutADesktopActivity() = runBlocking {
        val profile = profile(users.addUserProfile(clone))
        val base = bitmap(Color.BLUE)
        val local = app(12_000, "主应用", bitmap(Color.RED))
        shadowOf(launcher).addApplicationInfo(StartupUserAccess.handle(0), pkg, local)
        shadowOf(launcher).addApplicationInfo(clone, pkg, app(1_012_000, "分身", base))
        assertTrue(launcher.getActivityList(pkg, clone).isEmpty())

        val catalog = StartupProfileCatalog.load(context, launcher, profile)
        assertEquals("分身", catalog.apps.single().label)
        val icon = checkNotNull(catalog.icon(pkg))
        assertEquals(Color.BLUE, icon.getPixel(48, 48))
        assertEquals(Color.GREEN, icon.getPixel(90, 90))
        assertEquals(Color.BLUE, base.getPixel(90, 90))

        users.setSerialNumberForUser(clone, profile.serial() + 1)
        assertNull(catalog.icon(pkg))
        assertTrue(StartupProfileCatalog.load(context, launcher, profile).apps.isEmpty())
    }

    @Test fun wrongUidOrMissingApplicationInfoLeavesTheAuthorisedRowWithoutAnIcon() = runBlocking {
        val profile = profile(users.addUserProfile(clone))
        val local = app(12_000, "主应用", bitmap(Color.RED))
        shadowOf(launcher).addApplicationInfo(clone, pkg, local)
        shadowOf(context.packageManager).setApplicationIcon(pkg, local.loadUnbadgedIcon(context.packageManager))
        val catalog = StartupProfileCatalog.load(context, launcher, profile)
        assertEquals(pkg, catalog.apps.single().label)
        assertNull(catalog.icon(pkg))
        assertNull(StartupProfileCatalog.load(context, null, profile).icon(pkg))
    }

    private fun profile(serial: Long) = BackgroundStore.ProfileView(
        10, serial, "测试资料", listOf(pkg), StartupControl.Arbitration.AVAILABLE, emptySet(), null,
    )

    private fun bitmap(color: Int) =
        Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    private fun app(uid: Int, label: String, base: Bitmap) = object : ApplicationInfo() {
        override fun loadUnbadgedIcon(pm: PackageManager) = BitmapDrawable(context.resources, base)
    }.apply {
        packageName = pkg
        this.uid = uid
        flags = ApplicationInfo.FLAG_INSTALLED
        nonLocalizedLabel = label
    }

    @Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
    class Badging : ShadowApplicationPackageManager() {
        @Implementation
        override fun getUserBadgedIcon(icon: Drawable, user: UserHandle): Drawable {
            if (user == StartupUserAccess.handle(10)) {
                val bitmap = (icon as BitmapDrawable).bitmap
                bitmap.setPixel(bitmap.width - 6, bitmap.height - 6, Color.GREEN)
            }
            return icon
        }
    }
}
