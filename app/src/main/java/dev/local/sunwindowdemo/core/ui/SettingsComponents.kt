package dev.local.sunwindowdemo.core.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import dev.local.sunwindowdemo.R

@Composable
fun GroupTitle(title: String) {
    Text(title, Modifier.padding(start = 16.dp, top = 24.dp, bottom = 10.dp),
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

@Composable
fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)), verticalArrangement = Arrangement.spacedBy(2.dp), content = content)
}

@Composable
fun SettingRow(title: String, subtitle: String? = null, onClick: (() -> Unit)? = null,
               leading: (@Composable () -> Unit)? = null, trailing: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp))
        .background(MaterialTheme.colorScheme.surfaceBright)
        .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
        .padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        leading?.invoke()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing?.invoke()
    }
}

@Composable
fun ToggleRow(title: String, subtitle: String? = null, value: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp))
        .background(MaterialTheme.colorScheme.surfaceBright)
        .toggleable(value, enabled = enabled, role = Role.Switch, onValueChange = onChange)
        .padding(horizontal = 16.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        val alpha = if (enabled) 1f else 0.38f
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha))
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha))
        }
        Switch(checked = value, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
fun IconToggleRow(title: String, subtitle: String? = null, value: Boolean, onChange: (Boolean) -> Unit,
                  enabled: Boolean = true, leading: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp))
        .background(MaterialTheme.colorScheme.surfaceBright)
        .toggleable(value, enabled = enabled, role = Role.Switch, onValueChange = onChange)
        .padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        leading()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = value, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
fun IconSliderRow(title: String, subtitle: String? = null, value: Int, range: IntRange, unit: String,
                  onCommit: (Int) -> Unit, leading: @Composable () -> Unit) {
    var pending by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.surfaceBright)
        .padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        leading()
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text("${pending.roundToInt()}$unit", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            Slider(value = pending, onValueChange = { pending = it.roundToInt().toFloat() }, onValueChangeFinished = { onCommit(pending.roundToInt()) },
                valueRange = range.first.toFloat()..range.last.toFloat(),
                colors = SliderDefaults.colors(activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent,
                    disabledActiveTickColor = Color.Transparent, disabledInactiveTickColor = Color.Transparent),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = title })
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A switch with a separate details target: the left side opens a sheet, the switch only toggles. */
@Composable
fun SplitSwitchRow(title: String, subtitle: String? = null, value: Boolean, onToggle: (Boolean) -> Unit,
                   onDetails: () -> Unit, leading: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp))
        .background(MaterialTheme.colorScheme.surfaceBright), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clickable(role = Role.Button, onClick = onDetails)
            .padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            leading?.invoke()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Box(Modifier.width(1.dp).height(24.dp).background(MaterialTheme.colorScheme.outlineVariant))
        Row(Modifier.toggleable(value, role = Role.Switch, onValueChange = onToggle)
            .padding(horizontal = 14.dp, vertical = 14.dp)
            .semantics { contentDescription = title }, verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = value, onCheckedChange = null)
        }
    }
}

