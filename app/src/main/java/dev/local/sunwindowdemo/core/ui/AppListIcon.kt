package dev.local.sunwindowdemo.core.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.UserHandle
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
        rasterizeAppIcon(context, source).also { iconCache.put(cacheKey, it) }
    }.getOrNull()
}

internal fun rasterizeAppIcon(context: Context, source: Drawable): Bitmap {
    val drawable = source.constantState?.newDrawable(context.resources)?.mutate() ?: source
    val bitmap = Bitmap.createBitmap(context.resources.displayMetrics, 96, 96, Bitmap.Config.ARGB_8888)
    synchronized(drawable) {
        val bounds = Rect(drawable.bounds)
        try {
            drawable.setBounds(0, 0, bitmap.width, bitmap.height)
            drawable.draw(Canvas(bitmap))
        } finally {
            drawable.bounds = bounds
        }
    }
    return bitmap
}

internal fun rasterizeBadgedAppIcon(context: Context, source: Drawable, user: UserHandle): Bitmap {
    // Android can badge a mutable BitmapDrawable in place; only give it an owned copy.
    val bitmap = rasterizeAppIcon(context, source)
    val badged = context.packageManager.getUserBadgedIcon(BitmapDrawable(context.resources, bitmap), user)
    return if (badged is BitmapDrawable && badged.bitmap === bitmap) bitmap else rasterizeAppIcon(context, badged)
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
    AppListImage(bitmap, clipIcon = true)
}

@Composable
internal fun AppListImage(bitmap: ImageBitmap?, clipIcon: Boolean) {
    Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            val shape = if (clipIcon) Modifier.clip(CircleShape) else Modifier
            Image(bitmap, null, Modifier.matchParentSize().then(shape))
        } else {
            Box(
                Modifier.matchParentSize().clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) { Glyph("apps") }
        }
    }
}
