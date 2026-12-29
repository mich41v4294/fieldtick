package app.fieldtick.qstile

import android.app.PendingIntent
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.StringRes
import app.fieldtick.R
import app.fieldtick.widget.SurveyShortcuts
import app.fieldtick.widget.WidgetPresentation
import app.fieldtick.widget.WidgetStore

/**
 * Base of both tiles: follows the stored survey picture ([WidgetStore]) while the Quick Settings panel is open (so the
 * survey engine is never built just to draw a tile) and opens the app when a command needs it.
 */
abstract class SurveyTileBase : TileService() {
    private var observer: AutoCloseable? = null

    abstract fun model(p: WidgetPresentation): TileModel
    @get:StringRes abstract val labelRes: Int
    abstract val iconRes: Int

    override fun onStartListening() {
        observer = WidgetStore(this).observe { render() }
        render()
    }

    override fun onStopListening() {
        observer?.close()
        observer = null
    }

    protected fun presentation(): WidgetPresentation =
        WidgetPresentation.of(WidgetStore(this).read(), System.currentTimeMillis())

    /** Draws [m] (or the stored picture's model) on the tile. */
    protected fun render(m: TileModel = model(presentation())) {
        val tile = qsTile ?: return
        tile.label = getString(labelRes)
        tile.icon = Icon.createWithResource(this, iconRes)
        tile.state = when (m.kind) {
            TileKind.ACTIVE -> Tile.STATE_ACTIVE
            TileKind.INACTIVE -> Tile.STATE_INACTIVE
            TileKind.UNAVAILABLE -> Tile.STATE_UNAVAILABLE
        }
        tile.subtitle = subtitleText(this, m)
        tile.contentDescription = listOfNotNull(tile.label, tile.subtitle).joinToString(", ")
        tile.updateTile()
    }

    /** What [openApp] starts: the app's front door unless a tile points somewhere more specific. */
    protected open fun launchIntent(): android.content.Intent = SurveyShortcuts.openAppIntent(this)

    /** Opens FieldTick from the tile (collapsing the panel); the API changed in Android 14. */
    protected fun openApp() {
        val intent = launchIntent()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION")
            @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated") // the PendingIntent overload needs API 34
            startActivityAndCollapse(intent)
        }
    }
}

/** "Survey": a toggle that starts the remembered detector's survey or stops the running one. */
class SurveyTileService : SurveyTileBase() {
    override val labelRes = R.string.tile_survey_label
    override val iconRes = R.drawable.ic_stat_radiation
    override fun model(p: WidgetPresentation) = TileLogic.survey(p)

    override fun onClick() {
        val running = model(presentation()).kind == TileKind.ACTIVE
        when {
            running -> {
                // Stopping is always allowed, locked or not: it is the safe direction.
                runCatching { SurveyShortcuts.stop(this) }
                render(TileModel(TileKind.INACTIVE, TileSubtitle.TAP_TO_START))
            }
            !SurveyShortcuts.canStartWithoutApp(this) -> unlockAndRun { openApp() }
            // Starting connects to a detector and records a location track: only with the device unlocked.
            else -> unlockAndRun { start() }
        }
    }

    private fun start() {
        when (SurveyShortcuts.start(this)) {
            SurveyShortcuts.StartResult.STARTED -> render(TileModel(TileKind.ACTIVE, TileSubtitle.CONNECTING))
            SurveyShortcuts.StartResult.NEEDS_APP -> openApp()
        }
    }
}

internal fun subtitleText(context: Context, m: TileModel): String = when (m.subtitle) {
    TileSubtitle.TAP_TO_START -> context.getString(R.string.tile_survey_idle)
    TileSubtitle.VALUE -> m.valueText.orEmpty()
    TileSubtitle.CONNECTING -> context.getString(R.string.widget_connecting)
    TileSubtitle.NO_DATA -> context.getString(R.string.widget_no_data)
    TileSubtitle.RUNNING -> context.getString(R.string.widget_survey_running)
    TileSubtitle.NEED_SURVEY -> context.getString(R.string.tile_find_need_survey)
    TileSubtitle.TAP_TO_MARK -> context.getString(R.string.tile_find_ready)
    TileSubtitle.TAP_TO_OPEN -> context.getString(R.string.tile_car_idle)
    TileSubtitle.OPEN -> context.getString(R.string.tile_car_open)
}
