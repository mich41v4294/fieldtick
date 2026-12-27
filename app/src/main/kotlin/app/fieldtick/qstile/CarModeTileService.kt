package app.fieldtick.qstile

import android.content.Intent
import app.fieldtick.R
import app.fieldtick.car.CarModeForeground
import app.fieldtick.ui.car.CarModeActivity
import app.fieldtick.widget.WidgetPresentation

/**
 * "Car mode": opens the driving screen. Like the other tiles it works from the Quick Settings panel; the device has to
 * be unlocked first (car mode records a drive and a location track, so it is never started from the lock screen).
 */
class CarModeTileService : SurveyTileBase() {
    override val labelRes = R.string.tile_car_label
    override val iconRes = R.drawable.ic_tile_car
    override fun model(p: WidgetPresentation) = TileLogic.carMode(CarModeForeground.active)

    override fun launchIntent(): Intent = CarModeActivity.intent(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    override fun onClick() {
        unlockAndRun { openApp() }
    }
}
