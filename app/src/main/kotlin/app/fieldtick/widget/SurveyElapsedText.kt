package app.fieldtick.widget

import android.content.Context
import app.fieldtick.R

/** "Survey 12 min" / "Survey 1:05 h" for a running survey (widget and car screen); "Survey running" while the time is unknown. */
internal fun surveyElapsedText(context: Context, minutes: Long?): String = when {
    minutes == null -> context.getString(R.string.widget_survey_running)
    minutes < 60 -> context.getString(R.string.widget_survey_elapsed_min, minutes.toInt())
    else -> context.getString(R.string.widget_survey_elapsed_hours, (minutes / 60).toInt(), (minutes % 60).toInt())
}
