package app.fieldtick.ui.records

import app.fieldtick.group.MemberId
import app.fieldtick.group.TrackPoint
import app.fieldtick.sessions.model.GroupMemberRecordUi
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GroupTrackThinningTest {
    private val m = MemberId("1".repeat(32))
    private fun pt(i: Int) = TrackPoint(m, i.toLong(), i * 1000L, 500_000_000 + i * 100, 140_000_000, 50)

    @Test fun aLongTrackIsThinnedKeepingFirstAndLastInTimeOrder() {
        val out = GroupRecordsMapper.thinned((0 until 5000).map { pt(it) }.shuffled(java.util.Random(1)))
        assertThat(out).hasSize(GroupMemberRecordUi.MAX_TRACK_POINTS)
        assertThat(out.first().first).isWithin(1e-9).of(pt(0).lat)
        assertThat(out.last().first).isWithin(1e-9).of(pt(4999).lat)
        assertThat(out.map { it.first }).isInStrictOrder()
    }

    @Test fun aShortTrackIsKeptAndBadCoordinatesAreDropped() {
        val bad = TrackPoint(m, 9, 9_000, 999_000_000, 0, 50)
        assertThat(GroupRecordsMapper.thinned(listOf(pt(2), pt(1), bad))).hasSize(2)
    }
}
