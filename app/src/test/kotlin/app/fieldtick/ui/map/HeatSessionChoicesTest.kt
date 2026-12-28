package app.fieldtick.ui.map

import app.fieldtick.data.db.Session
import app.fieldtick.data.db.SessionSummary
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The heat-map session list must not change (and recompose the Map screen) on every recorder flush. */
class HeatSessionChoicesTest {
    private fun summary(id: Long, samples: Int, ended: Boolean = true, name: String = "S$id") =
        SessionSummary(Session(id = id, startWallMs = 1_000L * id, endWallMs = if (ended) 1_000L * id + 500 else null, name = name, sampleCount = samples), 0, 0)

    private fun choices(vararg s: SessionSummary) = heatSessionChoices(s.toList())
    private fun ongoing(vararg s: SessionSummary) = s.filter { it.session.endWallMs == null }.map { it.session.id }.toSet()

    @Test fun sessionsWithoutSamplesAreNotOffered() {
        assertThat(choices(summary(1, 0), summary(2, 5)).map { it.id }).containsExactly(2L)
    }

    @Test fun aRecordingSessionsGrowingSampleCountIsNotAChange() {
        val before = arrayOf(summary(2, 40, ended = false), summary(1, 10))
        val after = arrayOf(summary(2, 41, ended = false), summary(1, 10))
        assertThat(sameHeatSessionChoices(choices(*before), choices(*after), ongoing(*after))).isTrue()
    }

    @Test fun endingRenamingAddingOrRemovingASessionIsAChange() {
        val base = choices(summary(2, 40, ended = false), summary(1, 10))
        val ended = arrayOf(summary(2, 41), summary(1, 10))
        assertThat(sameHeatSessionChoices(base, choices(*ended), ongoing(*ended))).isFalse()
        val renamed = arrayOf(summary(2, 40, ended = false, name = "Ridge"), summary(1, 10))
        assertThat(sameHeatSessionChoices(base, choices(*renamed), ongoing(*renamed))).isFalse()
        val added = arrayOf(summary(3, 1, ended = false), summary(2, 40), summary(1, 10))
        assertThat(sameHeatSessionChoices(base, choices(*added), ongoing(*added))).isFalse()
        val removed = arrayOf(summary(2, 40, ended = false))
        assertThat(sameHeatSessionChoices(base, choices(*removed), ongoing(*removed))).isFalse()
    }

    @Test fun aFinishedSessionsCountChangeIsAChange() {
        // e.g. samples imported or merged into an old session
        val after = arrayOf(summary(1, 12))
        assertThat(sameHeatSessionChoices(choices(summary(1, 10)), choices(*after), ongoing(*after))).isFalse()
    }
}
