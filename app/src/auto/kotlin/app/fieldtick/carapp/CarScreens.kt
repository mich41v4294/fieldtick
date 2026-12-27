package app.fieldtick.carapp

import android.os.Handler
import android.os.Looper
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.fieldtick.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Home of the car app: dose rate and level, detector link, last alert, "Start/Stop survey" and "Mark spot".
 * Follows the phone's survey while visible; [CarRefreshGate] keeps the rate of new templates down, and the row
 * titles never change (see [CarTemplates]), so updates are refreshes that do not use up the five steps of a task.
 */
class MainCarScreen(
    carContext: CarContext,
    private val port: CarSurveyPort,
    private val clock: () -> Long = System::currentTimeMillis,
    private val handler: Handler = Handler(Looper.getMainLooper()),
) : Screen(carContext) {
    private val gate = CarRefreshGate()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var subscription: AutoCloseable? = null
    private var marking = false
    private var rendered = false
    private val pending = Runnable { refresh() }
    private val tick = object : Runnable {
        override fun run() {
            consider()
            handler.postDelayed(this, TICK_MS)
        }
    }

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                subscription = port.observe { handler.post { consider() } }
                // A survey the phone lost (service killed) ages out of the picture: look again now and then.
                handler.postDelayed(tick, TICK_MS)
                consider()
            }

            override fun onStop(owner: LifecycleOwner) {
                subscription?.close()
                subscription = null
                handler.removeCallbacks(pending)
                handler.removeCallbacks(tick)
            }

            override fun onDestroy(owner: LifecycleOwner) {
                scope.cancel()
            }
        })
    }

    override fun onGetTemplate(): Template {
        val now = clock()
        val view = port.view(now)
        gate.onRendered(view, now)
        rendered = true
        return CarTemplates.main(
            carContext, view, port.alerts().firstOrNull(),
            onToggleSurvey = { toggleSurvey(port.view(clock()).running) },
            onMarkSpot = ::markSpot,
            onOpenAlerts = { screenManager.push(AlertsCarScreen(carContext, port)) },
        )
    }

    /** Sends a new template now or later, as the gate allows; nothing when the screen already shows the state. */
    private fun consider() {
        handler.removeCallbacks(pending)
        if (!rendered) return // the host asks for the first template itself
        val delay = gate.delayFor(port.view(clock()), clock()) ?: return
        if (delay <= 0L) refresh() else handler.postDelayed(pending, delay)
    }

    private fun refresh() {
        handler.removeCallbacks(pending)
        invalidate()
    }

    private fun toggleSurvey(running: Boolean) {
        if (running) {
            port.stop()
            toast(R.string.auto_stopped)
        } else when (val r = port.start()) {
            CarStartResult.Started -> toast(R.string.auto_starting)
            is CarStartResult.NeedsPhone -> screenManager.push(NeedPhoneCarScreen(carContext, r.why))
        }
        consider()
    }

    private fun markSpot() {
        if (marking) return
        marking = true
        scope.launch {
            val result = runCatching { port.markSpot() }.getOrDefault(CarMarkResult.FAILED)
            marking = false
            toast(
                when (result) {
                    CarMarkResult.SAVED -> R.string.auto_spot_marked
                    CarMarkResult.NO_POSITION -> R.string.auto_spot_no_position
                    CarMarkResult.FAILED -> R.string.auto_spot_failed
                },
            )
        }
    }

    private fun toast(res: Int) = CarToast.makeText(carContext, carContext.getString(res), CarToast.LENGTH_SHORT).show()

    companion object {
        const val TICK_MS = 10_000L
    }
}

/** The last alerts of this session (a snapshot taken when the screen opens: a list that changed under the driver's eyes would use up steps). */
class AlertsCarScreen(carContext: CarContext, private val port: CarSurveyPort) : Screen(carContext) {
    private val template: Template by lazy { CarTemplates.alerts(carContext, port.alerts()) }
    override fun onGetTemplate(): Template = template
}

/** Shown when a survey cannot be started from the car. */
class NeedPhoneCarScreen(carContext: CarContext, private val why: CarNeedsPhone) : Screen(carContext) {
    override fun onGetTemplate(): Template = CarTemplates.needPhone(carContext, why)
}
