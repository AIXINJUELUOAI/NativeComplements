package dev.local.sunwindowdemo.core.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.unit.dp
import dev.local.sunwindowdemo.LaunchableApp

// The catalog republishes a new drawable when imported assets change. A package-only cache
// would keep showing the original raster that was drawn before the icon pack finished loading.
private val iconCache = LruCache<Pair<String, Drawable?>, Bitmap>(128)
private fun LaunchableApp.iconKey() = packageName to icon

internal fun appListIconBitmap(context: Context, app: LaunchableApp): Bitmap? {
    val cacheKey = app.iconKey()
    return iconCache.get(cacheKey) ?: runCatching {
        val source = app.icon ?: context.packageManager.getApplicationIcon(app.packageName)
        val drawable = source.constantState?.newDrawable(context.resources)?.mutate() ?: source
        Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).also { bitmap ->
            synchronized(drawable) {
                val bounds = Rect(drawable.bounds)
                try {
                    drawable.setBounds(0, 0, bitmap.width, bitmap.height)
                    drawable.draw(Canvas(bitmap))
                } finally {
                    drawable.bounds = bounds
                }
            }
        }.also { iconCache.put(cacheKey, it) }
    }.getOrNull()
}

@Composable
fun AppListIcon(app: LaunchableApp?) {
    val context = LocalContext.current
    val cacheKey = app?.iconKey()
    val bitmap = key(cacheKey) {
        produceState<ImageBitmap?>(cacheKey?.let(iconCache::get)?.asImageBitmap()) {
            value = app?.let { withContext(Dispatchers.IO) { appListIconBitmap(context, it)?.asImageBitmap() } }
        }.value
    }
    Box(Modifier.size(42.dp).clip(CircleShape), contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            Image(bitmap, null, Modifier.matchParentSize())
        } else {
            Box(Modifier.matchParentSize().background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center) { Glyph("apps") }
        }
    }
}
