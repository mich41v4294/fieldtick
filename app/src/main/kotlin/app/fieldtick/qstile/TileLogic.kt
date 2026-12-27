package app.fieldtick.qstile

import app.fieldtick.widget.WidgetConnection
import app.fieldtick.widget.WidgetFreshness
import app.fieldtick.widget.WidgetPresentation

enum class TileKind { ACTIVE, INACTIVE, UNAVAILABLE }

enum class TileSubtitle {
    /** Survey tile, nothing running: "Tap to start". */
    TAP_TO_START,
    /** The value (and unit) of a live survey; [TileModel.valueText]. */
    VALUE,
    CONNECTING,
    NO_DATA,
    /** The survey runs, no value yet: "Survey running". */
    RUNNING,
    /** Mark-find tile without a survey. */
    NEED_SURVEY,
    /** Mark-find tile ready. */
    TAP_TO_MARK,
    /** Car-mode tile, car mode not open: "Tap to open". */
    TAP_TO_OPEN,
    /** Car-mode tile while car mode is on screen. */
    OPEN,
}

data class TileModel(val kind: TileKind, val subtitle: TileSubtitle, val valueText: String? = null)

/** The state of both Quick Settings tiles as a function of what the surfaces know about the survey. */
object TileLogic {
    /** "Survey": on while a survey runs (the toggle's state), the dose as its subtitle. */
    fun survey(p: WidgetPresentation): TileModel {
        if (p.freshness == WidgetFreshness.IDLE) return TileModel(TileKind.INACTIVE, TileSubtitle.TAP_TO_START)
        val value = p.value?.let { v -> "$v ${p.unit.orEmpty()}".trim() }
        return when {
            p.connection == WidgetConnection.CONNECTING -> TileModel(TileKind.ACTIVE, TileSubtitle.CONNECTING)
            p.connection == WidgetConnection.LIVE && value != null -> TileModel(TileKind.ACTIVE, TileSubtitle.VALUE, value)
            p.connection == WidgetConnection.LIVE -> TileModel(TileKind.ACTIVE, TileSubtitle.RUNNING)
            else -> TileModel(TileKind.ACTIVE, TileSubtitle.NO_DATA)
        }
    }

    /** "Car mode": opens the driving screen; shown as on while that screen is open (it is a launcher, never a toggle). */
    fun carMode(open: Boolean): TileModel =
        if (open) TileModel(TileKind.ACTIVE, TileSubtitle.OPEN) else TileModel(TileKind.INACTIVE, TileSubtitle.TAP_TO_OPEN)

    /** "Mark find": usable (and tappable) only while a survey is running with current data; greyed out otherwise. */
    fun markFind(p: WidgetPresentation): TileModel =
        if (p.canMarkFind) TileModel(TileKind.INACTIVE, TileSubtitle.TAP_TO_MARK)
        else TileModel(TileKind.UNAVAILABLE, TileSubtitle.NEED_SURVEY)
}
