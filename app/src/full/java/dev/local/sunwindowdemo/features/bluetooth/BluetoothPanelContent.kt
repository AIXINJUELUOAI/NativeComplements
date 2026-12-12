@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.local.sunwindowdemo.features.bluetooth

import android.bluetooth.BluetoothDevice
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.local.sunwindowdemo.features.bluetooth.VivoEarbuds.Effect
import dev.local.sunwindowdemo.core.ui.SettingsMenu
import dev.local.sunwindowdemo.OverlayComposition
import dev.local.sunwindowdemo.R
import dev.local.sunwindowdemo.core.ui.ComplementsTheme
import java.text.NumberFormat
import java.util.function.BiConsumer
import java.util.function.Consumer

internal class BluetoothPanelContent(
    context: Context,
    private val popup: Boolean,
    private val overEar: Boolean,
    private val maxHeightDp: Float,
    private val changeMode: BiConsumer<BluetoothDevice, EarbudControl.NoiseSetting>,
    private val selectionChanged: Consumer<BluetoothDevice?>,
    private val done: Runnable,
    failed: Consumer<Throwable>,
) : AutoCloseable {
    private val composition = OverlayComposition(context, failed::accept)
    private var devices by mutableStateOf<List<BluetoothPanel.Row>>(emptyList())

    fun view() = composition.view {
        ComplementsTheme(transparentWindow = true) {
            if (popup) Surface(
                modifier = Modifier.fillMaxWidth().heightIn(max = maxHeightDp.dp),
                shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                devices.firstOrNull()?.let { Arrival(it, overEar, changeMode::accept, done::run) }
            } else Center(devices, changeMode::accept, selectionChanged::accept)
        }
    }

    fun setRows(value: List<BluetoothPanel.Row>) {
        devices = value
    }

    override fun close() = composition.close()
}

