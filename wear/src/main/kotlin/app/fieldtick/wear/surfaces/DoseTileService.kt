package app.fieldtick.wear.surfaces

import android.content.Context
import android.util.Log
import app.fieldtick.prefs.PrefsFiles
import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import androidx.annotation.StringRes
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.tiles.EventBuilders
import androidx.wear.tiles.Material3TileService
import androidx.wear.tiles.RequestBuilders.TileRequest
import androidx.wear.tiles.TileBuilders.Tile
import app.fieldtick.wear.PhoneLink
import app.fieldtick.wear.R
import app.fieldtick.wear.SendResult
import app.fieldtick.wear.logic.ClickDeduper
import app.fieldtick.wear.logic.TileClicks
import app.fieldtick.wearbridge.WatchAction
import kotlinx.coroutines.withTimeoutOrNull

/** One-shot confirmation shown in the tile's title after an in-tile action. */
data class TileFeedback(@StringRes val textRes: Int)

/**
 * The FieldTick tile. Renders [DoseTile] from the latest frame ([Surfaces.model]) and handles the in-tile
 * buttons: a tap on Mark find / Announce reloads the tile with that clickable id, and the action is sent to the
 * phone through the same [PhoneLink] path as the watch app's Actions page.
 */
class DoseTileService : Material3TileService() {

    override suspend fun MaterialScope.tileResponse(requestParams: TileRequest): Tile {
        val ctx = this@DoseTileService
        Surfaces.setTileActive(ctx, true)
        val feedback = handleClick(ctx, requestParams.currentState.lastClickableId)
        val now = System.currentTimeMillis()
        return DoseTile.tile(ctx, deviceConfiguration, protoLayoutScope, Surfaces.model(ctx, nowWallMs = now), feedback, now, nonce = now)
    }

    override fun onTileAddEvent(requestParams: EventBuilders.TileAddEvent) {
        Surfaces.setTileActive(this, true)
    }

    override fun onTileRemoveEvent(requestParams: EventBuilders.TileRemoveEvent) {
        Surfaces.setTileActive(this, false)
    }

    companion object {
        private const val TAG = "FieldTick"
        private const val KEY_SEEN = "seen"
        /** The tile must answer within a few seconds; PhoneLink itself retries once inside this. */
        private const val SEND_TIMEOUT_MS = 6_000L

        @Volatile private var deduper: ClickDeduper? = null

        private fun prefs(context: Context) = SharedPreferencesKeyValueStore.open(context, PrefsFiles.WATCH_TILE_CLICKS)

        private fun deduper(context: Context): ClickDeduper = deduper ?: synchronized(this) {
            deduper ?: ClickDeduper.decode(prefs(context).getString(KEY_SEEN))
                .also { deduper = it }
        }

        /** Sends the tapped action (once per clickable id) and returns what the tile should confirm. */
        suspend fun handleClick(context: Context, clickableId: String?): TileFeedback? {
            val action = TileClicks.parse(clickableId) ?: return null
            val d = deduper(context)
            if (!d.firstTime(clickableId!!)) return null
            prefs(context).edit { putString(KEY_SEEN, d.encode()) }
            val app = context.applicationContext
            val result = withTimeoutOrNull(SEND_TIMEOUT_MS) { PhoneLink.send(app, action) }
            Log.i(TAG, "tile $action → ${result ?: "timeout"}")
            // A timeout stops waiting, not the send: it may still arrive, so don't claim it failed (or the wearer
            // taps again and marks the find twice).
            if (result == null) return TileFeedback(R.string.tile_not_confirmed)
            return TileFeedback(
                when (result) {
                    SendResult.SENT -> if (action == WatchAction.MARK_FIND) R.string.tile_find_marked else R.string.tile_announced
                    SendResult.NO_PHONE -> R.string.confirm_no_phone
                    SendResult.FAILED -> R.string.confirm_failed
                },
            )
        }
    }
}
