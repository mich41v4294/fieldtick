package app.fieldtick.qstile

import android.app.StatusBarManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import androidx.annotation.StringRes
import app.fieldtick.R
import app.fieldtick.settings.QuickTile
import app.fieldtick.widget.FieldTickWidgetReceiver

/** Settings entry points for the home-screen surfaces: ask the system to add a Quick Settings tile or the widget. */
object QuickAccess {
    /**
     * Asks the system to add [tile] (the system shows its own confirmation). [onResult] gets the message to show,
     * on the main thread; Android 12 cannot be asked, so the user is pointed to the Quick Settings editor.
     */
    fun requestTile(context: Context, tile: QuickTile, onResult: (Int) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            onResult(R.string.widget_tile_old_android)
            return
        }
        val (service, label, icon) = when (tile) {
            QuickTile.SURVEY -> Triple(SurveyTileService::class.java, R.string.tile_survey_label, R.drawable.ic_stat_radiation)
            QuickTile.MARK_FIND -> Triple(MarkFindTileService::class.java, R.string.tile_find_label, R.drawable.ic_widget_flag)
            QuickTile.CAR_MODE -> Triple(CarModeTileService::class.java, R.string.tile_car_label, R.drawable.ic_tile_car)
        }
        val manager = context.getSystemService(StatusBarManager::class.java)
        if (manager == null) {
            onResult(R.string.widget_tile_failed)
            return
        }
        runCatching {
            manager.requestAddTileService(
                ComponentName(context, service), context.getString(label), Icon.createWithResource(context, icon),
                context.mainExecutor,
            ) { code ->
                resultMessage(code)?.let(onResult)
            }
        }.onFailure { onResult(R.string.widget_tile_failed) }
    }

    /** Result codes of `StatusBarManager.requestAddTileService`: 0 not added (user declined), 1 already added, 2 added, < 0 errors. */
    @StringRes
    internal fun resultMessage(code: Int): Int? = when {
        code == 0 -> null
        code == 1 -> R.string.widget_tile_already
        code == 2 -> R.string.widget_tile_added
        else -> R.string.widget_tile_failed
    }

    /** Asks the launcher to pin the widget; returns the message to show when that is not possible, else null. */
    @StringRes
    fun requestWidget(context: Context): Int? {
        val manager = AppWidgetManager.getInstance(context)
        val ok = manager.isRequestPinAppWidgetSupported &&
            runCatching { manager.requestPinAppWidget(ComponentName(context, FieldTickWidgetReceiver::class.java), null, null) }.getOrDefault(false)
        return if (ok) null else R.string.widget_pin_unsupported
    }
}
