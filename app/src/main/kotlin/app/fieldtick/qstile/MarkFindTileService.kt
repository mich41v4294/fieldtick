package app.fieldtick.qstile

import android.os.Handler
import android.os.Looper
import app.fieldtick.R
import app.fieldtick.widget.SurveyShortcuts
import app.fieldtick.widget.WidgetPresentation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** "Mark find": logs a find at the current position; greyed out unless a survey is running. */
class MarkFindTileService : SurveyTileBase() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())

    override val labelRes = R.string.tile_find_label
    override val iconRes = R.drawable.ic_widget_flag
    override fun model(p: WidgetPresentation) = TileLogic.markFind(p)

    override fun onClick() {
        if (model(presentation()).kind == TileKind.UNAVAILABLE) return
        // A find is a note about the place the user is standing at: fine from the lock screen, no unlock needed.
        scope.launch {
            val ok = SurveyShortcuts.markFind(applicationContext)
            render()
            if (ok) setDone()
        }
    }

    /** Shows "Marked" for a moment, then the ready state again. */
    private fun setDone() {
        qsTile?.subtitle = getString(R.string.tile_find_done)
        qsTile?.updateTile()
        handler.postDelayed({ render() }, 2_000L)
    }

    override fun onStopListening() {
        handler.removeCallbacksAndMessages(null)
        super.onStopListening()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
