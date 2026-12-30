package app.fieldtick.ui.doselog

import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import app.fieldtick.prefs.PrefsFiles
import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.fieldtick.MainActivity
import app.fieldtick.R
import app.fieldtick.notify.NotificationChannels
import app.fieldtick.data.doselog.LevelCrossing
import app.fieldtick.data.doselog.LevelPeriod
import app.fieldtick.data.doselog.ReferenceLevels
import app.fieldtick.model.DoseLogConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/** The notification texts for one crossing (factual: the level you set was reached; no judgement). */
internal fun doseLevelText(context: Context, c: LevelCrossing, locale: Locale): String {
    val level = DoseLogFormat.doseText(c.levelMicroSv, locale)
    val total = DoseLogFormat.doseText(c.totalMicroSv, locale)
    return context.getString(
        when (c.period) {
            LevelPeriod.DAY -> R.string.ft_dl_notif_day
            LevelPeriod.MONTH -> R.string.ft_dl_notif_month
            LevelPeriod.YEAR -> R.string.ft_dl_notif_year
        },
        level, total,
    )
}

/**
 * Tells the user once per day / month / year when the total reaches a personal reference level they set in the dose log.
 * Nothing happens while no level is set. It checks about once a minute while sessions change, never starts a service, and
 * stays silent when notifications are not allowed. The announced periods are remembered in a small preference file.
 */
class DoseLevelNotifier(
    private val context: Context,
    private val config: Flow<DoseLogConfig>,
    private val changes: () -> Flow<Int>,
    private val inputs: suspend (ZoneId) -> List<app.fieldtick.data.doselog.DoseSessionInput>,
    private val today: () -> LocalDate = { LocalDate.now() },
) {
    private val prefs = SharedPreferencesKeyValueStore.open(context, PrefsFiles.DOSE_LOG_NOTIFIED)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)
    fun start(scope: CoroutineScope) {
        scope.launch {
            config.distinctUntilChanged().flatMapLatest { c ->
                if (c.dayLevelMicroSv <= 0 && c.monthLevelMicroSv <= 0 && c.yearLevelMicroSv <= 0) emptyFlow()
                else merge(flowOf(c), changes().sample(60_000L).map { c })
            }.collect { c -> runCatching { check(c) } }
        }
    }

    private suspend fun check(c: DoseLogConfig) {
        val zone = ZoneId.systemDefault()
        val day = today()
        val report = buildDoseReport(inputs(zone), c, zone, day)
        val notified = prefs.getStringSet(KEY)
        val crossings = ReferenceLevels.crossings(report, day, c.dayLevelMicroSv, c.monthLevelMicroSv, c.yearLevelMicroSv, notified)
        if (crossings.isEmpty()) return
        val locale = context.resources.configuration.locales[0] ?: Locale.getDefault()
        for (x in crossings) post(x, doseLevelText(context, x, locale))
        // Keep only the current periods plus the new ones, so the set does not grow forever.
        val keep = notified.filter { it.endsWith(day.toString()) || it.endsWith(java.time.YearMonth.from(day).toString()) || it.endsWith(":${day.year}") } + crossings.map { ReferenceLevels.key(it) }
        prefs.edit { putStringSet(KEY, keep.toSet()) }
    }

    private fun post(c: LevelCrossing, text: String) {
        if (!NotificationChannels.canPost(context, CHANNEL)) return
        val id = BASE + c.period.ordinal
        val open = PendingIntent.getActivity(context, id, MainActivity.openLiveIntent(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_radiation)
            .setContentTitle(context.getString(R.string.ft_dl_notif_title))
            .setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true).setContentIntent(open)
            .build()
        app.fieldtick.engine.android.AndroidAlarmNotifier.notifySafely(context, id, n)
    }

    companion object {
        const val CHANNEL = NotificationChannels.DOSE_LEVELS
        private const val KEY = "notified"
        private const val BASE = 64_000
    }
}
