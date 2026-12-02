package dev.local.sunwindowdemo.core.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import dev.local.sunwindowdemo.LaunchableApp
import dev.local.sunwindowdemo.features.iconlayers.ImportedIcon
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppListIconTest {
    @Test fun originalCacheDoesNotHideImportedIconsOrRestoredOriginal() {
        val context = RuntimeEnvironment.getApplication()
        val app = LaunchableApp("example.listicon", "Example")
        shadowOf(context.packageManager).setApplicationIcon(app.packageName, ColorDrawable(Color.RED))
        fun image(color: Int) = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        fun imported(color: Int) = app.copy(icon = ImportedIcon(context.resources, image(Color.BLACK), image(color)))
        fun center(entry: LaunchableApp) = appListIconBitmap(context, entry)!!.getPixel(48, 48)

        assertEquals(Color.RED, center(app))
        assertEquals(Color.BLUE, center(imported(Color.BLUE)))
        assertEquals(Color.GREEN, center(imported(Color.GREEN)))
        assertEquals(Color.RED, center(app))
    }
}
