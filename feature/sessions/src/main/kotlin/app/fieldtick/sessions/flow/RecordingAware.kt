package app.fieldtick.sessions.flow

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transform

/**
 * What decides whether a session's stored data changed enough to re-read it: the session row is updated by the recorder on
 * every flush ([samples] = rows written so far), and [end] stays null while it records.
 */
data class RecordingKey(val start: Long, val end: Long?, val samples: Int) {
    val recording: Boolean get() = end == null
}

/**
 * Re-runs [load] when the session's stored data changes (Room invalidation of the session row, no timer): keys that did not
 * change are skipped, a burst is conflated to its latest key, and while the session is still recording one load is followed
 * by a pause of [throttleMs], so a long walk is not re-read from the database on every flush (about every 2 s).
 * A finished session (end set) loads without the pause. The loads of the chart, track and spectra of the detail screen all
 * run through this one operator.
 */
fun <S : Any, R> Flow<S?>.recordingAware(
    throttleMs: Long,
    key: (S) -> RecordingKey,
    load: suspend (RecordingKey) -> R,
): Flow<R> = filterNotNull()
    .map(key)
    .distinctUntilChanged()
    .conflate()
    .transform { k ->
        emit(load(k))
        if (k.recording) delay(throttleMs)
    }
