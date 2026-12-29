package app.fieldtick.ui.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.model.coverage.SweepMode
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** Touch target of every handle: the glove-friendly 48 dp, much bigger than the dot that is drawn. */
private val Target = 48.dp

/**
 * Drawn over the map while an area is being shaped: big draggable corner handles, small midpoint handles that insert a corner,
 * the crosshair the non-gesture buttons use, and (in the plan preview) the direction handle of straight lines.
 * Everything follows the camera through [app.fieldtick.map.ui.CoverageSweepPlugin.cameraTick]; taps on empty map space still reach the map.
 */
@Composable
internal fun AreaEditorOverlay(c: CoverageSweepController) {
    // Reading the tick makes this recompose on every camera move, so the handles stay on their corners.
    @Suppress("UNUSED_VARIABLE") val tick = c.plugin.cameraTick
    val mode = c.ui.mode
    Box(Modifier.fillMaxSize()) {
        when (mode) {
            is CoverageMode.Editing -> {
                Crosshair(c)
                MidpointHandles(c, mode)
                CornerHandles(c, mode)
            }
            is CoverageMode.CircleTool -> Crosshair(c)
            is CoverageMode.Planning -> DirectionHandle(c)
            else -> Unit
        }
    }
}

@Composable
private fun Crosshair(c: CoverageSweepController) {
    val at = c.plugin.centre()?.let { c.plugin.toScreen(it) } ?: return
    val d = LocalDensity.current
    val half = with(d) { 20.dp.toPx() }
    val color = MaterialTheme.colorScheme.primary
    val desc = stringResource(R.string.ft_cov_crosshair_desc)
    Canvas(
        Modifier
            .offset { IntOffset((at.x - half).roundToInt(), (at.y - half).roundToInt()) }
            .size(40.dp)
            .semantics { contentDescription = desc },
    ) {
        val w = 2.dp.toPx()
        val c0 = Offset(size.width / 2, size.height / 2)
        drawLine(color, Offset(0f, c0.y), Offset(size.width, c0.y), w)
        drawLine(color, Offset(c0.x, 0f), Offset(c0.x, size.height), w)
        drawCircle(color, radius = 6.dp.toPx(), center = c0, style = Stroke(w))
    }
}

@Composable
private fun CornerHandles(c: CoverageSweepController, m: CoverageMode.Editing) {
    val total = m.editor.size
    for (i in 0 until total) {
        key(i) {
            // (No `?: return@key`: that pattern makes D8 fail with $$$$$NON_LOCAL_RETURN$$$$$ in this inline composable lambda.)
            val at = c.corner(i)?.let { c.plugin.toScreen(it) }
            if (at != null) CornerHandle(c, i, total, at.x, at.y, selected = m.selected == i)
        }
    }
}

@Composable
private fun CornerHandle(c: CoverageSweepController, index: Int, total: Int, x: Float, y: Float, selected: Boolean) {
    val d = LocalDensity.current
    val half = with(d) { (Target / 2).toPx() }
    val haptic = LocalHapticFeedback.current
    val desc = stringResource(R.string.ft_cov_corner_desc, index + 1, total)
    val delete = stringResource(R.string.ft_cov_corner_delete)
    val toCentre = stringResource(R.string.ft_cov_corner_move_centre)
    val ring = MaterialTheme.colorScheme.primary
    Box(
        Modifier
            .offset { IntOffset((x - half).roundToInt(), (y - half).roundToInt()) }
            .size(Target)
            .semantics(mergeDescendants = true) {
                contentDescription = desc
                role = Role.Button
                // TalkBack: double-tap deletes; the actions menu moves the corner to the crosshair without any dragging.
                onClick(label = delete) { c.editorDelete(index); true }
                customActions = listOf(CustomAccessibilityAction(toCentre) { c.editorBeginDrag(index); c.editorMoveSelectedToCentre(); true })
            }
            .pointerInput(index) {
                detectTapGestures(onTap = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); c.editorDelete(index) })
            }
            .pointerInput(index) {
                var px = 0f
                var py = 0f
                detectDragGestures(
                    onDragStart = {
                        val p = c.corner(index)?.let { c.plugin.toScreen(it) }
                        px = p?.x ?: x; py = p?.y ?: y
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        c.editorBeginDrag(index)
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        px += amount.x; py += amount.y
                        c.plugin.fromScreen(px, py)?.let { c.editorDrag(index, it) }
                    },
                )
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val r = (if (selected) 13.dp else 11.dp).toPx()
            drawCircle(Color.White, radius = r + 2.dp.toPx(), center = center)
            drawCircle(if (selected) ring else Color.White, radius = r, center = center)
            drawCircle(ring, radius = r, center = center, style = Stroke(3.dp.toPx()))
        }
    }
}