@Composable
internal fun Arrival(
    row: BluetoothPanel.Row,
    overEar: Boolean,
    changeMode: (BluetoothDevice, EarbudControl.NoiseSetting) -> Unit,
    done: () -> Unit,
) {
    val device = row.device()
    Column(
        Modifier.fillMaxWidth().padding(start = 24.dp, top = 22.dp, end = 24.dp, bottom = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(
            Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(device.name(), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
            if (device.splitBattery()) {
                Parts(device)
                if (device.model() == EarbudModel.SYSTEM_TWS) {
                    val overall = device.battery()
                    val showOverall = overall >= 0 && device.left() == null && device.box() == null && device.right() == null
                    Text(if (showOverall) "电量 ${percent(overall)}" else "", minLines = 1,
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                Icon(painterResource(if (overEar) R.drawable.ic_bluetooth_headphones else R.drawable.ic_bluetooth_earbuds),
                    null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                BatteryValue(device.battery().takeIf { it >= 0 }, compact = false)
            }
            if (device.model().noise != EarbudModel.Noise.NONE) {
                HorizontalDivider(Modifier.width(64.dp), thickness = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant)
                NoiseControl(row, changeMode)
            }
        }
        Button(onClick = done, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Text("完成", style = MaterialTheme.typography.titleMedium)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Center(
    rows: List<BluetoothPanel.Row>,
    changeMode: (BluetoothDevice, EarbudControl.NoiseSetting) -> Unit,
    selectionChanged: (BluetoothDevice?) -> Unit = {},
) = CompositionLocalProvider(LocalRippleConfiguration provides null) {
    var initialized by remember { mutableStateOf(rows.isNotEmpty()) }
    var expanded by remember { mutableStateOf(initialDevice(rows)) }
    LaunchedEffect(expanded) { selectionChanged(expanded) }
    LaunchedEffect(rows) {
        if (!initialized && rows.isNotEmpty()) {
            expanded = initialDevice(rows)
            initialized = true
        } else if (rows.none { it.key() == expanded }) {
            expanded = null
        }
    }
    // The dialog's native ScrollView measures this content at its full height.
    Column(Modifier.fillMaxWidth()) {
        Text("蓝牙设备中心", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 4.dp, top = 4.dp, end = 4.dp, bottom = 10.dp).semantics { heading() })
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (rows.isEmpty()) Text("没有已连接的设备", style = MaterialTheme.typography.bodyMedium)
            for (row in rows) key(row.key()) {
                val isExpanded = row.key() == expanded
                Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    DeviceCard(row, isExpanded, { expanded = if (isExpanded) null else row.key() }, changeMode)
                }
            }
        }
    }
}

private fun initialDevice(rows: List<BluetoothPanel.Row>): BluetoothDevice? =
    (rows.firstOrNull { it.device().activeAudio() } ?: rows.singleOrNull())?.key()

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DeviceCard(
    row: BluetoothPanel.Row,
    expanded: Boolean,
    onToggle: () -> Unit,
    changeMode: (BluetoothDevice, EarbudControl.NoiseSetting) -> Unit,
) {
    val device = row.device()
    val splitBattery = device.splitBattery()
    val hasDetails = splitBattery || device.battery() >= 0 || device.model().noise != EarbudModel.Noise.NONE
    val isExpanded = expanded && hasDetails
    val motion = MaterialTheme.motionScheme
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().then(if (hasDetails) Modifier.clickable(role = Role.Button, onClick = onToggle) else Modifier)
                .heightIn(min = 52.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                val tint = MaterialTheme.colorScheme.primary
                val systemIcon = device.icon()
                if (systemIcon != null) {
                    Image(remember(systemIcon) { systemIcon.asImageBitmap() }, null, Modifier.size(24.dp),
                        colorFilter = ColorFilter.tint(tint))
                } else {
                    val icon = if (device.headset() || device.splitBattery()) R.drawable.ic_bluetooth_headphones
                        else R.drawable.ic_suggestion_bluetooth
                    Icon(painterResource(icon), null, Modifier.size(24.dp), tint = tint)
                }
            }
            Text(device.name(), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!isExpanded && device.earBattery() >= 0) {
                Text(percent(device.earBattery()), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (hasDetails) {
                Icon(if (isExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        AnimatedVisibility(
            visible = isExpanded,
            enter = expandVertically(expandFrom = Alignment.Top, animationSpec = motion.defaultSpatialSpec()) +
                fadeIn(motion.fastEffectsSpec()),
            exit = shrinkVertically(shrinkTowards = Alignment.Top, animationSpec = motion.fastSpatialSpec()) +
                fadeOut(motion.fastEffectsSpec()),
        ) {
            Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (splitBattery) {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val inline = maxWidth >= 274.dp && LocalDensity.current.fontScale <= 1.05f
                        Parts(device, compact = true, inline = inline)
                    }
                }
                if (!device.hasBatteryParts() && device.battery() >= 0) {
                    Text("电量  " + percent(device.battery()),
                        modifier = Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyLarge)
                }
                NoiseControl(row, changeMode, interactive = expanded)
                if (row.noise()?.mode() == EarbudControl.Mode.ANC && device.model().strengths().isNotEmpty()) {
                    EffectMenu("降噪强度", device.model().strengths(), row.noise()?.strength(),
                        expanded && row.canChangeNoise(), { it.title }) {
                        changeMode(row.key(), EarbudControl.NoiseSetting(EarbudControl.Mode.ANC, it))
                    }
                }
            }
        }
    }
}

@Composable
private fun NoiseControl(
    row: BluetoothPanel.Row,
    changeMode: (BluetoothDevice, EarbudControl.NoiseSetting) -> Unit,
    interactive: Boolean = true,
) {
    val model = row.device().model()
    if (model.noise == EarbudModel.Noise.NONE) return
    val colors = MaterialTheme.colorScheme
    val enabled = interactive && row.canChangeNoise()
    val options = if (model == EarbudModel.VIVO_TWS_5) {
        listOf(EarbudControl.Mode.TRANSPARENCY, EarbudControl.Mode.OFF, EarbudControl.Mode.ANC)
    } else {
        listOf(EarbudControl.Mode.ANC, EarbudControl.Mode.ADAPTIVE,
            EarbudControl.Mode.OFF, EarbudControl.Mode.TRANSPARENCY).filter(model::supports)
    }
    Row(
        Modifier.fillMaxWidth()
            .background(colors.surfaceContainerHighest, CircleShape)
            .padding(3.dp)
            .selectableGroup()
            .semantics {
                if (row.error().isNotEmpty()) stateDescription = row.error()
            },
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEach { mode ->
            val selected = row.noise()?.mode() == mode
            val fill = if (selected) Modifier.background(
                if (enabled) colors.primary.copy(alpha = 0.20f) else colors.onSurface.copy(alpha = 0.06f),
            ) else Modifier
            Box(
                Modifier.weight(1f).heightIn(min = 48.dp).clip(CircleShape).then(fill)
                    .selectable(selected, enabled = enabled, role = Role.RadioButton,
                        onClick = { changeMode(row.key(), EarbudControl.NoiseSetting(mode)) })
                    .padding(horizontal = 2.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(mode.title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (enabled) colors.onSurface else colors.onSurface.copy(alpha = 0.38f))
            }
        }
    }
    if (model == EarbudModel.VIVO_TWS_5) {
        if (row.error().isNotEmpty()) {
            Text(row.error(), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        row.noise()?.effect()?.let { current ->
            Tws5Effects(current, enabled) { changeMode(row.key(), it.setting()) }
        }
    }
}

@Composable
private fun Tws5Effects(current: Effect, enabled: Boolean, select: (Effect) -> Unit) {
    if (current.mode == EarbudControl.Mode.TRANSPARENCY) {
        EffectMenu("通透效果", listOf(Effect.STANDARD, Effect.VOICE), current, enabled, { it.title }, select)
        return
    }
    val scenes = listOf(Effect.DEEP, Effect.PLANE, Effect.METRO, Effect.BUS)
    val level = if (current in scenes) Effect.DEEP else current
    EffectMenu("降噪效果", listOf(Effect.AUTO, Effect.LIGHT, Effect.NORMAL, Effect.DEEP), level, enabled,
        { if (it == Effect.DEEP) "深度降噪" else it.title }) {
        if (it != level) select(it)
    }
    if (level == Effect.DEEP) {
        EffectMenu("深度场景", scenes, current, enabled, { it.title }, select)
    }
}

@Composable
private fun <T : Any> EffectMenu(
    label: String,
    options: List<T>,
    selected: T?,
    enabled: Boolean,
    title: (T) -> String,
    select: (T) -> Unit,
) {
    var expanded by remember(label) { mutableStateOf(false) }
    LaunchedEffect(enabled) { if (!enabled) expanded = false }
    Box(Modifier.fillMaxWidth()) {
        TextButton(onClick = { expanded = true }, enabled = enabled, modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp)) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(selected?.let(title) ?: "—", style = MaterialTheme.typography.titleMedium)
            Icon(Icons.Default.KeyboardArrowDown, null, Modifier.padding(start = 2.dp).size(20.dp))
        }
        SettingsMenu(expanded = expanded && enabled, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(selected = option == selected, shapes = MenuDefaults.itemShapes(),
                    colors = MenuDefaults.selectableItemColors(), text = { Text(title(option)) }, trailingIcon = {
                    if (option == selected) Icon(Icons.Default.Check, null)
                }, onClick = {
                    expanded = false
                    select(option)
                })
            }
        }
    }
}

@Composable
private fun Parts(device: BluetoothPanel.Device, compact: Boolean = false, inline: Boolean = false) {
    val levels = listOf(device.left(), device.box(), device.right())
    val labels = listOf("左耳", "充电仓", "右耳")
    val icons = listOf(R.drawable.ic_bluetooth_earbud_left, R.drawable.ic_bluetooth_earbud_case,
        R.drawable.ic_bluetooth_earbud_right)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        levels.forEachIndexed { index, charge ->
            val caseUnavailable = index == 1 && charge == null
            if (compact && charge == null && !caseUnavailable) {
                Spacer(Modifier.weight(1f))
                return@forEachIndexed
            }
            val cell = Modifier.weight(1f).alpha(if (compact && caseUnavailable) 0.38f else 1f)
                .semantics(mergeDescendants = true) {
                    if (charge?.charging() == true) stateDescription = "充电中"
                }
            if (inline) {
                Row(cell, horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically) {
                    BatteryRing(icons[index], charge, gauge = 44.dp)
                    BatteryReading(charge?.level(), labels[index], compact, Alignment.Start)
                }
            } else {
                Column(cell, horizontalAlignment = Alignment.CenterHorizontally) {
                    BatteryRing(icons[index], charge, gauge = if (compact) 46.dp else 82.dp)
                    Spacer(Modifier.height(if (compact) 3.dp else 6.dp))
                    BatteryReading(charge?.level(), labels[index], compact, Alignment.CenterHorizontally)
                }
            }
        }
    }
}

@Composable
private fun BatteryReading(level: Int?, label: String, compact: Boolean, alignment: Alignment.Horizontal) {
    Column(horizontalAlignment = alignment) {
        Text(label, style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium)
        BatteryValue(level, compact)
    }
}

@Composable
private fun BatteryRing(icon: Int, charge: BluetoothPanel.Charge?, gauge: Dp) {
    val colors = MaterialTheme.colorScheme
    val level = charge?.level()
    Box(Modifier.size(gauge)
        .background(colors.primary.copy(alpha = 0.08f), CircleShape), contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val stroke = if (gauge >= 80.dp) 4.5.dp.toPx() else 3.5.dp.toPx()
            val radius = (size.minDimension - stroke) / 2
            drawCircle(colors.outlineVariant, radius = radius, style = Stroke(stroke))
            if (level != null && level > 0) drawArc(colors.primary, -90f, level * 3.6f, false,
                topLeft = Offset(center.x - radius, center.y - radius), size = Size(radius * 2, radius * 2),
                style = Stroke(stroke, cap = StrokeCap.Round))
        }
        Icon(painterResource(icon), null, Modifier.size(gauge * .48f), tint = colors.onSurfaceVariant)
        if (charge?.charging() == true) {
            val badge = if (gauge >= 80.dp) 17.dp else 13.dp
            Canvas(Modifier.align(Alignment.TopEnd).size(badge).background(colors.primary, CircleShape)) {
                drawPath(Path().apply {
                    moveTo(size.width * .56f, size.height * .18f)
                    lineTo(size.width * .27f, size.height * .55f)
                    lineTo(size.width * .48f, size.height * .55f)
                    lineTo(size.width * .42f, size.height * .82f)
                    lineTo(size.width * .72f, size.height * .44f)
                    lineTo(size.width * .52f, size.height * .44f)
                    close()
                }, colors.onPrimary)
            }
        }
    }
}

@Composable
private fun BatteryValue(level: Int?, compact: Boolean) {
    Text(level?.let(::percent) ?: "—", color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium)
}

private fun percent(level: Int): String = NumberFormat.getPercentInstance().format(level / 100.0)
