package dev.local.sunwindowdemo

import android.graphics.drawable.Drawable

data class LaunchableApp(val packageName: String, val label: String, val icon: Drawable? = null)
