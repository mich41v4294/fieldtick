package app.fieldtick.map.ui.terrain3d

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.fieldtick.map.R
import app.fieldtick.map.terrain3d.DeviceFacts
import app.fieldtick.map.terrain3d.Terrain3d
import app.fieldtick.map.terrain3d.Terrain3dAvailability
import app.fieldtick.map.terrain3d.Terrain3dBlock
import app.fieldtick.map.ui.MapControlMetrics
import java.util.Locale

/**
 * Creates the controller and keeps it in step with the user's switch / strength and the device state (low-RAM flag, battery
 * saver, which can change while the map is open). Put `controller.mapPlugin` into the map's plugin list.
 */
@Composable
fun rememberTerrain3d(requested: Boolean, exaggeration: Float, engineReady: Boolean = true): Terrain3dController {
    val context = LocalContext.current
    val controller = remember { Terrain3dController() }
    DisposableEffect(context, engineReady) {
        val app = context.applicationContext
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val pm = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
        fun read() {
            controller.facts = DeviceFacts(
                lowRamDevice = am?.isLowRamDevice == true,
                powerSave = pm?.isPowerSaveMode == true,
                memoryClassMb = am?.memoryClass ?: 0,
                engineReady = engineReady,
            )
        }
        read()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) = read()
        }
        app.registerReceiver(receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        onDispose { app.unregisterReceiver(receiver) }
    }
    // The facts and the too-slow flag are snapshot state: reading them here re-applies the view when they change.
    LaunchedEffect(requested, exaggeration, controller.facts, controller.tooSlow) { controller.update(requested, exaggeration) }
    return controller
}

private val TerrainIcon: ImageVector by lazy {
    ImageVector.Builder("terrain", 24.dp, 24.dp, 24f, 24f).apply {
        addPath(addPathNodes("M14,6l-3.75,5 2.85,3.8 -1.6,1.2C9.81,13.75 7,10 7,10l-6,8h22L14,6z"), fill = SolidColor(Color.Black))
    }.build()
}

/**
 * The map buttons of the tilted view: Tilt (cycles flat / 45 / 60 degrees) while the view is on, and "Reset to 2D" once the camera
 * is tilted. Nothing is drawn while the view is off.
 */
@Composable
fun Terrain3dButtons(controller: Terrain3dController, gloveMode: Boolean, modifier: Modifier = Modifier) {
    val m = MapControlMetrics.of(gloveMode)
    val tilt = stringResource(R.string.mp_t3d_tilt)
    val reset = stringResource(R.string.mp_t3d_reset)
    val tiltState = if (controller.tilted) stringResource(R.string.mp_t3d_tilted, controller.pitchDeg.toInt()) else stringResource(R.string.mp_t3d_flat)
    AnimatedVisibility(visible = controller.active, enter = fadeIn(), exit = fadeOut(), modifier = modifier) {
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(m.innerGap)) {
            AnimatedVisibility(visible = controller.tilted, enter = fadeIn(), exit = fadeOut()) {
                Surface(
                    onClick = { controller.resetTo2D() },
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shadowElevation = 4.dp,
                    modifier = Modifier.size(m.button).semantics { contentDescription = reset },
                ) {
                    Box(contentAlignment = Alignment.Center) { Text("2D", style = MaterialTheme.typography.labelLarge) }
                }
            }
            Surface(
                onClick = { controller.tiltStep() },
                shape = CircleShape,
                color = if (controller.tilted) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                shadowElevation = 4.dp,
                modifier = Modifier.size(m.button).semantics { contentDescription = tilt; stateDescription = tiltState },
            ) {
                Box(contentAlignment = Alignment.Center) { Icon(TerrainIcon, contentDescription = null, modifier = Modifier.size(m.icon)) }
            }
        }
    }
}

/**
 * A soft haze over the strip above the horizon, fading in with the pitch. MapLibre Native Android has no sky or fog style
 * property, so this is plain Compose drawing; it takes no touches.
 */
@Composable
fun Terrain3dHaze(controller: Terrain3dController, modifier: Modifier = Modifier) {
    val alpha = if (controller.active) Terrain3d.hazeAlpha(controller.pitchDeg) else 0f
    if (alpha <= 0f) return
    val haze = MaterialTheme.colorScheme.surface
    Canvas(modifier.fillMaxWidth()) {
        // The horizon sits higher the more the map is tilted; 18 % of the height at 60 degrees is a safe band.
        val band = size.height * 0.18f
        drawRect(Brush.verticalGradient(listOf(haze.copy(alpha = alpha), haze.copy(alpha = 0f)), endY = band), size = androidx.compose.ui.geometry.Size(size.width, band))
    }
}

