package app.fieldtick.readme.store

import java.awt.geom.AffineTransform
import java.awt.geom.Path2D
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Parser for the subset of Android/SVG path data the launcher icon uses (M L H V A C Z, absolute and relative).
 * Arcs are flattened to short line segments (1 degree steps), which is exact enough at any icon size.
 */
internal object SvgPath {
    private val token = Regex("[MmLlHhVvAaCcZz]|-?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?")

    fun parse(d: String): Path2D.Double {
        val t = token.findAll(d).map { it.value }.toList()
        var i = 0
        fun num() = t[i++].toDouble()
        val path = Path2D.Double(Path2D.WIND_NON_ZERO)
        var x = 0.0
        var y = 0.0
        var sx = 0.0
        var sy = 0.0
        var cmd = ' '
        while (i < t.size) {
            if (t[i][0].isLetter()) cmd = t[i++][0]
            val rel = cmd.isLowerCase()
            when (cmd.uppercaseChar()) {
                'M' -> { val nx = num(); val ny = num(); x = if (rel) x + nx else nx; y = if (rel) y + ny else ny; sx = x; sy = y; path.moveTo(x, y); cmd = if (rel) 'l' else 'L' }
                'L' -> { val nx = num(); val ny = num(); x = if (rel) x + nx else nx; y = if (rel) y + ny else ny; path.lineTo(x, y) }
                'H' -> { val nx = num(); x = if (rel) x + nx else nx; path.lineTo(x, y) }
                'V' -> { val ny = num(); y = if (rel) y + ny else ny; path.lineTo(x, y) }
                'C' -> {
                    val c = DoubleArray(6) { num() }
                    if (rel) for (k in 0 until 6) c[k] += if (k % 2 == 0) x else y
                    path.curveTo(c[0], c[1], c[2], c[3], c[4], c[5]); x = c[4]; y = c[5]
                }
                'A' -> {
                    val rx = num(); val ry = num(); val rot = num(); val large = num() != 0.0; val sweep = num() != 0.0
                    val nx = num(); val ny = num()
                    val ex = if (rel) x + nx else nx
                    val ey = if (rel) y + ny else ny
                    arc(path, x, y, rx, ry, rot, large, sweep, ex, ey)
                    x = ex; y = ey
                }
                'Z' -> { path.closePath(); x = sx; y = sy }
                else -> error("unsupported path command $cmd")
            }
        }
        return path
    }

    /** SVG 1.1 appendix F.6.5 endpoint to centre parameterisation. */
    private fun arc(p: Path2D.Double, x1: Double, y1: Double, rxIn: Double, ryIn: Double, rotDeg: Double, large: Boolean, sweep: Boolean, x2: Double, y2: Double) {
        var rx = abs(rxIn)
        var ry = abs(ryIn)
        if (rx == 0.0 || ry == 0.0 || (x1 == x2 && y1 == y2)) { p.lineTo(x2, y2); return }
        val phi = Math.toRadians(rotDeg)
        val dx = (x1 - x2) / 2
        val dy = (y1 - y2) / 2
        val x1p = cos(phi) * dx + sin(phi) * dy
        val y1p = -sin(phi) * dx + cos(phi) * dy
        val lambda = x1p * x1p / (rx * rx) + y1p * y1p / (ry * ry)
        if (lambda > 1) { rx *= sqrt(lambda); ry *= sqrt(lambda) }
        val num = rx * rx * ry * ry - rx * rx * y1p * y1p - ry * ry * x1p * x1p
        val den = rx * rx * y1p * y1p + ry * ry * x1p * x1p
        val coef = (if (large == sweep) -1 else 1) * sqrt((num / den).coerceAtLeast(0.0))
        val cxp = coef * rx * y1p / ry
        val cyp = -coef * ry * x1p / rx
        val cx = cos(phi) * cxp - sin(phi) * cyp + (x1 + x2) / 2
        val cy = sin(phi) * cxp + cos(phi) * cyp + (y1 + y2) / 2
        fun ang(ux: Double, uy: Double, vx: Double, vy: Double) = atan2(ux * vy - uy * vx, ux * vx + uy * vy)
        val th1 = ang(1.0, 0.0, (x1p - cxp) / rx, (y1p - cyp) / ry)
        var dth = ang((x1p - cxp) / rx, (y1p - cyp) / ry, (-x1p - cxp) / rx, (-y1p - cyp) / ry)
        if (!sweep && dth > 0) dth -= 2 * PI
        if (sweep && dth < 0) dth += 2 * PI
        val steps = maxOf(2, (abs(dth) / (PI / 180)).toInt())
        for (s in 1..steps) {
            val th = th1 + dth * s / steps
            val px = cos(phi) * rx * cos(th) - sin(phi) * ry * sin(th) + cx
            val py = sin(phi) * rx * cos(th) + cos(phi) * ry * sin(th) + cy
            p.lineTo(px, py)
        }
    }

    fun transformed(p: Path2D.Double, at: AffineTransform) = Path2D.Double(p, at)
    @Suppress("unused") private fun dist(a: Double, b: Double) = hypot(a, b)
}