@Composable
fun SliderRow(title: String, subtitle: String? = null, value: Int, range: IntRange, unit: String,
              steps: Int = 0, valueLabel: (Int) -> String = { "$it$unit" },
              allowedRange: IntRange = range, onLimit: (() -> Unit)? = null, onCommit: (Int) -> Unit) {
    var pending by remember(value, allowedRange) { mutableFloatStateOf(value.coerceIn(allowedRange).toFloat()) }
    var limited by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.surfaceBright)
        .padding(horizontal = 16.dp, vertical = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text(valueLabel(pending.roundToInt()), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Slider(value = pending, onValueChange = {
            val requested = it.roundToInt()
            val bounded = requested.coerceIn(allowedRange)
            limited = limited || bounded != requested
            pending = bounded.toFloat()
        }, onValueChangeFinished = {
            val notify = limited
            limited = false
            onCommit(pending.roundToInt().coerceIn(allowedRange))
            if (notify) onLimit?.invoke()
        },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            colors = SliderDefaults.colors(activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent,
                disabledActiveTickColor = Color.Transparent, disabledInactiveTickColor = Color.Transparent), steps = steps,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = title })
        if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun Hint(text: String) {
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 12.dp), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun Glyph(kind: String, container: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
          foreground: Color = MaterialTheme.colorScheme.primary) {
    val vector = when (kind) {
        "desktopDisplay" -> R.drawable.ic_desktop_display
        "systemControls" -> R.drawable.ic_system_controls
        "navbar" -> R.drawable.ic_navbar
        "barrage" -> R.drawable.ic_barrage_notes
        "game" -> R.drawable.gm_gamepad
        "phone" -> R.drawable.ic_call_blocking
        "shake" -> R.drawable.ic_motion
        "edge" -> R.drawable.ic_edge_touch
        else -> null
    }
    Box(Modifier.size(44.dp).background(container, CircleShape), contentAlignment = Alignment.Center) {
        if (vector != null) Icon(painterResource(vector), null, Modifier.size(24.dp), tint = foreground)
        else Canvas(Modifier.size(24.dp)) {
            val line = Stroke(width = 2.dp.toPx())
            fun point(x: Float, y: Float) = Offset(size.width * x, size.height * y)
            when (kind) {
                "window" -> {
                    drawRoundRect(foreground, point(.08f,.12f), Size(size.width*.76f,size.height*.66f), CornerRadius(3.dp.toPx()), style=line)
                    drawRoundRect(container, point(.4f,.44f), Size(size.width*.55f,size.height*.46f), CornerRadius(3.dp.toPx()))
                    drawRoundRect(foreground, point(.4f,.44f), Size(size.width*.55f,size.height*.46f), CornerRadius(3.dp.toPx()), style=line)
                }
                "apps" -> for (x in 0..2) for (y in 0..2) drawCircle(foreground, 2.3.dp.toPx(), point(.2f+x*.3f,.2f+y*.3f))
                "gesture" -> {
                    drawLine(foreground,point(.16f,.84f),point(.8f,.2f),2.5.dp.toPx())
                    drawLine(foreground,point(.4f,.2f),point(.8f,.2f),2.5.dp.toPx())
                    drawLine(foreground,point(.8f,.6f),point(.8f,.2f),2.5.dp.toPx())
                    drawCircle(foreground,2.5.dp.toPx(),point(.16f,.84f))
                }
                "tune" -> for (y in 0..2) {
                    val py=.2f+y*.3f
                    drawLine(foreground,point(.1f,py),point(.9f,py),2.dp.toPx())
                    drawCircle(container,3.dp.toPx(),point(if(y==1).65f else .35f,py))
                    drawCircle(foreground,3.dp.toPx(),point(if(y==1).65f else .35f,py),style=line)
                }
                "spark" -> {
                    val star = androidx.compose.ui.graphics.Path().apply {
                        moveTo(size.width*.5f, size.height*.06f)
                        quadraticBezierTo(size.width*.56f, size.height*.44f, size.width*.94f, size.height*.5f)
                        quadraticBezierTo(size.width*.56f, size.height*.56f, size.width*.5f, size.height*.94f)
                        quadraticBezierTo(size.width*.44f, size.height*.56f, size.width*.06f, size.height*.5f)
                        quadraticBezierTo(size.width*.44f, size.height*.44f, size.width*.5f, size.height*.06f)
                        close()
                    }
                    drawPath(star, foreground, style=line)
                }
                "sms" -> {
                    drawRoundRect(foreground, point(.06f,.16f), Size(size.width*.88f,size.height*.6f), CornerRadius(4.dp.toPx()), style=line)
                    drawLine(foreground,point(.28f,.76f),point(.28f,.92f),2.dp.toPx())
                    drawLine(foreground,point(.28f,.92f),point(.46f,.76f),2.dp.toPx())
                    drawLine(foreground,point(.24f,.36f),point(.76f,.36f),1.6.dp.toPx())
                    drawLine(foreground,point(.24f,.56f),point(.6f,.56f),1.6.dp.toPx())
                }
                "check" -> {
                    drawCircle(foreground,size.width*.39f,style=line)
                    drawLine(foreground,point(.27f,.5f),point(.44f,.67f),2.dp.toPx())
                    drawLine(foreground,point(.44f,.67f),point(.75f,.34f),2.dp.toPx())
                }
                else -> {
                    drawCircle(foreground,size.width*.39f,style=line)
                    drawLine(foreground,point(.5f,.43f),point(.5f,.73f),2.5.dp.toPx())
                    drawCircle(foreground,1.4.dp.toPx(),point(.5f,.28f))
                }
            }
        }
    }
}
