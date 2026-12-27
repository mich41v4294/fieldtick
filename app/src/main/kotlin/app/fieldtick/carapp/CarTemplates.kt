package app.fieldtick.carapp

import android.text.SpannableString
import android.text.Spanned
import androidx.car.app.CarContext
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarText
import androidx.car.app.model.ForegroundCarColorSpan
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.constraints.ConstraintManager
import app.fieldtick.R
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.Trend
import java.text.DateFormat
import java.util.Date

/**
 * The templates of the Android Auto app (category IoT: view the state of the connected device, one-touch on/off,
 * alarm notifications; docs/design/CAR_MODE.md). Pure functions of the state, so tests read the content directly.
 *
 * Refresh rule of PaneTemplate: a new template counts as a refresh (no step used) when the template title, the
 * number of rows and each row's title stay the same. So the row titles here never change; everything that changes
 * (value, level, link, last alert) is row text, and the actions may change freely.
 */
object CarTemplates {
    fun main(
        ctx: CarContext,
        view: CarSurveyView,
        lastAlert: CarAlert?,
        onToggleSurvey: () -> Unit,
        onMarkSpot: () -> Unit,
        onOpenAlerts: () -> Unit,
    ): Template {
        val pane = Pane.Builder()
            .addRow(doseRow(ctx, view))
            .addRow(Row.Builder().setTitle(ctx.getString(R.string.auto_row_detector)).addText(linkText(ctx, view)).build())
            .addRow(Row.Builder().setTitle(ctx.getString(R.string.auto_row_alert)).addText(lastAlertText(ctx, lastAlert)).build())
            .addAction(
                Action.Builder()
                    .setTitle(ctx.getString(if (view.running) R.string.widget_stop_survey else R.string.widget_start_survey))
                    .setOnClickListener(onToggleSurvey)
                    .build(),
            )
            .addAction(Action.Builder().setTitle(ctx.getString(R.string.auto_mark_spot)).setOnClickListener(onMarkSpot).build())
            .build()
        return PaneTemplate.Builder(pane)
            .setHeader(
                Header.Builder()
                    .setTitle(ctx.getString(R.string.app_name))
                    .setStartHeaderAction(Action.APP_ICON)
                    .addEndHeaderAction(
                        Action.Builder().setTitle(ctx.getString(R.string.auto_alerts_action)).setOnClickListener(onOpenAlerts).build(),
                    )
                    .build(),
            )
            .build()
    }

    fun alerts(ctx: CarContext, alerts: List<CarAlert>): Template {
        val limit = runCatching {
            ctx.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        }.getOrDefault(DEFAULT_LIST_LIMIT)
        val items = ItemList.Builder()
        alerts.take(limit).forEach { items.addItem(alertRow(ctx, it)) }
        if (alerts.isEmpty()) items.setNoItemsMessage(ctx.getString(R.string.auto_alerts_empty))
        return ListTemplate.Builder()
            .setHeader(Header.Builder().setTitle(ctx.getString(R.string.auto_alerts_title)).setStartHeaderAction(Action.BACK).build())
            .setSingleList(items.build())
            .build()
    }

    /** "Use the phone": the detector or the start needs the phone screen, which is for when it is safe only (rule VI-1). */
    fun needPhone(ctx: CarContext, why: CarNeedsPhone): Template =
        MessageTemplate.Builder(
            ctx.getString(
                when (why) {
                    CarNeedsPhone.NO_DETECTOR -> R.string.auto_phone_needed_detector
                    CarNeedsPhone.RECORDING_RUNNING -> R.string.auto_phone_needed_recording
                    CarNeedsPhone.LOCATION -> R.string.auto_phone_needed_location
                    CarNeedsPhone.OTHER -> R.string.auto_phone_needed
                },
            ),
        )
            .setHeader(Header.Builder().setTitle(ctx.getString(R.string.auto_phone_needed_title)).setStartHeaderAction(Action.BACK).build())
            .build()

