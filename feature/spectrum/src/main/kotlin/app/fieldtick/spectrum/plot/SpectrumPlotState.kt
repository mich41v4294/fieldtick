package app.fieldtick.spectrum.plot

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/**
 * Hoistable interaction state of the spectrum plot: the visible energy window (zoom/pan) and the crosshair.
 * Read only in the draw phase by the plot, so zooming and scrubbing redraw without recomposing.
 */
@Stable
class SpectrumPlotState(
    initialWindowKeV: ClosedFloatingPointRange<Double>? = null,
    initialCursorKeV: Double? = null,
) {
    var domainMinKeV by mutableDoubleStateOf(Double.NaN)
        private set
    var domainMaxKeV by mutableDoubleStateOf(Double.NaN)
        private set
    var windowMinKeV by mutableDoubleStateOf(initialWindowKeV?.start ?: Double.NaN)
        private set
    var windowMaxKeV by mutableDoubleStateOf(initialWindowKeV?.endInclusive ?: Double.NaN)
        private set

    /** Crosshair energy, keV; null = hidden. */
    var cursorKeV by mutableStateOf(initialCursorKeV)

    private val hasDomain get() = !domainMinKeV.isNaN() && domainMaxKeV > domainMinKeV

    val isZoomed: Boolean
        get() = hasDomain && !windowMinKeV.isNaN() &&
            (windowMaxKeV - windowMinKeV) < (domainMaxKeV - domainMinKeV) * 0.995

    /** Domain span / window span (1 = fully zoomed out). */
    val zoomFactor: Double
        get() = if (!hasDomain || windowMinKeV.isNaN()) 1.0 else (domainMaxKeV - domainMinKeV) / (windowMaxKeV - windowMinKeV)

    /** Called by the plot when its data range changes. Keeps the current window if it still fits. */
    fun updateDomain(minKeV: Double, maxKeV: Double) {
        if (minKeV == domainMinKeV && maxKeV == domainMaxKeV) return
        if (!(maxKeV > minKeV)) return
        domainMinKeV = minKeV
        domainMaxKeV = maxKeV
        if (windowMinKeV.isNaN() || windowMaxKeV.isNaN() || windowMaxKeV <= windowMinKeV) {
            windowMinKeV = minKeV; windowMaxKeV = maxKeV
        } else {
            setWindow(PlotMath.clampWindow(windowMinKeV, windowMaxKeV, minKeV, maxKeV))
        }
    }

    /** Zoom by [factor] (> 1 = in) keeping [focusKeV] fixed on screen. */
    fun zoomBy(factor: Double, focusKeV: Double) {
        if (!hasDomain || !(factor > 0) || factor == 1.0) return
        setWindow(PlotMath.zoomWindow(windowMinKeV, windowMaxKeV, factor, focusKeV, domainMinKeV, domainMaxKeV, MIN_SPAN_KEV))
    }

    fun panBy(deltaKeV: Double) {
        if (!hasDomain || deltaKeV == 0.0) return
        setWindow(PlotMath.clampWindow(windowMinKeV + deltaKeV, windowMaxKeV + deltaKeV, domainMinKeV, domainMaxKeV))
    }

    /** Shows `[minKeV, maxKeV]` (clamped to the domain). */
    fun showRange(minKeV: Double, maxKeV: Double) {
        if (!(maxKeV > minKeV)) return
        if (!hasDomain) {
            windowMinKeV = minKeV; windowMaxKeV = maxKeV; return
        }
        val span = maxOf(maxKeV - minKeV, MIN_SPAN_KEV)
        val mid = (minKeV + maxKeV) / 2
        setWindow(PlotMath.clampWindow(mid - span / 2, mid + span / 2, domainMinKeV, domainMaxKeV))
    }

    fun resetZoom() {
        if (!hasDomain) return
        windowMinKeV = domainMinKeV; windowMaxKeV = domainMaxKeV
    }

    private fun setWindow(w: Pair<Double, Double>) {
        windowMinKeV = w.first; windowMaxKeV = w.second
    }

    companion object {
        const val MIN_SPAN_KEV = 25.0

        val Saver: Saver<SpectrumPlotState, List<Double>> = Saver(
            save = { listOf(it.windowMinKeV, it.windowMaxKeV, it.cursorKeV ?: Double.NaN) },
            restore = {
                val w = if (it[0].isNaN() || it[1].isNaN()) null else it[0]..it[1]
                SpectrumPlotState(w, it[2].takeUnless { c -> c.isNaN() })
            },
        )
    }
}

@Composable
fun rememberSpectrumPlotState(
    initialWindowKeV: ClosedFloatingPointRange<Double>? = null,
    initialCursorKeV: Double? = null,
): SpectrumPlotState = rememberSaveable(saver = SpectrumPlotState.Saver) {
    SpectrumPlotState(initialWindowKeV, initialCursorKeV)
}