@Composable
private fun MidpointHandles(c: CoverageSweepController, m: CoverageMode.Editing) {
    val d = LocalDensity.current
    val half = with(d) { (Target / 2).toPx() }
    val minGap = with(d) { 76.dp.toPx() }
    val n = m.editor.size
    for (edge in 0 until m.editor.midpointCount) {
        key(edge) {
            val a = c.corner(edge)?.let { c.plugin.toScreen(it) }
            val b = c.corner((edge + 1) % n)?.let { c.plugin.toScreen(it) }
            // Two corners closer than a finger: no room for a handle between them (zoom in to add one).
            if (a != null && b != null && hypot(a.x - b.x, a.y - b.y) >= minGap) {
                MidpointHandle(c, edge, n, (a.x + b.x) / 2, (a.y + b.y) / 2, half)
            }
        }
    }
}

@Composable
private fun MidpointHandle(c: CoverageSweepController, edge: Int, total: Int, x: Float, y: Float, half: Float) {
    val haptic = LocalHapticFeedback.current
    val desc = stringResource(R.string.ft_cov_mid_desc, edge + 1, (edge + 1) % total + 1)
    val ring = MaterialTheme.colorScheme.primary
    Box(
        Modifier
            .offset { IntOffset((x - half).roundToInt(), (y - half).roundToInt()) }
            .size(Target)
            .semantics(mergeDescendants = true) {
                contentDescription = desc
                role = Role.Button
                onClick { c.editorInsert(edge); true }
            }
            .pointerInput(edge) {
                detectTapGestures(onTap = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); c.editorInsert(edge) })
            }
            .pointerInput(edge) {
                var px = 0f
                var py = 0f
                var corner: Int? = null
                detectDragGestures(
                    onDragStart = {
                        val p = c.midpoint(edge)?.let { c.plugin.toScreen(it) }
                        px = p?.x ?: x; py = p?.y ?: y
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        corner = c.editorBeginInsertDrag(edge)
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        px += amount.x; py += amount.y
                        val i = corner
                        if (i != null) c.plugin.fromScreen(px, py)?.let { c.editorDrag(i, it) }
                    },
                )
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(Color.White.copy(alpha = 0.85f), radius = 7.dp.toPx(), center = center)
            drawCircle(ring, radius = 7.dp.toPx(), center = center, style = Stroke(2.dp.toPx()))
        }
    }
}

/**
 * The direction handle of the plan preview (straight lines): a round handle on a short arm from the middle of the area. Drag it
 * to turn the lines; the angle is the direction from the middle to the finger.
 */
@Composable
private fun DirectionHandle(c: CoverageSweepController) {
    val plan = c.ui.plan ?: return
    val preview = plan.computation?.preview ?: return
    if (!directionApplies(plan.options.mode, preview.plan.mode)) return // contours and along-the-slope lines follow the terrain
    val anchor = c.planAnchor() ?: return
    val centre = c.plugin.toScreen(anchor) ?: return
    val d = LocalDensity.current
    val arm = with(d) { 72.dp.toPx() }
    val half = with(d) { (Target / 2).toPx() }
    val bearing = preview.plan.bearingDeg
    val rad = Math.toRadians(bearing)
    val hx = centre.x + (sin(rad) * arm).toFloat()
    val hy = centre.y - (cos(rad) * arm).toFloat()
    val haptic = LocalHapticFeedback.current
    val ring = MaterialTheme.colorScheme.primary
    val desc = stringResource(R.string.ft_cov_dir_handle_desc, bearing.roundToInt())
    Canvas(Modifier.fillMaxSize()) {
        drawLine(ring, Offset(centre.x, centre.y), Offset(hx, hy), 3.dp.toPx())
        drawCircle(ring, radius = 5.dp.toPx(), center = Offset(centre.x, centre.y))
    }
    Box(
        Modifier
            .offset { IntOffset((hx - half).roundToInt(), (hy - half).roundToInt()) }
            .size(Target)
            .semantics { contentDescription = desc; role = Role.Button }
            .pointerInput(Unit) {
                var px = 0f
                var py = 0f
                detectDragGestures(
                    onDragStart = { px = hx; py = hy; haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
                    onDrag = { change, amount ->
                        change.consume()
                        px += amount.x; py += amount.y
                        val deg = Math.toDegrees(atan2((px - centre.x).toDouble(), -(py - centre.y).toDouble()))
                        c.setPlanBearing((((deg % 180.0) + 180.0) % 180.0).toFloat())
                    },
                )
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(Color.White, radius = 15.dp.toPx(), center = center)
            drawCircle(ring, radius = 13.dp.toPx(), center = center, style = Stroke(3.dp.toPx()))
        }
    }
}