    private fun doseRow(ctx: CarContext, view: CarSurveyView): Row {
        val valueLine: CharSequence = when {
            !view.running -> ctx.getString(R.string.auto_no_survey)
            view.value == null && view.link == CarLink.LOST -> ctx.getString(R.string.widget_connection_lost)
            view.value == null -> ctx.getString(R.string.auto_no_reading)
            else -> "${view.value}\u00A0${view.unit.orEmpty()}".trim()
        }
        val colored = SpannableString(valueLine)
        levelColor(view.level)?.takeIf { view.running && view.value != null }?.let {
            colored.setSpan(ForegroundCarColorSpan.create(it), 0, colored.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        }
        val row = Row.Builder().setTitle(ctx.getString(R.string.auto_row_dose)).addText(CarText.create(colored))
        if (view.running && view.value != null) row.addText(levelText(ctx, view))
        return row.build()
    }

    /** "Normal", "High · rising": the level always in words, colour is only a hint. */
    fun levelText(ctx: CarContext, view: CarSurveyView): String {
        val level = ctx.getString(
            when (view.level) {
                AlarmLevel.NONE -> R.string.widget_level_none
                AlarmLevel.NOTICE -> R.string.widget_level_notice
                AlarmLevel.WARNING -> R.string.widget_level_warning
                AlarmLevel.DANGER -> R.string.widget_level_danger
                AlarmLevel.CONNECTION_LOST -> R.string.widget_level_lost
            },
        )
        val trend = when (view.trend) {
            Trend.RISING -> ctx.getString(R.string.widget_trend_rising)
            Trend.FALLING -> ctx.getString(R.string.widget_trend_falling)
            else -> null
        } ?: return level
        return ctx.getString(R.string.auto_pair, level, trend.lowercase())
    }

    fun linkText(ctx: CarContext, view: CarSurveyView): String = when (view.link) {
        CarLink.IDLE -> ctx.getString(R.string.widget_not_connected)
        CarLink.CONNECTING -> ctx.getString(R.string.widget_connecting)
        CarLink.NO_DATA -> ctx.getString(R.string.widget_no_data)
        CarLink.LOST -> ctx.getString(R.string.widget_connection_lost)
        CarLink.LIVE -> view.elapsedMinutes?.let { elapsed(ctx, it) } ?: ctx.getString(R.string.widget_survey_running)
    }

    private fun elapsed(ctx: CarContext, minutes: Long): String =
        if (minutes < 60) ctx.getString(R.string.widget_survey_elapsed_min, minutes.toInt())
        else ctx.getString(R.string.widget_survey_elapsed_hours, (minutes / 60).toInt(), (minutes % 60).toInt())

    fun lastAlertText(ctx: CarContext, alert: CarAlert?): String =
        if (alert == null) ctx.getString(R.string.auto_no_alert) else ctx.getString(R.string.auto_pair, time(alert), alertText(ctx, alert))

    private fun alertRow(ctx: CarContext, alert: CarAlert): Row =
        Row.Builder()
            .setTitle(alertText(ctx, alert))
            .addText(time(alert))
            .build()

    private fun alertText(ctx: CarContext, alert: CarAlert): String = when {
        alert.cleared -> ctx.getString(R.string.auto_alert_cleared)
        else -> {
            val level = ctx.getString(
                when (alert.level) {
                    AlarmLevel.NOTICE -> R.string.widget_level_notice
                    AlarmLevel.WARNING -> R.string.widget_level_warning
                    AlarmLevel.DANGER -> R.string.widget_level_danger
                    AlarmLevel.CONNECTION_LOST -> R.string.widget_level_lost
                    AlarmLevel.NONE -> R.string.widget_level_none
                },
            )
            if (alert.text.isBlank() || alert.text == level) level else ctx.getString(R.string.auto_pair, level, alert.text)
        }
    }

    private fun time(alert: CarAlert): String =
        DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(alert.atWallMs))

    private fun levelColor(level: AlarmLevel): CarColor? = when (level) {
        AlarmLevel.NONE -> null
        AlarmLevel.NOTICE, AlarmLevel.WARNING -> CarColor.YELLOW
        AlarmLevel.DANGER, AlarmLevel.CONNECTION_LOST -> CarColor.RED
    }

    private const val DEFAULT_LIST_LIMIT = 6
}