/** The 3D block of the Base map page's Terrain section: the switch, its status line, and the relief-strength slider. */
@Composable
fun Terrain3dSection(
    controller: Terrain3dController,
    enabled: Boolean,
    exaggeration: Float,
    onEnabled: (Boolean) -> Unit,
    onExaggeration: (Float) -> Unit,
    gloveMode: Boolean,
    modifier: Modifier = Modifier,
) {
    val availability = controller.availability
    val blocked = availability as? Terrain3dAvailability.Blocked
    val title = stringResource(R.string.mp_t3d_title)
    val strengthText = formatStrength(exaggeration)
    val status = when (blocked?.reason) {
        Terrain3dBlock.LOW_RAM -> stringResource(R.string.mp_t3d_blocked_low_ram)
        Terrain3dBlock.BATTERY_SAVER -> stringResource(R.string.mp_t3d_blocked_battery)
        Terrain3dBlock.TOO_SLOW -> stringResource(R.string.mp_t3d_blocked_slow)
        Terrain3dBlock.NO_ENGINE -> stringResource(R.string.mp_t3d_blocked_engine)
        null -> stringResource(if (enabled) R.string.mp_t3d_status_on else R.string.mp_t3d_status_off)
    }
    val canSwitchOn = blocked == null || blocked.reason == Terrain3dBlock.TOO_SLOW
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = if (gloveMode) 72.dp else 56.dp)
                .toggleable(value = enabled, enabled = canSwitchOn || enabled, role = Role.Switch, onValueChange = onEnabled)
                .padding(horizontal = 20.dp, vertical = 6.dp)
                .semantics { stateDescription = status },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Same icon disc, spacing and title style as the other switch rows of the Base map page, so the column lines up.
            Surface(
                shape = CircleShape,
                color = if (enabled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        TerrainIcon, contentDescription = null, modifier = Modifier.size(22.dp),
                        tint = if (enabled) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Column(Modifier.weight(1f).padding(start = 14.dp, end = 12.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (blocked != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = enabled, onCheckedChange = null, enabled = canSwitchOn || enabled)
        }
        if (enabled && blocked == null) StrengthSlider(exaggeration, strengthText, onExaggeration, gloveMode)
    }
}

@Composable
private fun StrengthSlider(exaggeration: Float, shown: String, onChange: (Float) -> Unit, glove: Boolean) {
    val label = stringResource(R.string.mp_t3d_strength, shown)
    val steps = ((Terrain3d.MAX_EXAGGERATION - Terrain3d.MIN_EXAGGERATION) / Terrain3d.EXAGGERATION_STEP).toInt() - 1
    val less = stringResource(R.string.mp_t3d_less)
    val more = stringResource(R.string.mp_t3d_more)
    var drag by remember { mutableStateOf<Float?>(null) }
    val value = drag ?: exaggeration
    fun step(d: Float) = onChange(Terrain3d.clampExaggeration(exaggeration + d))
    Column(Modifier.padding(start = 74.dp, end = 20.dp, bottom = 8.dp)) {
        Text(stringResource(R.string.mp_t3d_strength, formatStrength(value)), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (glove) {
                IconButton(onClick = { step(-Terrain3d.EXAGGERATION_STEP) }, modifier = Modifier.size(56.dp).semantics { contentDescription = less }) {
                    Text("-", style = MaterialTheme.typography.titleLarge)
                }
            }
            Slider(
                value = value,
                onValueChange = { drag = it },
                onValueChangeFinished = { drag?.let { onChange(Terrain3d.clampExaggeration(it)) }; drag = null },
                valueRange = Terrain3d.MIN_EXAGGERATION..Terrain3d.MAX_EXAGGERATION,
                steps = steps,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { contentDescription = label; stateDescription = formatStrength(value) },
            )
            if (glove) {
                IconButton(onClick = { step(Terrain3d.EXAGGERATION_STEP) }, modifier = Modifier.size(56.dp).semantics { contentDescription = more }) {
                    Text("+", style = MaterialTheme.typography.titleLarge)
                }
            }
        }
    }
}

/** "1.5x" style text; the multiplication sign keeps the number unit-less in every language. */
internal fun formatStrength(v: Float): String = String.format(Locale.getDefault(), "%.1f\u00D7", Terrain3d.clampExaggeration(v))
