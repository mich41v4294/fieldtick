package app.fieldtick.carapp

import android.content.Context
import app.fieldtick.app
import app.fieldtick.live.LiveFormat
import app.fieldtick.model.DoseRateUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference

/**
 * Where the car screens get their [CarSurveyPort]: the one live car session of the app (`AppGraph.carSession`, shared
 * with the phone's car screen; Android Auto never talks to the engine itself, docs/design/CAR_MODE.md), with the dose
 * in the user's unit. [override] is for tests. The port must be closed with its session.
 */
object CarSurveyPorts {
    @Volatile var override: CarSurveyPort? = null

    fun get(context: Context): CarSurveyPort = override ?: fromApp(context)

    private fun fromApp(context: Context): CarSurveyPort {
        val graph = context.app.graph
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val unit = AtomicReference(DoseRateUnit.MICRO_SV_H)
        // The reading follows the user's display choice, like the Live screen and the widget.
        scope.launch { runCatching { graph.settings.collect { unit.set(it.display.doseRateUnit) } } }
        val locale = context.resources.configuration.locales[0] ?: java.util.Locale.getDefault()
        return HubCarSurveyPort(graph.carSession, { LiveFormat.doseRateMeasure(it, unit.get(), locale).let { m -> m.value to m.unit } }, scope)
    }
}
